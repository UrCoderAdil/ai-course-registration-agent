package edu.registration;

import static edu.registration.Domain.*;
import static edu.registration.Repository.Data.*;

import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

/** Phase A application service. Every use case enters an authenticated repository unit of work. */
final class RegistrationService {
    private static final int MAX_BATCH = 20;
    private final Repository repository;
    private final Clock clock;
    private final RuleEngine engine = new RuleEngine();
    private final Map<String, RuleEngine.RuleSet> compiled = new java.util.concurrent.ConcurrentHashMap<>();
    private final Eligibility eligibility;
    private final StudentCourseScorer scorer;

    RegistrationService(Repository repository, Settings settings, Clock clock) {
        this.repository = repository;
        this.clock = clock;
        eligibility = new Eligibility(settings, engine);
        scorer = new StudentCourseScorer(settings);
        compiled.put(Seed.BASELINE.version(), engine.parse(Seed.BASELINE.source(), Seed.BASELINE.version()));
    }

    private <T> T run(String token, String action, BiFunction<Repository.Session, Instant, T> work) {
        Instant at = clock.instant();
        return repository.execute(token, action, at, session -> work.apply(session, at));
    }

    private RuleEngine.RuleSet ruleSet(Repository.Session session, Student student) {
        Policy policy = session.activePolicy(student.department());
        try { return compiled.computeIfAbsent(policy.version(), key -> engine.parse(policy.source(), key)); }
        catch (RuleEngine.InvalidPolicy error) {
            throw new Fault("RULES_UNAVAILABLE", 503, "The active rule set could not be loaded.", "rules");
        }
    }

    List<Term> terms(String token) { return run(token, "LIST_TERMS", (session, now) -> session.terms()); }

    void authenticate(String token) { repository.authenticate(token); }

    Map<String, String> whoami(String token) {
        return run(token, "SESSION", (session, now) -> Map.of("id", session.actor().id(), "role", session.actor().role().name(),
            "department", session.actor().department()));
    }

    Batch check(String token, String student, Request request) {
        PlanResult result = run(token, "CHECK", (session, now) -> {
            var data = session.student(student, READ_ELIGIBILITY);
            var plan = plan(session, data, request, now, false);
            return record(session, plan, "DRY_RUN", now, false);
        });
        return complete(token, result);
    }

    Summary previewSubmit(String token, String student, Request request) {
        return run(token, "PREVIEW_SUBMIT", (session, now) -> {
            var data = session.student(student, SUBMIT);
            var plan = plan(session, data, request, now, true);
            if (plan.items().stream().anyMatch(item -> item.offering() == null)) {
                throw Fault.invalid("offerings", "Select an existing offering for each course before submitting.");
            }
            List<String> chosen = plan.items().stream().map(item -> item.offering().id()).toList();
            PlanResult preview = record(session, plan, "PREVIEW_SUBMIT", now, false);
            String key = Seed.token();
            Instant expiration = now.plusSeconds(300);
            Request selected = new Request(plan.term().id(), chosen, request.allOrNone());
            session.confirm(new Confirmation(H2Repository.digest(key), session.actor().id(), data.student().id(), "SUBMIT",
                selected, "", expiration.toString(), false));
            return new Summary(key, expiration.toString(), "SUBMIT", data.student().id(), selected, "", preview.batch().decisions());
        });
    }

    Batch submit(String token, String confirmationToken) {
        PlanResult result = run(token, "SUBMIT", (session, now) -> {
            Confirmation confirmed = session.consume(hashConfirmation(confirmationToken), "SUBMIT", now);
            var data = session.student(confirmed.student(), SUBMIT);
            return record(session, plan(session, data, confirmed.request(), now, true), "SUBMIT", now, true);
        });
        return complete(token, result);
    }

