package edu.registration;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Immutable snapshots exchanged by the repository, rules and API. */
final class Domain {
    private Domain() {}

    enum Role { STUDENT, BRANCH_OFFICER, ADVISOR, DEPT_ADMIN, SYS_ADMIN }
    enum Scope { SELF, ADVISEES, DEPT, ALL }
    enum Status { APPROVED, REJECTED, WAITLISTED, PENDING_MANUAL_REVIEW, WITHDRAWN }
    enum Kind { HARD, SOFT, RANK }
    enum Effect { APPROVE, REJECT, WAITLIST, ESCALATE, WARN, BOOST }
    enum Reason {
        COURSE_NOT_OFFERED("Choose an active section this term."),
        WINDOW_CLOSED("Check your cohort's registration dates."),
        SEATS_FULL("Choose another section or check your waitlist position."),
        PREREQ_MISSING("Complete the listed prerequisites or ask your advisor about equivalents."),
        COREQ_MISSING("Add the required co-requisites to the same submission."),
        ALREADY_TAKEN("Check your transcript or current registrations."),
        HOLD_ACTIVE("Contact the office responsible for your hold."),
        LEVEL_NOT_ALLOWED("Choose a course at your program level."),
        CREDIT_LIMIT("Remove a course or choose one with fewer credits."),
        LOW_CGPA_OVERLOAD("Ask your advisor to review your credit load."),
        TIME_CLASH("Choose a section with a different time."),
        THESIS_GATE("Check your completed credits and CGPA with your advisor."),
        CROSS_DEPT_CONSENT("The section instructor must review this request."),
        INSTRUCTOR_CONSENT("The section instructor must review this request."),
        PROGRAM_NOT_APPLICABLE("Choose a course that counts toward your program."),
        BELOW_MIN_CREDITS("Consider adding credits to reach the term's minimum load."),
        BATCH_NOT_APPROVED("Resolve the other decisions and resubmit the batch."),
        COREQ_UNAVAILABLE("Choose co-requisite sections that can be approved together."),
        MANUAL_REVIEW_DENIED("Contact your advisor if you need more information.");

        final String nextStep;
        Reason(String nextStep) { this.nextStep = nextStep; }
    }

