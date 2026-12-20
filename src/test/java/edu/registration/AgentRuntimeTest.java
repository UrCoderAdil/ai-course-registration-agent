package edu.registration;

import static edu.registration.AgentRuntime.*;
import static edu.registration.Domain.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Integration tests for the concurrent DSL-driven agent runtime (message passing + shared grid). */
class AgentRuntimeTest {
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    private static AgentRuntime runtime(int sections, int capacity, int workers) {
        var engine = new RuleEngine();
        var rules = engine.parse(Seed.streamRules(), "stream-v1");
        List<Section> list = new ArrayList<>();
        for (int i = 0; i < sections; i++) list.add(new Section("SEC" + i, "CS" + (500 + i), 3, capacity));
        return new AgentRuntime(list, rules, Settings.load(), workers, NOW);
    }

    private static EnrollmentEvent event(long seq, String student, String section, int credits, double cgpa, boolean hold) {
        return new EnrollmentEvent(seq, student, section, credits, cgpa, hold);
    }

    @Test void streamPolicyParsesAndEachRuleOutcomeIsExecuted() throws Exception {
        try (var agent = runtime(1, 1, 2)) {
            agent.submit(event(1, "a", "SEC0", 3, 3.5, false));   // approve, takes the last seat
            agent.submit(event(2, "b", "SEC0", 3, 3.5, false));   // full -> waitlist
            agent.submit(event(3, "c", "SEC0", 3, 3.5, true));    // hold -> reject
            agent.submit(event(4, "d", "SEC0", 11, 3.5, false));  // 14 > 12 credits -> reject
            agent.submit(event(5, "e", "SEC0", 8, 2.0, false));   // low cgpa overload -> manual review
            agent.submit(event(6, "f", "NOPE", 3, 3.5, false));   // unknown section
            agent.submit(event(7, "a", "SEC0", 3, 3.5, false));   // duplicate request
            assertTrue(agent.awaitIdle(5_000));
            Map<Long, AgentResult> byId = agent.results().stream().collect(Collectors.toMap(r -> r.event().seq(), r -> r));
            assertEquals(Status.APPROVED, byId.get(1L).status());
            assertEquals(Status.WAITLISTED, byId.get(2L).status());
            assertEquals(Status.REJECTED, byId.get(3L).status());
            assertTrue(byId.get(3L).reasons().contains(Reason.HOLD_ACTIVE), "all applicable rules are reported");
            assertEquals(Status.REJECTED, byId.get(4L).status());
            assertTrue(byId.get(4L).reasons().contains(Reason.CREDIT_LIMIT));
            assertEquals(Status.PENDING_MANUAL_REVIEW, byId.get(5L).status());
            assertEquals(List.of(Reason.COURSE_NOT_OFFERED), byId.get(6L).reasons());
            assertEquals(List.of(Reason.ALREADY_TAKEN), byId.get(7L).reasons());
            assertEquals(1, agent.grid().totalEnrolled());
        }
    }

    @Test void everyEventGetsExactlyOneResultAndNoSectionIsOversold() throws Exception {
        int sections = 16, capacity = 40, events = 20_000;
        try (var agent = runtime(sections, capacity, 8)) {
            var producers = Executors.newFixedThreadPool(4);
            List<Future<?>> futures = new ArrayList<>();
            for (int p = 0; p < 4; p++) {
                final int producer = p;
                futures.add(producers.submit(() -> {
                    Random random = new Random(producer);
                    for (int i = 0; i < events / 4; i++) {
                        long seq = (long) producer * events + i;
                        agent.submit(event(seq, "s" + seq, "SEC" + random.nextInt(sections), 3, 3.4, false));
                    }
                }));
            }
            for (var future : futures) future.get(30, TimeUnit.SECONDS);
            producers.shutdown();
            assertTrue(agent.awaitIdle(60_000), "stream must drain");
            List<AgentResult> results = agent.results();
            assertEquals(events, results.size());
            assertEquals(events, results.stream().map(r -> r.event().seq()).distinct().count(), "no lost or duplicated result");
            long approved = results.stream().filter(r -> r.status() == Status.APPROVED).count();
            assertEquals(approved, agent.grid().totalEnrolled(), "approvals equal reserved seats");
            for (var seat : agent.grid().snapshot().values()) assertTrue(seat.enrolled() <= seat.capacity());
            assertEquals(sections * capacity, approved, "all seats fill because demand exceeds supply");
            Map<String, Set<Integer>> owners = new HashMap<>();
            for (var r : results) owners.computeIfAbsent(r.event().sectionId(), k -> new HashSet<>()).add(r.worker());
            assertTrue(owners.values().stream().allMatch(set -> set.size() == 1), "one worker owns each section");
        }
    }

    @Test void singleProducerResultsAreIdenticalForOneAndManyWorkers() throws Exception {
        Map<Long, Status> reference = null;
        for (int workers : new int[] {1, 3, 8}) {
            try (var agent = runtime(6, 10, workers)) {
                Random random = new Random(99);
                for (long seq = 0; seq < 2_000; seq++) {
                    agent.submit(event(seq, "s" + (seq % 700), "SEC" + random.nextInt(6), random.nextInt(10),
                        2 + random.nextDouble() * 2, random.nextInt(50) == 0));
                }
                assertTrue(agent.awaitIdle(30_000));
                Map<Long, Status> outcome = agent.results().stream().collect(Collectors.toMap(r -> r.event().seq(), AgentResult::status));
                if (reference == null) reference = outcome; else assertEquals(reference, outcome, workers + " workers");
            }
        }
    }

    @Test void invalidEventsAndConfigurationAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> event(1, "", "S", 0, 3, false));
        assertThrows(IllegalArgumentException.class, () -> event(1, "a", "S", -1, 3, false));
        assertThrows(IllegalArgumentException.class, () -> event(1, "a", "S", 0, Double.NaN, false));
        assertThrows(IllegalArgumentException.class, () -> event(1, "a", "S", 0, 4.5, false));
        assertThrows(IllegalArgumentException.class, () -> runtime(1, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new Section("S", "C", 0, 1));
        assertThrows(NullPointerException.class, () -> { try (var agent = runtime(1, 1, 1)) { agent.submit(null); } });
    }

    @Test void resultsListIsAnImmutableSnapshot() throws Exception {
        try (var agent = runtime(1, 1, 1)) {
            agent.submit(event(1, "a", "SEC0", 3, 3.5, false));
            assertTrue(agent.awaitIdle(5_000));
            List<AgentResult> snapshot = agent.results();
            assertThrows(UnsupportedOperationException.class, snapshot::clear);
            assertThrows(UnsupportedOperationException.class, () -> snapshot.get(0).reasons().add(Reason.HOLD_ACTIVE));
        }
    }
}