    Summary previewWithdraw(String token, String registrationId) {
        return run(token, "PREVIEW_WITHDRAW", (session, now) -> {
            Registration registration = session.registration(required("registration", registrationId), WITHDRAW);
            assertWithdrawable(session, registration, now);
            Instant expiration = now.plusSeconds(300);
            String key = Seed.token();
            session.confirm(new Confirmation(H2Repository.digest(key), session.actor().id(), registration.student(), "WITHDRAW",
                null, registration.id(), expiration.toString(), false));
            return new Summary(key, expiration.toString(), "WITHDRAW", registration.student(), null, registration.id(), List.of(registration.decision()));
        });
    }

    Withdrawal withdraw(String token, String confirmationToken) {
        return run(token, "WITHDRAW", (session, now) -> {
            Confirmation confirmed = session.consume(hashConfirmation(confirmationToken), "WITHDRAW", now);
            Registration registration = session.registration(confirmed.registration(), WITHDRAW);
            assertWithdrawable(session, registration, now);
            var catalog = Eligibility.Catalog.load(session);
            Offering offering = offering(catalog, registration.offering());
            boolean released = registration.decision().status() == Status.APPROVED;
            if (released) session.release(offering);
            Decision withdrawn = withStatus(registration.decision(), Status.WITHDRAWN, List.of());
            withdrawn = withdrawn.identified(identifier(), registration.id());
            Registration saved = session.saveRegistration(registration.id(), registration.student(), offering, withdrawn, now, "");
            closeTasks(session, saved, "CANCELLED");
            audit(session, saved.student(), "WITHDRAW", saved.decision(), now, Map.of("offering", offering.id()));
            session.notify(saved, "Registration withdrawn.", now);
            return new Withdrawal(saved.decision(), released ? promote(session, offering.id(), now) : 0);
        });
    }

    private static void assertWithdrawable(Repository.Session session, Registration registration, Instant now) {
        if (!Set.of(Status.APPROVED, Status.WAITLISTED, Status.PENDING_MANUAL_REVIEW).contains(registration.decision().status())) {
            throw Fault.conflict("Only an approved, waitlisted, or pending registration can be withdrawn.");
        }
        if (now.isAfter(Instant.parse(session.term(registration.term()).addDropDeadline()))) {
            throw Fault.conflict("The add/drop deadline has passed.");
        }
    }

    private Plan plan(Repository.Session session, Repository.StudentData data, Request request, Instant now, boolean useExisting) {
        validate(request);
        Term term = session.term(request.term());
        var catalog = Eligibility.Catalog.load(session);
        var rules = ruleSet(session, data.student());
        List<Item> picked = select(request, term, catalog, rules.version());
        Set<String> eligibleCodes = new HashSet<>();
        picked.stream().filter(item -> item.offering() != null).map(item -> item.offering().code()).forEach(eligibleCodes::add);
        Set<String> unavailable = new HashSet<>();
        List<Item> results;
        // Remove co-requisites that fail independently, then re-evaluate until the set stops changing.
        while (true) {
            results = new ArrayList<>();
            List<Offering> planned = new ArrayList<>();
            Set<String> failed = new HashSet<>();
            for (Item candidate : picked) {
                if (candidate.offering() == null) {
                    results.add(candidate);
                    continue;
                }
                Offering offering = candidate.offering();
                Registration existing = previous(data, offering);
                if (useExisting && existing != null && active(existing.decision().status())) {
                    if (existing.decision().status() != Status.APPROVED) failed.add(offering.code());
                    results.add(new Item(offering, existing.decision(), null, existing, existing.fingerprint()));
                    continue;
                }
                String ignore = useExisting && existing != null ? existing.id() : "";
                var evaluated = eligibility.evaluate(session, rules, catalog, data, term, offering, planned, eligibleCodes, now, ignore);
                Decision decision = evaluated.decision();
                if (unavailable.contains(offering.code()) && decision.status() == Status.APPROVED) {
                    decision = withStatus(decision, Status.REJECTED, List.of(Eligibility.issue(Reason.COREQ_UNAVAILABLE)));
                }
                if (decision.status() == Status.APPROVED) planned.add(offering); else failed.add(offering.code());
                String fingerprint = H2Repository.digest(Json.write(List.of(decision, evaluated.context().credits(), offering.capacity(),
                    offering.enrolled(), new TreeSet<>(eligibleCodes))));
                results.add(new Item(offering, decision, evaluated, existing, fingerprint));
            }
            Set<String> newlyFailed = new HashSet<>(eligibleCodes);
            newlyFailed.retainAll(failed);
            if (newlyFailed.isEmpty()) break;
            eligibleCodes.removeAll(newlyFailed);
            for (Item item : results) {
                if (item.offering() == null || item.evaluation() == null || item.decision().status() != Status.APPROVED) continue;
                if (item.evaluation().context().course().corequisites().stream().anyMatch(newlyFailed::contains)) {
                    unavailable.add(item.offering().code());
                }
            }
        }
        boolean abort = request.allOrNone() && results.stream().anyMatch(item -> item.decision().status() != Status.APPROVED);
        if (abort) {
            results.replaceAll(item -> item.decision().status() == Status.APPROVED && !item.reused()
                ? new Item(item.offering(), withStatus(item.decision(), Status.REJECTED, List.of(Eligibility.issue(Reason.BATCH_NOT_APPROVED))),
                    item.evaluation(), item.previous(), item.fingerprint()) : item);
        }
        return new Plan(data.student().id(), term, catalog, List.copyOf(results), abort);
    }

