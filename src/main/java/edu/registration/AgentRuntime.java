package edu.registration;

import static edu.registration.Domain.*;

import edu.registration.RuleEngine.Outcome;
import edu.registration.RuleEngine.RuleSet;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Concurrent agent runtime: a stream of enrollment events is processed by several {@code SectionAgentWorker}
 * threads that evaluate a parsed DSL policy and execute its actions against a shared {@link SeatGrid}.
 *
 * <h2>Concurrency model (both models of the CEP)</h2>
 * <ul>
 *   <li><b>Message passing.</b> Producers never touch state: they call {@link #submit(EnrollmentEvent)}, which
 *       puts an immutable event on a {@link BlockingQueue}. Events are routed by {@code floorMod(hash(section),
 *       workers)}, so <em>one section is owned by exactly one worker</em> (sharding). Per-section order equals
 *       submission order.</li>
 *   <li><b>Shared memory.</b> The {@link SeatGrid} is shared by all workers and is internally locked; the
 *       worker-private duplicate set is confined to its thread (thread confinement, no lock needed).</li>
 * </ul>
 *
 * <h2>Race-freedom argument</h2>
 * (1) Messages are immutable records, so publishing them through a {@code BlockingQueue} is safe
 * (happens-before: {@code put} before {@code take}). (2) Per-worker state ({@code seen}) is accessed only by that
 * worker thread. (3) The only shared mutable state is the {@code SeatGrid}, whose operations are atomic under one
 * lock; the last-seat decision is made by {@link SeatGrid#reserve(String)} itself, never by a separate
 * "read then write" in a worker, so even if routing were changed the capacity invariant would still hold.
 * (4) Result and counter publication uses {@link ConcurrentLinkedQueue} and {@link AtomicLong}. (5) Shutdown uses a
 * poison pill per worker, so threads end without {@code Thread.stop}/interrupt races. The stress tests in
 * {@code AgentRuntimeTest} run 20 000 events over 16 sections with 8 workers.
 *
 * <h2>DSL execution engine (code as data)</h2>
 * The policy text is parsed once into an immutable AST ({@link RuleSet}); every event builds a frozen
 * {@link EvaluationContext} and the interpreter evaluates the AST against it. The composed outcome is then
 * executed as an action (reserve a seat, waitlist, reject, escalate).
 */
final class AgentRuntime implements AutoCloseable {
    /** Immutable catalog entry the runtime needs for one section. */
    record Section(String id, String code, int credits, int capacity) {
        Section {
            if (id == null || id.isBlank() || code == null || code.isBlank() || credits <= 0 || capacity < 0) {
                throw new IllegalArgumentException("Invalid section");
            }
        }
    }

    /**
     * Immutable telemetry message from the registration stream.
     *
     * @param seq            strictly increasing producer sequence number
     * @param studentId      student identifier
     * @param sectionId      target section
     * @param creditsThisTerm credits the student already holds this term ({@code >= 0})
     * @param cgpa           cumulative GPA in {@code [0, 4]}
     * @param hold           whether the student has a blocking hold
     */
    record EnrollmentEvent(long seq, String studentId, String sectionId, int creditsThisTerm, double cgpa, boolean hold) {
        EnrollmentEvent {
            if (studentId == null || studentId.isBlank() || sectionId == null || sectionId.isBlank()
                    || creditsThisTerm < 0 || !(cgpa >= 0 && cgpa <= 4)) {
                throw new IllegalArgumentException("Invalid enrollment event");
            }
        }
    }

    /** Immutable outcome of processing one event. */
    record AgentResult(EnrollmentEvent event, Status status, List<Reason> reasons, int worker) {
        AgentResult { reasons = List.copyOf(reasons); }
    }

    private static final Object STOP = new Object();

    private final SeatGrid grid;
    private final Map<String, Section> sections;
    private final RuleSet rules;
    private final Map<String, Object> policy;
    private final RuleEngine engine = new RuleEngine();
    private final List<BlockingQueue<Object>> inboxes = new ArrayList<>();
    private final List<Thread> threads = new ArrayList<>();
    private final ConcurrentLinkedQueue<AgentResult> results = new ConcurrentLinkedQueue<>();
    private final AtomicLong submitted = new AtomicLong();
    private final AtomicLong processed = new AtomicLong();
    private final Instant now;

    /**
     * Starts the workers.
     *
     * <p><b>Requires:</b> {@code workers >= 1}; section IDs are unique.<br>
     * <b>Ensures:</b> {@code workers} daemon threads are running and idle; the grid has every section empty.
     *
     * @param sections catalog of sections
     * @param rules    parsed policy ({@link RuleEngine#parse(String, String)})
     * @param settings supplies the {@code policy.*} thresholds
     * @param workers  number of {@code SectionAgentWorker} threads
     * @param now      fixed evaluation time (keeps runs deterministic)
     * @throws IllegalArgumentException if {@code workers < 1} or section IDs repeat
     */
    AgentRuntime(List<Section> sections, RuleSet rules, Settings settings, int workers, Instant now) {
        if (workers < 1) throw new IllegalArgumentException("At least one worker is required");
        Map<String, Section> byId = new HashMap<>();
        Map<String, Integer> capacities = new HashMap<>();
        for (Section section : sections) {
            if (byId.put(section.id(), section) != null) throw new IllegalArgumentException("Duplicate section " + section.id());
            capacities.put(section.id(), section.capacity());
        }
        this.sections = Map.copyOf(byId);
        this.grid = new SeatGrid(capacities);
        this.rules = rules;
        this.policy = settings.policy;
        this.now = now;
        for (int index = 0; index < workers; index++) {
            BlockingQueue<Object> inbox = new LinkedBlockingQueue<>();
            inboxes.add(inbox);
            Thread thread = new Thread(new SectionAgentWorker(index, inbox), "section-agent-" + index);
            thread.setDaemon(true);
            threads.add(thread);
            thread.start();
        }
    }

    /**
     * Sends an event to the worker that owns its section. Never blocks (unbounded inbox) and never touches shared
     * state.
     *
     * @param event immutable event
     * @throws NullPointerException if {@code event} is null
     */
    void submit(EnrollmentEvent event) {
        java.util.Objects.requireNonNull(event, "event");
        submitted.incrementAndGet();
        inboxes.get(Math.floorMod(event.sectionId().hashCode(), inboxes.size())).add(event);
    }

    /**
     * Waits until every submitted event has been processed.
     *
     * @param timeoutMillis maximum wait
     * @return {@code true} if the stream drained in time
     * @throws InterruptedException if interrupted while waiting
     */
    boolean awaitIdle(long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (processed.get() < submitted.get()) {
            if (System.nanoTime() > deadline) return false;
            Thread.sleep(1);
        }
        return true;
    }

    /** @return immutable copy of all results produced so far, in completion order */
    List<AgentResult> results() { return List.copyOf(results); }

    /** @return the shared grid (its own methods are thread-safe) */
    SeatGrid grid() { return grid; }

    /** Stops the workers after they finish queued events. Idempotent. */
    @Override public void close() {
        for (BlockingQueue<Object> inbox : inboxes) inbox.add(STOP);
        for (Thread thread : threads) {
            try { thread.join(5_000); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
    }

    /** One agent thread: owns a shard of sections and a private duplicate-request set. */
    private final class SectionAgentWorker implements Runnable {
        private final int index;
        private final BlockingQueue<Object> inbox;
        private final Set<String> seen = new HashSet<>(); // confined to this worker thread

        SectionAgentWorker(int index, BlockingQueue<Object> inbox) { this.index = index; this.inbox = inbox; }

        @Override public void run() {
            try {
                while (true) {
                    Object message = inbox.take();
                    if (message == STOP) return;
                    EnrollmentEvent event = (EnrollmentEvent) message;
                    try {
                        results.add(handle(event));
                    } catch (RuntimeException failure) {
                        // A faulty event must never kill the agent: record it as a rejection and continue.
                        results.add(new AgentResult(event, Status.REJECTED, List.of(Reason.COURSE_NOT_OFFERED), index));
                    } finally {
                        processed.incrementAndGet();
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private AgentResult handle(EnrollmentEvent event) {
            Section section = sections.get(event.sectionId());
            if (section == null) return result(event, Status.REJECTED, List.of(Reason.COURSE_NOT_OFFERED));
            if (!seen.add(event.studentId() + "|" + event.sectionId())) {
                return result(event, Status.REJECTED, List.of(Reason.ALREADY_TAKEN));
            }
            SeatGrid.Seat seat = grid.seat(section.id());
            EvaluationContext context = context(event, section, seat);
            List<Outcome> outcomes = engine.evaluate(rules, context, new Prerequisites(Map.of(), Map.of(), code -> null));
            Status status = Eligibility.compose(outcomes, true);
            List<Reason> reasons = outcomes.stream()
                .filter(outcome -> outcome.effect() != Effect.WARN && outcome.effect() != Effect.BOOST)
                .map(Outcome::reason).distinct().toList();
            if (status == Status.APPROVED && !grid.reserve(section.id())) {
                // Fail safe: the atomic reservation is the source of truth for the last seat.
                status = Status.WAITLISTED;
                reasons = List.of(Reason.SEATS_FULL);
            }
            return result(event, status, reasons);
        }

        private AgentResult result(EnrollmentEvent event, Status status, List<Reason> reasons) {
            return new AgentResult(event, status, reasons, index);
        }
    }

    private EvaluationContext context(EnrollmentEvent event, Section section, SeatGrid.Seat seat) {
        Student student = new Student(event.studentId(), "CS", "MS-CS", "*", "ADV", event.cgpa(), 0, 0, 0,
            Map.of(), Set.of(), event.hold() ? Set.of("FINANCE") : Set.of());
        Course course = new Course(section.code(), section.code(), "CS", "CORE", 500, section.credits(), true, "",
            Set.of(), Set.of("MS-CS"), false, null, Set.of(), Set.of(), false);
        Offering offering = new Offering(section.id(), section.code(), "STREAM", "A", "STAFF", "ACTIVE", true,
            new Slot(Set.of("MON"), 540, 600), seat.capacity(), seat.enrolled());
        Term term = new Term("STREAM", "Stream term", now.toString(), now.toString(),
            Map.of("*", new Window(now.minusSeconds(1).toString(), now.plusSeconds(1).toString())));
        Map<String, Object> attributes = new HashMap<>(policy);
        attributes.put("student.cgpa", event.cgpa());
        attributes.put("student.credits_this_term", event.creditsThisTerm());
        attributes.put("student.credits_completed", 0);
        attributes.put("student.min_level", 0);
        attributes.put("student.remaining_electives", 0);
        attributes.put("student.dept", "CS");
        attributes.put("course.code", section.code());
        attributes.put("course.level", 500);
        attributes.put("course.credits", section.credits());
        attributes.put("course.type", "CORE");
        attributes.put("course.dept", "CS");
        attributes.put("course.applicability", "PROGRAM");
        attributes.put("course.active", "YES");
        attributes.put("course.consent", "NO");
        attributes.put("offering.enrolled", seat.enrolled());
        attributes.put("offering.capacity", seat.capacity());
        attributes.put("offering.status", "ACTIVE");
        attributes.put("term.id", "STREAM");
        return new EvaluationContext(student, course, offering, term, now, event.creditsThisTerm(), 0, "PROGRAM",
            Set.of(), Set.of(), List.of(), List.of(), attributes);
    }
}