    record Actor(String id, Role role, String department, String tokenHash) {}
    record Permission(Role role, String operation, Scope scope) {}
    record Student(String id, String department, String program, String cohort, String advisor, double cgpa,
                   int completedCredits, int minLevel, int requiredElectives, Map<String, Double> transcript,
                   Set<String> interests, Set<String> holds) {
        Student {
            transcript = Map.copyOf(transcript);
            interests = Set.copyOf(interests);
            holds = Set.copyOf(holds);
        }
    }
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "node")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = Required.class, name = "course"),
        @JsonSubTypes.Type(value = All.class, name = "and"),
        @JsonSubTypes.Type(value = Any.class, name = "or")
    })
    sealed interface Prerequisite permits Required, All, Any {}
    record Required(String code, double minGrade) implements Prerequisite {}
    record All(List<Prerequisite> children) implements Prerequisite {
        All { children = List.copyOf(children); }
    }
    record Any(List<Prerequisite> children) implements Prerequisite {
        Any { children = List.copyOf(children); }
    }
    record Course(String code, String title, String department, String type, int level, int credits,
                  boolean active, String description, Set<String> tags, Set<String> programs,
                  boolean freeElective, Prerequisite prerequisite, Set<String> equivalents,
                  Set<String> corequisites, boolean consent) {
        Course {
            tags = Set.copyOf(tags);
            programs = Set.copyOf(programs);
            equivalents = Set.copyOf(equivalents);
            corequisites = Set.copyOf(corequisites);
        }
    }
    /**
     * Inclusive registration window. Invariant: both ends are ISO-8601 instants and {@code opens <= closes}.
     * Enforced at construction so malformed term data fails when it is loaded, not in the middle of an
     * eligibility evaluation (BUG-2).
     */
    record Window(String opens, String closes) {
        Window {
            Instant from = instant(opens), to = instant(closes);
            if (from.isAfter(to)) throw new IllegalArgumentException("Window closes before it opens");
        }
        private static Instant instant(String value) {
            if (value == null) throw new IllegalArgumentException("Window time is required");
            try { return Instant.parse(value); }
            catch (java.time.format.DateTimeParseException bad) { throw new IllegalArgumentException("Invalid window time: " + value, bad); }
        }
        boolean contains(Instant time) {
            return !time.isBefore(Instant.parse(opens)) && !time.isAfter(Instant.parse(closes));
        }
    }
    record Term(String id, String name, String startsAt, String addDropDeadline, Map<String, Window> windows) {
        Term { windows = Map.copyOf(windows); }
    }
    record Slot(Set<String> days, int start, int end) {
        Slot {
            days = Set.copyOf(days);
            if (start < 0 || start >= end || end > 1440) throw new IllegalArgumentException("Invalid time slot");
        }
        boolean overlaps(Slot other) {
            return start < other.end && other.start < end && days.stream().anyMatch(other.days::contains);
        }
    }
    record Offering(String id, String code, String term, String section, String instructor, String status,
                    boolean waitlist, Slot slot, int capacity, int enrolled) {
        Offering {
            if (capacity < 0 || enrolled < 0 || enrolled > capacity) throw new IllegalArgumentException("Invalid occupancy");
        }
        int free() { return capacity - enrolled; }
    }
    record Request(String term, List<String> offerings, boolean allOrNone) {
        Request { offerings = List.copyOf(offerings); }
    }
    record Missing(String code, double minimumGrade, String nextTerm, String path) {}
    record Issue(Reason code, String message, String nextStep) {}
    record Decision(String offeringId, String course, Status status, List<Issue> reasons, List<Issue> warnings,
                    List<Missing> missing, String ruleVersion, String decisionId, String registrationId) {
        Decision {
            reasons = List.copyOf(reasons);
            warnings = List.copyOf(warnings);
            missing = List.copyOf(missing);
        }
        Decision identified(String decision, String registration) {
            return new Decision(offeringId, course, status, reasons, warnings, missing, ruleVersion, decision, registration);
        }
    }
    record Registration(String id, String student, String term, String offering, Decision decision, String timestamp,
                        long order, String fingerprint) {}
    record Policy(String version, String department, String source, String actor, String createdAt, boolean active) {}
    record Audit(String id, String principal, Role role, String student, String action, String ruleVersion,
                 String decision, List<String> reasonCodes, Map<String, String> inputs, String timestamp, Decision detail) {
        Audit {
            reasonCodes = List.copyOf(reasonCodes);
            inputs = Map.copyOf(inputs);
        }
    }
    record Notice(String id, String student, String registration, Status status, String message, String timestamp) {}
    record Review(String id, String student, String registration, String assignee, Role role,
                  String justification, String status, Decision evidence) {}
    record Confirmation(String tokenHash, String principal, String student, String action, Request request,
                        String registration, String expiresAt, boolean used) {}
    record EvaluationContext(Student student, Course course, Offering offering, Term term, Instant now,
                             int credits, int remainingElectives, String applicability, Set<String> current,
                             Set<String> requested, List<Slot> schedule, List<Missing> missing,
                             Map<String, Object> attributes) {
        EvaluationContext {
            current = Set.copyOf(current);
            requested = Set.copyOf(requested);
            schedule = List.copyOf(schedule);
            missing = List.copyOf(missing);
            attributes = Map.copyOf(attributes);
        }
    }
    record Component(double value, double weight) {}
    record Score(double score, double rawScore, String band, double confidence, Map<String, Component> components,
                 double boost, List<String> flags, String explanation) {
        Score { components = Map.copyOf(components); flags = List.copyOf(flags); }
    }
    record Recommendation(Offering offering, String title, int credits, Score compatibility, String degreeProgress, Set<String> tags) {
        Recommendation { tags = Set.copyOf(tags); }
    }
    record Recommendations(List<Recommendation> results, String message, Map<Reason, Integer> blockers) {
        Recommendations { results = List.copyOf(results); blockers = Map.copyOf(blockers); }
    }
    record Batch(List<Decision> decisions, Recommendations alternatives, Map<String, Score> compatibility) {
        Batch { decisions = List.copyOf(decisions); compatibility = Map.copyOf(compatibility); }
    }
    record SearchFilter(String query, Integer credits, String day, Integer after, Integer before,
                        String instructor, String department, int limit, boolean includeWeak) {}
    record Listing(Offering offering, String title, int credits, String department, Set<String> tags, String description) {}
    record CatalogPage(List<Listing> items, int total, int offset, int limit) {
        CatalogPage { items = List.copyOf(items); }
    }
    record Summary(String confirmationToken, String expiresAt, String action, String student,
                   Request request, String registration, List<Decision> decisions) {}
    record Withdrawal(Decision decision, int promotions) {}
    record AccountStatus(List<Registration> registrations, Map<String, Integer> waitlistPositions,
                         int credits, List<Notice> notifications, Window registrationWindow) {
        AccountStatus {
            registrations = List.copyOf(registrations);
            waitlistPositions = Map.copyOf(waitlistPositions);
            notifications = List.copyOf(notifications);
        }
    }
    record Resolution(String input, String status, List<Listing> matches) {}
    record Supervisor(String id, String name, String title, String department, List<String> areas, List<String> methods,
                      String profile, List<String> publications, int maxStudents, int currentStudents, boolean accepting) {
        Supervisor {
            if (id == null || id.isBlank() || name == null || name.isBlank() || title == null || department == null || profile == null) {
                throw new IllegalArgumentException("A supervisor needs an id, name, title, department and profile");
            }
            if (currentStudents < 0 || maxStudents < 0) throw new IllegalArgumentException("Invalid student count for supervisor " + id);
            areas = areas == null ? List.of() : List.copyOf(areas);
            methods = methods == null ? List.of() : List.copyOf(methods);
            publications = publications == null ? List.of() : List.copyOf(publications);
        }
        int openPlaces() { return Math.max(0, maxStudents - currentStudents); }
        boolean available() { return accepting && openPlaces() > 0; }
    }
    /** One supervisor's score (0 to 100) for a thesis, with the reason for it. */
    record SupervisorFit(String supervisorId, String name, int score, String reason) {}
    /** Stored verdict. {@code ranking} covers every supervisor available at the time and starts with {@code supervisor}. */
    record SupervisorMatch(String id, String student, String title, String description, Supervisor supervisor, String reasoning,
                           List<SupervisorFit> ranking, String model, String timestamp) {
        SupervisorMatch { ranking = List.copyOf(ranking); }
    }
    record SupervisorDesk(List<Supervisor> supervisors, List<SupervisorMatch> matches) {
        SupervisorDesk { supervisors = List.copyOf(supervisors); matches = List.copyOf(matches); }
    }

    static final class Fault extends RuntimeException {
        final String code;
        final int http;
        final String field;
        Fault(String code, int http, String message, String field) {
            super(message); this.code = code; this.http = http; this.field = field;
        }
        static Fault invalid(String field, String message) { return new Fault("INVALID_REQUEST", 400, message, field); }
        static Fault missing(String field) { return new Fault("NOT_FOUND", 404, "No matching " + field + " was found.", field); }
        static Fault forbidden(String permission) { return new Fault("FORBIDDEN", 403, "Missing permission " + permission + ".", permission); }
        static Fault unauthenticated() { return new Fault("UNAUTHENTICATED", 401, "Sign in to use registration tools.", ""); }
        static Fault conflict(String message) { return new Fault("CONFLICT", 409, message, ""); }
    }
}