    private static List<Item> select(Request request, Term term, Eligibility.Catalog catalog, String version) {
        Set<String> seen = new HashSet<>();
        List<Item> picked = new ArrayList<>();
        for (String raw : request.offerings()) {
            String input = raw.strip().toUpperCase(Locale.ROOT);
            Offering found = catalog.offerings().get(input);
            if (found == null && input.matches("[A-Z]{2,8}[0-9]{3,4}")) {
                List<Offering> sections = catalog.offerings().values().stream()
                    .filter(item -> item.code().equals(input) && item.term().equals(term.id())).toList();
                if (sections.size() > 1) throw Fault.invalid("offerings", "Choose a section for " + input + ".");
                if (sections.size() == 1) found = sections.get(0);
            }
            if (found != null && !found.term().equals(term.id())) found = null;
            String code = found == null ? input.split("-")[0] : found.code();
            if (!seen.add(code)) throw Fault.invalid("offerings", "Duplicate course " + code + ".");
            Decision decision = found == null ? Eligibility.unavailable(input, term.id(), version) : null;
            picked.add(new Item(found, decision, null, null, ""));
        }
        return picked;
    }

    private PlanResult record(Repository.Session session, Plan plan, String action, Instant now, boolean write) {
        List<Decision> decisions = new ArrayList<>();
        Map<String, Score> scores = new LinkedHashMap<>();
        for (Item item : plan.items()) {
            Decision decision = item.decision();
            if (item.reused() || write && !plan.abort() && item.previous() != null
                    && item.previous().fingerprint().equals(item.fingerprint()) && item.previous().decision().status() == decision.status()) {
                decision = item.previous().decision();
            } else {
                decision = decision.identified(identifier(), "");
                if (write && !plan.abort() && item.offering() != null) {
                    if (decision.status() == Status.APPROVED && !session.reserve(item.offering())) {
                        throw Fault.conflict("A seat was taken while the submission was being processed.");
                    }
                    Registration saved = session.saveRegistration(item.previous() == null ? null : item.previous().id(), plan.student(),
                        item.offering(), decision, now, item.fingerprint());
                    decision = saved.decision();
                    if (item.previous() == null || item.previous().decision().status() != decision.status()) {
                        session.notify(saved, "Registration status changed to " + decision.status() + ".", now);
                    }
                    if (decision.status() == Status.PENDING_MANUAL_REVIEW) queue(session, saved, item.evaluation().context().student(), item.offering());
                }
                audit(session, plan.student(), action, decision, now, Map.of("offering", decision.offeringId(), "term", plan.term().id()));
            }
            decisions.add(decision);
            if (item.evaluation() != null) {
                var scored = new Eligibility.Evaluation(decision, item.evaluation().context(), item.evaluation().prerequisites(), item.evaluation().boost());
                scores.put(decision.offeringId(), scorer.score(scored.context().student(), new StudentCourseScorer.Pair(scored, plan.catalog())));
            }
        }
        return new PlanResult(new Batch(decisions, null, scores), plan.student(), plan.term().id());
    }

