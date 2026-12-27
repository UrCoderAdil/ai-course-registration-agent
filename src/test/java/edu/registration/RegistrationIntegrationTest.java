package edu.registration;

import static edu.registration.Domain.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;

class RegistrationIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-03T12:00:00Z");
    private H2Repository.Opened opened;
    private RegistrationService service;

    /** Another database adapter must pass every test in this class. */
    H2Repository.Opened database() throws Exception {
        return H2Repository.open("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "", NOW, false);
    }

    @BeforeEach void open() throws Exception {
        opened = database();
        service = new RegistrationService(opened.repository(), Settings.load(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach void close() { opened.repository().close(); }

    @Test void approvalIsAuditedAndResubmissionIsIdempotent() {
        String student = token("S001");
        assertEquals(6, service.status(student, null, "DEMO").credits());
        var preview = service.previewSubmit(student, null, request("CS545"));
        assertEquals(Status.APPROVED, preview.decisions().get(0).status());
        assertEquals(6, service.status(student, null, "DEMO").credits());
        Decision first = service.submit(student, preview.confirmationToken()).decisions().get(0);
        assertEquals(Status.APPROVED, first.status());
        assertEquals(List.of(), first.reasons());
        Decision second = submit(student, request("CS545")).decisions().get(0);
        assertEquals(first, second);
        assertEquals(9, service.status(student, null, "DEMO").credits());
        assertEquals(first, service.explain(student, first.decisionId(), null));
        assertEquals(first, service.explain(student, null, first.registrationId()));
        assertEquals("default-v1", first.ruleVersion());
        assertEquals(1, service.auditLog(student, null).stream().filter(item -> item.action().equals("SUBMIT")).count());
        verifyFault("CONFLICT", () -> service.submit(student, preview.confirmationToken()));
    }

    @Test void evaluatesMultipleFailuresAndBuildsEligibleAlternatives() {
        var held = service.check(token("S014"), null, request("CS560"));
        Decision failed = held.decisions().get(0);
        assertEquals(Status.REJECTED, failed.status());
        assertEquals(Set.of(Reason.HOLD_ACTIVE, Reason.PREREQ_MISSING), codes(failed));
        assertTrue(failed.missing().stream().anyMatch(node -> node.code().equals("CS510") && node.nextTerm().equals("Next demo term")));
        assertTrue(held.alternatives().results().isEmpty());
        assertTrue(held.alternatives().blockers().containsKey(Reason.HOLD_ACTIVE));
        assertEquals(0.0, held.compatibility().get("CS560-DEMO-A").score());
        var other = service.check(token("S003"), null, request("CS591"));
        assertTrue(codes(other.decisions().get(0)).contains(Reason.PREREQ_MISSING));
        assertTrue(other.decisions().get(0).missing().size() <= 3);
        assertTrue(other.alternatives().results().size() >= 3);
        double previous = 1;
        for (Recommendation item : other.alternatives().results()) {
            assertTrue(item.offering().free() > 0);
            assertTrue(item.compatibility().rawScore() <= previous);
            assertFalse(item.degreeProgress().isBlank());
            assertEquals(6, item.compatibility().components().size());
            previous = item.compatibility().rawScore();
        }
    }

    @Test void enforcesActorAndDepartmentScopesAndAuditsDeniedReads() {
        verifyFault("UNAUTHENTICATED", () -> service.transcript(null, null));
        verifyFault("UNAUTHENTICATED", () -> service.transcript("invalid", null));
        verifyFault("FORBIDDEN", () -> service.transcript(token("S003"), "S004"));
        assertFalse(service.transcript(token("S003"), null).isEmpty());
        assertFalse(service.transcript(token("B001"), "S004").isEmpty());
        assertFalse(service.transcript(token("A001"), "S003").isEmpty());
        verifyFault("FORBIDDEN", () -> service.transcript(token("A001"), "S020"));
        verifyFault("FORBIDDEN", () -> service.transcript(token("D001"), "S020"));
        verifyFault("FORBIDDEN", () -> service.transcript(token("X001"), "S003"));
        verifyFault("FORBIDDEN", () -> service.previewSubmit(token("A001"), "S003", request("CS545")));
        assertTrue(service.auditLog(token("S003"), null).stream().anyMatch(item -> item.action().equals("DENIAL")));
        var privateDecision = service.check(token("S004"), null, request("CS545")).decisions().get(0);
        verifyFault("FORBIDDEN", () -> service.explain(token("S003"), privateDecision.decisionId(), null));
        verifyFault("FORBIDDEN", () -> service.capacity(token("A001"), "CS545-DEMO-A", 30));
        verifyFault("FORBIDDEN", () -> service.capacity(token("D001"), "DS575-DEMO-A", 30));
    }

    @Test void allOrNoneAndCorequisitesPreserveCoherentSeats() {
        String one = token("S003");
        Batch blocked = submit(one, new Request("DEMO", List.of("CS545", "CS531"), true));
        assertEquals(Set.of(Reason.BATCH_NOT_APPROVED), codes(blocked.decisions().get(0)));
        assertEquals(Set.of(Reason.SEATS_FULL), codes(blocked.decisions().get(1)));
        assertTrue(service.status(one, null, "DEMO").registrations().isEmpty());

        assertEquals(Set.of(Reason.COREQ_MISSING), codes(service.check(one, null, request("CS570")).decisions().get(0)));
        Batch pair = submit(one, new Request("DEMO", List.of("CS570", "CS571"), true));
        assertTrue(pair.decisions().stream().allMatch(item -> item.status() == Status.APPROVED));

        service.capacity(token("D001"), "CS571-DEMO-A", 7);
        Batch unavailable = submit(token("S004"), request("CS570", "CS571"));
        assertEquals(Status.REJECTED, unavailable.decisions().get(0).status());
        assertTrue(codes(unavailable.decisions().get(0)).contains(Reason.COREQ_MISSING));
        assertEquals(Status.REJECTED, unavailable.decisions().get(1).status());
        assertEquals(Set.of(Reason.SEATS_FULL, Reason.COREQ_MISSING), codes(unavailable.decisions().get(1)));
    }

    @Test void checksLimitsEquivalentsClashesAndWindows() {
        var overload = service.check(token("S002"), null, request("CS545")).decisions().get(0);
        assertEquals(Status.PENDING_MANUAL_REVIEW, overload.status());
        assertEquals(Set.of(Reason.LOW_CGPA_OVERLOAD), codes(overload));
        String nearLimit = token("S006");
        assertEquals(Status.APPROVED, submit(nearLimit, request("CS545")).decisions().get(0).status());
        assertTrue(codes(service.check(nearLimit, null, request("CS555")).decisions().get(0)).contains(Reason.CREDIT_LIMIT));

        String withEquivalent = token("S005");
        assertEquals(Status.APPROVED, service.check(withEquivalent, null, request("CS545")).decisions().get(0).status());
        var clash = submit(withEquivalent, request("CS545", "CS532")).decisions().get(1);
        assertTrue(codes(clash).contains(Reason.TIME_CLASH));
        assertEquals(Set.of(Reason.WINDOW_CLOSED), codes(service.check(token("S019"), null, request("CS545")).decisions().get(0)));
        assertEquals(Set.of(Reason.LEVEL_NOT_ALLOWED, Reason.PROGRAM_NOT_APPLICABLE),
            codes(service.check(token("S003"), null, request("CS450")).decisions().get(0)));
        assertEquals(Set.of(Reason.THESIS_GATE, Reason.INSTRUCTOR_CONSENT),
            codes(service.check(token("S015"), null, request("CS599")).decisions().get(0)));
        assertEquals(Set.of(Reason.COURSE_NOT_OFFERED), codes(service.check(token("S003"), null, request("CS999")).decisions().get(0)));
        assertEquals(Set.of(Reason.ALREADY_TAKEN), codes(service.check(token("S003"), null, request("CS501")).decisions().get(0)));
        verifyFault("INVALID_REQUEST", () -> service.check(token("S003"), null, request("CS545", "CS545-DEMO-A")));
    }

    @Test void withdrawalPromotesAndSharesOnlyTheCountWithTheWithdrawer() {
        String first = token("S003"), second = token("S004");
        Decision available = submit(first, request("CS530")).decisions().get(0);
        Decision waiting = submit(second, request("CS530")).decisions().get(0);
        assertEquals(Status.APPROVED, available.status());
        assertEquals(Status.WAITLISTED, waiting.status());
        assertEquals(Set.of(Reason.SEATS_FULL), codes(waiting));
        assertEquals(1, service.status(second, null, "DEMO").waitlistPositions().get(waiting.registrationId()));
        var preview = service.previewWithdraw(first, available.registrationId());
        verifyFault("CONFLICT", () -> service.withdraw(second, preview.confirmationToken()));
        Withdrawal withdrawn = service.withdraw(first, preview.confirmationToken());
        assertEquals(Status.WITHDRAWN, withdrawn.decision().status());
        assertEquals(1, withdrawn.promotions());
        var status = service.status(second, null, "DEMO");
        assertEquals(Status.APPROVED, status.registrations().get(0).decision().status());
        assertTrue(status.notifications().stream().anyMatch(item -> item.message().contains("promoted")));
    }

    @Test void routesConsentToAssignedInstructorAndRecordsJustification() {
        String student = token("S003");
        Decision needingConsent = submit(student, request("DS575")).decisions().get(0);
        assertEquals(Status.PENDING_MANUAL_REVIEW, needingConsent.status());
        assertEquals(Set.of(Reason.CROSS_DEPT_CONSENT), codes(needingConsent));
        Review review = service.reviews(token("A002")).get(0);
        assertEquals(needingConsent, review.evidence());
        assertTrue(service.reviews(token("A001")).isEmpty());
        verifyFault("FORBIDDEN", () -> service.resolveReview(token("A001"), review.id(), true, "Approved by instructor."));
        Decision approved = service.resolveReview(token("A002"), review.id(), true, "Instructor accepts the cross-department elective.");
        assertEquals(Status.APPROVED, approved.status());
        assertTrue(service.auditLog(student, null).stream().anyMatch(entry -> entry.action().equals("CONSENT")
            && entry.inputs().containsKey("justification")));
    }

    @Test void invalidPolicyDoesNotReplaceActiveVersion() {
        String admin = token("D001"), student = token("S003");
        var update = service.activate(admin, "CS", "R01 HARD: WHEN HAS_HOLD() THEN REJECT HOLD_ACTIVE;");
        assertThrows(RuleEngine.InvalidPolicy.class, () -> service.activate(admin, "CS", "R02 WHEN student.nope > 1 THEN REJECT HOLD_ACTIVE"));
        assertEquals(update.version(), service.check(student, null, request("CS545")).decisions().get(0).ruleVersion());
        var history = service.policies(admin, "CS");
        assertEquals(List.of("default-v1", update.version()), history.stream().map(Policy::version).toList());
        assertFalse(history.get(0).active());
        assertTrue(history.get(1).active());
        verifyFault("FORBIDDEN", () -> service.activate(admin, "DATA", Seed.defaultRules()));
    }

    @Test void scopedStaffOverrideRequiresJustificationAndKeepsTheAuditTrail() {
        String held = token("S014");
        Decision rejected = submit(held, request("CS555")).decisions().get(0);
        assertEquals(Set.of(Reason.HOLD_ACTIVE), codes(rejected));
        verifyFault("FORBIDDEN", () -> service.override(held, rejected.registrationId(), "Student cannot self-approve."));
        verifyFault("INVALID_REQUEST", () -> service.override(token("B001"), rejected.registrationId(), " "));
        Review request = service.requestOverride(held, rejected.registrationId(), "Hold review requested.");
        assertEquals(rejected, request.evidence());
        Decision approved = service.override(token("B001"), rejected.registrationId(), "Branch Officer cleared the exception.");
        assertEquals(Status.APPROVED, approved.status());
        assertTrue(service.reviews(token("B001")).stream().anyMatch(item -> item.id().equals(request.id()) && item.status().equals("APPROVED")));
        assertEquals("Branch Officer cleared the exception.", service.auditLog(held, null).stream()
            .filter(item -> item.action().equals("OVERRIDE")).findFirst().orElseThrow().inputs().get("justification"));
    }

    @Test void missingScoringDataHasNeutralComponentsAndConfidence() {
        SearchFilter filter = new SearchFilter("CS540", null, "", null, null, "", "", 5, false);
        Score score = service.recommend(token("S015"), null, "DEMO", filter, Set.of()).results().get(0).compatibility();
        assertTrue(score.flags().contains("LOW_DATA"));
        assertEquals(0.5, score.components().get("interest_match").value());
        assertEquals(0.5, score.components().get("performance_fit").value());
        assertTrue(score.confidence() > 0 && score.confidence() < 1);
    }

    @Test void catalogPagesAndExactOfferingDetailsRespectTheSelectedTerm() {
        String student = token("S001");
        SearchFilter filter = new SearchFilter("", null, "", null, null, "", "", 9, false);
        CatalogPage first = service.catalog(student, "DEMO", filter, 0);
        CatalogPage second = service.catalog(student, "DEMO", filter, 9);
        assertEquals(9, first.items().size());
        assertEquals(first.total(), second.total());
        assertTrue(second.items().stream().noneMatch(first.items()::contains));
        assertEquals(List.of("CS545-DEMO-A"), service.lookupOfferings(student, "DEMO", "CS545-DEMO-A,CS501-NEXT-A,CS545-DEMO-A")
            .stream().map(item -> item.offering().id()).toList());
        verifyFault("INVALID_REQUEST", () -> service.lookupOfferings(student, "DEMO", "CS545"));
        assertNotNull(service.status(token("S019"), null, "DEMO").registrationWindow());
        assertTrue(Instant.parse(service.status(token("S019"), null, "DEMO").registrationWindow().opens()).isAfter(NOW));
    }

    @Test void concurrentLastSeatAndTenSeatRacesNeverOverbook() throws Exception {
        assertRace("CS530", 1);
        service.capacity(token("D001"), "CS580-DEMO-A", 18);
        assertRace("CS580", 10);
    }

    private void assertRace(String code, int remaining) throws Exception {
        var selections = new ArrayList<Map.Entry<String, String>>();
        for (int number = 3; number <= 107; number++) {
            if (Set.of(6, 14, 15, 19, 20).contains(number)) continue;
            String token = token("S%03d".formatted(number));
            selections.add(Map.entry(token, service.previewSubmit(token, null, request(code)).confirmationToken()));
        }
        assertEquals(100, selections.size());
        var executor = Executors.newFixedThreadPool(100);
        var ready = new CountDownLatch(100);
        var start = new CountDownLatch(1);
        try {
            List<Future<Status>> jobs = new ArrayList<>();
            for (var selection : selections) {
                jobs.add(executor.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(10, TimeUnit.SECONDS));
                    return service.submit(selection.getKey(), selection.getValue()).decisions().get(0).status();
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            List<Status> results = new ArrayList<>();
            for (var job : jobs) results.add(job.get(25, TimeUnit.SECONDS));
            assertEquals(remaining, results.stream().filter(Status.APPROVED::equals).count());
            assertEquals(100 - remaining, results.stream().filter(Status.WAITLISTED::equals).count());
            var filtered = new SearchFilter(code, null, "", null, null, "", "", 5, true);
            assertEquals(0, service.search(token("S003"), "DEMO", filtered).get(0).offering().free());
        } finally { start.countDown(); executor.shutdownNow(); }
    }

    private static Request request(String... codes) { return new Request("DEMO", List.of(codes), false); }
    private String token(String id) { return opened.newTokens().get(id); }
    private Batch submit(String token, Request request) {
        return service.submit(token, service.previewSubmit(token, null, request).confirmationToken());
    }
    private static Set<Reason> codes(Decision decision) {
        return decision.reasons().stream().map(Issue::code).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
    private static void verifyFault(String code, org.junit.jupiter.api.function.Executable action) {
        assertEquals(code, assertThrows(Fault.class, action).code);
    }
}
