package edu.registration;

import static edu.registration.Domain.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

interface Repository {
    enum Data {
        READ_ELIGIBILITY, SUBMIT, RECOMMEND, STATUS, TRANSCRIPT, WITHDRAW, REQUEST_OVERRIDE,
        REVIEW, CONSENT, MANAGE_CAPACITY, MANAGE_RULES, AUDIT, SEARCH, MATCH_SUPERVISOR
    }

    record StudentData(Student student, List<Registration> registrations) {
        public StudentData { registrations = List.copyOf(registrations); }
    }

    interface Session {
        Actor actor();
        StudentData student(String id, Data operation);
        List<Course> courses();
        List<Offering> offerings();
        Term term(String id);
        List<Term> terms();
        Policy activePolicy(String department);
        List<Policy> policies(String department);
        void activate(Policy policy);
        void authorizeDepartment(Data operation, String department);
        List<Registration> waitlist(String offering);
        int waitlistPosition(Registration registration);
        StudentData promotionCandidate(Registration waiting);
        boolean reserve(Offering expected);
        void release(Offering expected);
        Offering updateCapacity(Offering offering, int capacity);
        Registration registration(String id, Data operation);
        Registration saveRegistration(String id, String student, Offering offering, Decision decision, Instant at, String fingerprint);
        void audit(String student, String action, String version, String outcome, List<String> reasons,
                   Map<String, String> inputs, Instant at, Decision detail);
        List<Audit> auditLog(String student);
        Audit decision(String id);
        List<Notice> notices(String student);
        void notify(Registration registration, String message, Instant at);
        void confirm(Confirmation confirmation);
        Confirmation consume(String tokenHash, String action, Instant now);
        List<Review> reviews();
        Review review(String id);
        StudentData reviewCandidate(Registration registration);
        void saveReview(Review review);
        List<Review> reviewsFor(Registration registration);
        List<Supervisor> supervisors();
        List<SupervisorMatch> supervisorMatches(String student);
        void saveSupervisorMatch(SupervisorMatch match);
        Map<String, Object> attributes(Student student, Course course, Offering offering);
    }

    /** Resolve a token and run a scoped unit of work, rolling back writes on failure. */
    <T> T execute(String token, String action, Instant at, Function<Session, T> work);
    /**
     * Validates a token.
     *
     * @param token bearer token of the caller (resolved to a role and scope on every request)
     * @throws Fault {@code UNAUTHENTICATED} for a bad token, {@code FORBIDDEN} without the permission, or a validation fault
     */
    void authenticate(String token);
}