    private Batch complete(String token, PlanResult result) {
        Batch batch = result.batch();
        if (batch.decisions().stream().noneMatch(item -> item.status() == Status.REJECTED || item.status() == Status.WAITLISTED)) return batch;
        Set<String> excluded = batch.decisions().stream().map(Decision::course).collect(Collectors.toSet());
        Recommendations alternatives;
        try { alternatives = recommend(token, result.student(), result.term(), defaultFilter(), excluded); }
        catch (RuntimeException error) { alternatives = new Recommendations(List.of(), "Alternatives are temporarily unavailable.", Map.of()); }
        return new Batch(batch.decisions(), alternatives, batch.compatibility());
    }

    Recommendations recommend(String token, String student, String term, SearchFilter filters, Set<String> excluded) {
        return run(token, "RECOMMEND", (session, now) -> {
            var data = session.student(student, RECOMMEND);
            Term target = session.term(required("term", term));
            var catalog = Eligibility.Catalog.load(session);
            var rules = ruleSet(session, data.student());
            List<Recommendation> ranked = new ArrayList<>();
            Map<Reason, Integer> blockers = new EnumMap<>(Reason.class);
            for (Offering offering : catalog.offerings().values()) {
                Course course = catalog.courses().get(offering.code());
                if (!offering.term().equals(target.id()) || !course.type().equals("ELECTIVE") || excluded.contains(course.code())
                        || !matches(offering, course, filters)) continue;
                var evaluation = eligibility.evaluate(session, rules, catalog, data, target, offering, List.of(), Set.of(), now, "");
                Decision decision = evaluation.decision().identified(identifier(), "");
                audit(session, data.student().id(), "RECOMMEND_EVALUATION", decision, now, Map.of("offering", offering.id(), "term", term));
                if (decision.status() != Status.APPROVED || offering.free() == 0 || !course.active() || !offering.status().equals("ACTIVE")) {
                    decision.reasons().forEach(reason -> blockers.merge(reason.code(), 1, Integer::sum));
                    continue;
                }
                Score score = scorer.score(data.student(), new StudentCourseScorer.Pair(evaluation, catalog));
                if (filters.includeWeak() || !score.band().equals("WEAK")) ranked.add(new Recommendation(offering, course.title(),
                    course.credits(), score, StudentCourseScorer.progress(evaluation.context()), course.tags()));
            }
            ranked.sort(Comparator.comparingDouble((Recommendation item) -> item.compatibility().rawScore()).reversed()
                .thenComparing(item -> item.offering().id()));
            var results = ranked.stream().limit(filters.limit()).toList();
            String message = results.isEmpty() ? "No eligible electives match your current filters and registration requirements." : "Eligible electives ranked by compatibility.";
            return new Recommendations(results, message, results.isEmpty() ? blockers : Map.of());
        });
    }

    List<Listing> search(String token, String term, SearchFilter filters) {
        return catalog(token, term, filters, 0).items();
    }

    CatalogPage catalog(String token, String term, SearchFilter filters, int offset) {
        return run(token, "SEARCH", (session, now) -> {
            session.term(required("term", term));
            List<Listing> matches = listings(Eligibility.Catalog.load(session), term, filters);
            return new CatalogPage(matches.stream().skip(offset).limit(filters.limit()).toList(), matches.size(), offset, filters.limit());
        });
    }

    List<Listing> lookupOfferings(String token, String term, String input) {
        return run(token, "SEARCH", (session, now) -> {
            session.term(required("term", term));
            if (input == null || input.isBlank()) throw Fault.invalid("ids", "Enter comma-separated offering IDs.");
            List<String> ids = Arrays.stream(input.split(",", -1)).distinct().toList();
            if (ids.size() > 50 || ids.stream().anyMatch(id -> !id.matches("[A-Z]{2,8}[0-9]{3,4}-[A-Z0-9]{1,16}-[A-Z0-9]{1,8}"))) {
                throw Fault.invalid("ids", "Supply up to 50 valid offering IDs.");
            }
            var catalog = Eligibility.Catalog.load(session);
            return ids.stream().map(catalog.offerings()::get).filter(Objects::nonNull).filter(item -> item.term().equals(term))
                .map(item -> toListing(item, catalog.courses().get(item.code()))).toList();
        });
    }

    List<Resolution> resolve(String token, String term, String input, List<String> phrases) {
        return run(token, "RESOLVE", (session, now) -> {
            session.term(required("term", term));
            var catalog = Eligibility.Catalog.load(session);
            var listings = listings(catalog, term, defaultFilter());
            return CourseLanguage.resolve(input, phrases, listings);
        });
    }

    AccountStatus status(String token, String student, String term) {
        return run(token, "STATUS", (session, now) -> {
            var data = session.student(student, STATUS);
            Term selectedTerm = session.term(required("term", term));
            var catalog = Eligibility.Catalog.load(session);
            List<Registration> items = data.registrations().stream().filter(registration -> registration.term().equals(term))
                .sorted(Comparator.comparingLong(Registration::order)).toList();
            Map<String, Integer> positions = new LinkedHashMap<>();
            int credits = 0;
            for (Registration item : items) {
                if (item.decision().status() == Status.APPROVED) credits += catalog.courses().get(item.decision().course()).credits();
                if (item.decision().status() == Status.WAITLISTED) positions.put(item.id(), session.waitlistPosition(item));
            }
            Set<String> ids = items.stream().map(Registration::id).collect(Collectors.toSet());
            List<Notice> notices = session.notices(data.student().id()).stream().filter(notice -> ids.contains(notice.registration()))
                .sorted(Comparator.comparing(Notice::timestamp).reversed()).toList();
            Window window = selectedTerm.windows().getOrDefault(data.student().cohort(), selectedTerm.windows().get("*"));
            return new AccountStatus(items, positions, credits, notices, window);
        });
    }

    Map<String, Double> transcript(String token, String student) {
        return run(token, "TRANSCRIPT", (session, now) -> session.student(student, TRANSCRIPT).student().transcript());
    }
    List<Audit> auditLog(String token, String student) { return run(token, "AUDIT", (session, now) -> session.auditLog(student)); }
    Decision explain(String token, String decision, String registration) {
        return run(token, "EXPLAIN", (session, now) -> decision != null && !decision.isBlank() ? session.decision(decision).detail()
            : session.registration(required("registration", registration), AUDIT).decision());
    }

    List<Policy> policies(String token, String department) {
        return run(token, "LIST_RULES", (session, now) -> session.policies(required("department", department)));
    }
    Policy activate(String token, String department, String source) {
        return run(token, "ACTIVATE_RULES", (session, now) -> {
            String owner = required("department", department);
            if (owner.equals("*")) throw Fault.invalid("department", "Use a department code.");
            session.authorizeDepartment(MANAGE_RULES, owner);
            if (source == null || source.length() > 30_000) throw Fault.invalid("source", "Supply a rule file of at most 30,000 characters.");
            String version = owner + "-" + identifier();
            engine.parse(source, version);
            Policy policy = new Policy(version, owner, source, session.actor().id(), now.toString(), true);
            session.activate(policy);
            session.audit(session.actor().id(), "ACTIVATE_RULES", version, "ACTIVE", List.of(), Map.of("department", owner), now, null);
            return policy;
        });
    }

    Map<String, Object> capacity(String token, String id, int capacity) {
        return run(token, "UPDATE_CAPACITY", (session, now) -> {
            if (capacity < 0) throw Fault.invalid("capacity", "Capacity cannot be negative.");
            var item = offering(Eligibility.Catalog.load(session), required("offering", id));
            var result = session.updateCapacity(item, capacity);
            session.audit(session.actor().id(), "UPDATE_CAPACITY", "", "UPDATED", List.of(),
                Map.of("offering", id, "capacity", Integer.toString(capacity)), now, null);
            int promotions = capacity > item.capacity() ? promote(session, id, now) : 0;
            return Map.of("offering", offering(Eligibility.Catalog.load(session), result.id()), "promotions", promotions);
        });
    }

    Review requestOverride(String token, String id, String justification) {
        return run(token, "REQUEST_OVERRIDE", (session, now) -> {
            Registration registration = session.registration(required("registration", id), REQUEST_OVERRIDE);
            String note = justification(justification);
            if (!Set.of(Status.REJECTED, Status.PENDING_MANUAL_REVIEW).contains(registration.decision().status())) {
                throw Fault.conflict("An override can be requested for a rejected or pending registration.");
            }
            var open = session.reviewsFor(registration).stream()
                .filter(item -> item.status().equals("OPEN") && item.role() == Role.BRANCH_OFFICER).findFirst();
            if (open.isPresent()) return open.get();
            var review = new Review(identifier(), registration.student(), id, "", Role.BRANCH_OFFICER, note, "OPEN", registration.decision());
            session.saveReview(review);
            session.audit(registration.student(), "REQUEST_OVERRIDE", registration.decision().ruleVersion(), "OPEN", List.of(),
                Map.of("registration", id, "justification", note), now, null);
            return review;
        });
    }

    List<Review> reviews(String token) { return run(token, "REVIEW_QUEUE", (session, now) -> session.reviews()); }

    Decision resolveReview(String token, String reviewId, boolean approve, String justification) {
        return run(token, "RESOLVE_REVIEW", (session, now) -> {
            Review review = session.review(required("review", reviewId));
            if (!review.status().equals("OPEN")) throw Fault.conflict("This review is closed.");
            boolean advisor = session.actor().role() == Role.ADVISOR;
            Registration registration = session.registration(review.registration(), advisor ? CONSENT : REVIEW);
            return applyReview(session, registration, review.id(), approve, advisor, justification(justification), now);
        });
    }

    Decision override(String token, String registrationId, String justification) {
        return run(token, "OVERRIDE", (session, now) -> {
            Registration registration = session.registration(required("registration", registrationId), REVIEW);
            return applyReview(session, registration, "", true, false, justification(justification), now);
        });
    }

    private Decision applyReview(Repository.Session session, Registration registration, String reviewId,
                                 boolean approve, boolean advisor, String note, Instant now) {
        if (!Set.of(Status.REJECTED, Status.PENDING_MANUAL_REVIEW).contains(registration.decision().status())) {
            throw Fault.conflict("Only rejected or pending registrations can be reviewed.");
        }
        var data = session.reviewCandidate(registration);
        var catalog = Eligibility.Catalog.load(session);
        Offering offering = offering(catalog, registration.offering());
        var rules = ruleSet(session, data.student());
        var evaluation = eligibility.evaluate(session, rules, catalog, data, session.term(registration.term()), offering,
            List.of(), Set.of(), now, registration.id());
        Decision decision = evaluation.decision();
        if (!approve) {
            List<Issue> issues = new ArrayList<>(decision.reasons());
            issues.add(Eligibility.issue(Reason.MANUAL_REVIEW_DENIED));
            decision = withStatus(decision, Status.REJECTED, issues);
        } else {
            Set<Reason> mandatory = Set.of(Reason.COURSE_NOT_OFFERED, Reason.ALREADY_TAKEN, Reason.SEATS_FULL);
            Set<Reason> consent = Set.of(Reason.INSTRUCTOR_CONSENT, Reason.CROSS_DEPT_CONSENT, Reason.LOW_CGPA_OVERLOAD);
            boolean blocked = decision.reasons().stream().anyMatch(issue -> mandatory.contains(issue.code())
                || advisor && !consent.contains(issue.code()));
            if (blocked || offering.free() == 0 || !session.reserve(offering)) {
                throw Fault.conflict("Current registration requirements prevent this approval.");
            }
            decision = withStatus(decision, Status.APPROVED, List.of());
        }
        Registration saved = session.saveRegistration(registration.id(), registration.student(), offering,
            decision.identified(identifier(), registration.id()), now, "");
        closeTasks(session, saved, approve ? "APPROVED" : "DECLINED");
        session.notify(saved, "Manual review changed your registration to " + decision.status() + ".", now);
        audit(session, saved.student(), advisor ? "CONSENT" : "OVERRIDE", saved.decision(), now,
            Map.of("registration", saved.id(), "review", reviewId, "justification", note));
        return saved.decision();
    }

    private int promote(Repository.Session session, String offeringId, Instant now) {
        int count = 0;
        for (Registration waiting : session.waitlist(offeringId)) {
            var catalog = Eligibility.Catalog.load(session);
            Offering current = offering(catalog, offeringId);
            if (current.free() == 0) break;
            var data = session.promotionCandidate(waiting);
            var rules = ruleSet(session, data.student());
            var evaluation = eligibility.evaluate(session, rules, catalog, data, session.term(current.term()), current,
                List.of(), Set.of(), now, waiting.id());
            Decision decision = evaluation.decision().identified(identifier(), waiting.id());
            if (decision.status() == Status.APPROVED && session.reserve(current)) {
                Registration saved = session.saveRegistration(waiting.id(), waiting.student(), current, decision, now, "");
                audit(session, saved.student(), "PROMOTE", saved.decision(), now, Map.of("offering", current.id()));
                session.notify(saved, "A seat became available and your waitlist entry was promoted.", now);
                count++;
            } else audit(session, waiting.student(), "PROMOTION_CHECK", decision, now, Map.of("offering", current.id()));
        }
        return count;
    }

    private static void closeTasks(Repository.Session session, Registration registration, String status) {
        for (Review item : session.reviewsFor(registration)) {
            if (item.status().equals("OPEN")) session.saveReview(new Review(item.id(), item.student(), item.registration(), item.assignee(),
                item.role(), item.justification(), status, item.evidence()));
        }
    }

    private static void queue(Repository.Session session, Registration saved, Student student, Offering offering) {
        boolean instructor = saved.decision().reasons().stream()
            .anyMatch(item -> item.code() == Reason.CROSS_DEPT_CONSENT || item.code() == Reason.INSTRUCTOR_CONSENT);
        boolean advisor = saved.decision().reasons().stream().anyMatch(item -> item.code() == Reason.LOW_CGPA_OVERLOAD);
        String assignee = instructor ? offering.instructor() : advisor ? student.advisor() : "";
        session.saveReview(new Review(identifier(), student.id(), saved.id(), assignee, instructor || advisor ? Role.ADVISOR : Role.BRANCH_OFFICER,
            "", "OPEN", saved.decision()));
    }

    private static void audit(Repository.Session session, String student, String action, Decision decision, Instant now, Map<String, String> inputs) {
        List<String> reasons = decision.reasons().stream().map(reason -> reason.code().name()).distinct().toList();
        session.audit(student, action, decision.ruleVersion(), decision.status().name(), reasons, inputs, now, decision);
    }

    private static boolean active(Status status) {
        return status == Status.APPROVED || status == Status.WAITLISTED || status == Status.PENDING_MANUAL_REVIEW;
    }
    private static Registration previous(Repository.StudentData data, Offering offering) {
        return data.registrations().stream().filter(item -> item.offering().equals(offering.id())).findFirst().orElse(null);
    }
    private static Decision withStatus(Decision item, Status status, List<Issue> reasons) {
        return new Decision(item.offeringId(), item.course(), status, reasons, item.warnings(),
            reasons.stream().anyMatch(issue -> issue.code() == Reason.PREREQ_MISSING) ? item.missing() : List.of(),
            item.ruleVersion(), item.decisionId(), item.registrationId());
    }
    private static Offering offering(Eligibility.Catalog catalog, String id) {
        var item = catalog.offerings().get(id);
        if (item == null) throw Fault.missing("offering");
        return item;
    }
    private static void validate(Request request) {
        required("term", request.term());
        if (request.offerings().isEmpty() || request.offerings().size() > MAX_BATCH) {
            throw Fault.invalid("offerings", "Enter between 1 and " + MAX_BATCH + " courses or sections.");
        }
        for (String item : request.offerings()) {
            if (item == null || !item.strip().matches("(?i)[A-Z]{2,8}[0-9]{3,4}(-[A-Z0-9]{1,16}-[A-Z0-9]{1,8})?")) {
                throw Fault.invalid("offerings", "Use a course code such as CS545 or a section such as CS545-DEMO-A.");
            }
        }
    }
    static String required(String field, String value) {
        if (value == null || value.isBlank() || value.length() > 160) throw Fault.invalid(field, "Supply " + field + ".");
        return value.strip();
    }
    private static String justification(String value) {
        if (value == null || value.isBlank() || value.length() > 1000) throw Fault.invalid("justification", "Enter a written justification up to 1,000 characters.");
        return value.strip();
    }
    private static String hashConfirmation(String token) { return H2Repository.digest(required("confirmationToken", token)); }
    private static String identifier() { return UUID.randomUUID().toString(); }

    static SearchFilter defaultFilter() { return new SearchFilter("", null, "", null, null, "", "", 5, false); }

    private static List<Listing> listings(Eligibility.Catalog catalog, String term, SearchFilter filters) {
        return catalog.offerings().values().stream().filter(item -> item.term().equals(term) && item.status().equals("ACTIVE"))
            .sorted(Comparator.comparing(Offering::id)).map(item -> {
                Course course = catalog.courses().get(item.code());
                return course.active() && matches(item, course, filters) ? toListing(item, course) : null;
            }).filter(Objects::nonNull).toList();
    }

    private static Listing toListing(Offering item, Course course) {
        return new Listing(item, course.title(), course.credits(), course.department(), course.tags(), course.description());
    }

    private static boolean matches(Offering offering, Course course, SearchFilter filter) {
        String query = CourseLanguage.normalized(filter.query());
        String text = CourseLanguage.normalized(course.code() + " " + course.title() + " " + String.join(" ", course.tags()));
        return (query.isBlank() || text.contains(query))
            && (filter.credits() == null || course.credits() == filter.credits())
            && (filter.day().isBlank() || offering.slot().days().contains(filter.day()))
            && (filter.after() == null || offering.slot().start() >= filter.after())
            && (filter.before() == null || offering.slot().end() <= filter.before())
            && (filter.instructor().isBlank() || offering.instructor().equalsIgnoreCase(filter.instructor()))
            && (filter.department().isBlank() || course.department().equalsIgnoreCase(filter.department()));
    }

    private record Item(Offering offering, Decision decision, Eligibility.Evaluation evaluation, Registration previous, String fingerprint) {
        boolean reused() { return evaluation == null && previous != null; }
    }
    private record Plan(String student, Term term, Eligibility.Catalog catalog, List<Item> items, boolean abort) {}
    private record PlanResult(Batch batch, String student, String term) {}
}
