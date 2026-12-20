package edu.registration;

import static edu.registration.Domain.*;
import static edu.registration.RuleEngine.*;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** FR-ELIG-13 and FR-DEC-04. Evaluates every rule, then composes deterministic status and reasons. */
final class Eligibility {
    record Catalog(Map<String, Course> courses, Map<String, Offering> offerings, Map<String, Term> terms) {
        Catalog {
            courses = Map.copyOf(courses);
            offerings = Map.copyOf(offerings);
            terms = Map.copyOf(terms);
        }
        static Catalog load(Repository.Session session) {
            return new Catalog(index(session.courses(), Course::code), index(session.offerings(), Offering::id), index(session.terms(), Term::id));
        }
        private static <T> Map<String, T> index(List<T> items, Function<T, String> key) {
            return items.stream().collect(Collectors.toUnmodifiableMap(key, Function.identity()));
        }
        String nextTerm(String code, Term current) {
            return offerings.values().stream().filter(item -> item.code().equals(code) && item.status().equals("ACTIVE"))
                .map(item -> terms.get(item.term())).filter(Objects::nonNull)
                .filter(term -> Instant.parse(term.startsAt()).isAfter(Instant.parse(current.startsAt())))
                .min(Comparator.comparing(term -> Instant.parse(term.startsAt()))).map(Term::name).orElse(null);
        }
    }
    record Evaluation(Decision decision, EvaluationContext context, Prerequisites.Result prerequisites, double boost) {}

    private final Settings settings;
    private final RuleEngine engine;
    Eligibility(Settings settings, RuleEngine engine) {
        this.settings = settings;
        this.engine = engine;
    }

    /**
     * Evaluates every rule for one student and section and composes the decision.
     *
     * <p><b>Requires:</b> the offering's course exists in the catalog.
     * <b>Ensures:</b> all rules are evaluated (no short circuit) so every reason is reported; nothing is written.
     *
     * @param session scoped repository session
     * @param rules active rule set
     * @param catalog courses, sections and terms
     * @param data student and registrations
     * @param term term being registered
     * @param offering target section
     * @param planned sections already planned in the same batch
     * @param requested course codes requested together (co-requisites)
     * @param now evaluation time
     * @param ignore registration ID to exclude, used when re-evaluating
     * @return decision, frozen context and prerequisite result
     */
    Evaluation evaluate(Repository.Session session, RuleSet rules, Catalog catalog, Repository.StudentData data,
                        Term term, Offering offering, List<Offering> planned, Set<String> requested, Instant now, String ignore) {
        Student student = data.student();
        Course course = catalog.courses().get(offering.code());
        Prerequisites resolver = new Prerequisites(student.transcript(), catalog.courses(), code -> catalog.nextTerm(code, term));
        Prerequisites.Result prerequisites = resolver.evaluate(course.prerequisite());

        Set<String> current = new HashSet<>();
        Set<String> corequisites = new HashSet<>(requested);
        List<Slot> schedule = new ArrayList<>();
        CreditLoad load = new CreditLoad(0);
        int usedElectives = (int) student.transcript().entrySet().stream()
            .filter(entry -> entry.getValue() >= Prerequisites.GRADES.get("D"))
            .map(entry -> catalog.courses().get(entry.getKey())).filter(Objects::nonNull)
            .filter(completed -> completed.type().equals("ELECTIVE") && completed.programs().contains(student.program())).count();
        List<Offering> approved = new ArrayList<>(planned);
        for (Registration registration : data.registrations()) {
            if (!registration.term().equals(term.id()) || registration.id().equals(ignore)) continue;
            Offering existing = catalog.offerings().get(registration.offering());
            if (existing == null) continue;
            if (registration.decision().status() == Status.APPROVED) approved.add(existing);
            if (registration.decision().status() == Status.PENDING_MANUAL_REVIEW) current.add(existing.code());
        }
        for (Offering item : approved) {
            Course enrolled = catalog.courses().get(item.code());
            current.add(item.code());
            corequisites.add(item.code());
            schedule.add(item.slot());
            load = load.add(enrolled.credits());
            if (enrolled.type().equals("ELECTIVE") && enrolled.programs().contains(student.program())) usedElectives++;
        }
        int remaining = Math.max(0, student.requiredElectives() - usedElectives);
        String relevance = course.programs().contains(student.program()) ? "PROGRAM" : course.freeElective() ? "FREE" : "NONE";
        Map<String, Object> attributes = new HashMap<>(session.attributes(student, course, offering));
        attributes.putAll(settings.policy);
        attributes.put("student.dept", student.department());
        attributes.put("student.credits_this_term", load.total());
        attributes.put("student.remaining_electives", remaining);
        attributes.put("course.applicability", relevance);
        attributes.put("course.active", course.active() ? "YES" : "NO");
        attributes.put("course.consent", course.consent() ? "YES" : "NO");
        attributes.put("offering.enrolled", offering.enrolled());
        attributes.put("offering.capacity", offering.capacity());
        attributes.put("term.id", term.id());
        var context = new EvaluationContext(student, course, offering, term, now, load.total(), remaining, relevance, current,
            corequisites, schedule, prerequisites.missing(), attributes);
        List<Outcome> outcomes = engine.evaluate(rules, context, resolver);
        Status status = compose(outcomes, offering.waitlist());
        List<Issue> reasons = outcomes.stream()
            .filter(outcome -> outcome.effect() == Effect.REJECT || outcome.effect() == Effect.ESCALATE || outcome.effect() == Effect.WAITLIST)
            .map(Eligibility::issue).distinct().toList();
        List<Issue> warnings = outcomes.stream().filter(outcome -> outcome.effect() == Effect.WARN).map(Eligibility::issue).distinct().toList();
        double boost = outcomes.stream().filter(outcome -> outcome.effect() == Effect.BOOST).mapToDouble(Outcome::boost).sum();
        List<Missing> missing = reasons.stream().anyMatch(issue -> issue.code() == Reason.PREREQ_MISSING) ? prerequisites.missing() : List.of();
        Decision decision = new Decision(offering.id(), course.code(), status, reasons, warnings, missing, rules.version(), "", "");
        return new Evaluation(decision, context, prerequisites, Math.min(settings.boostCap, boost));
    }

    /**
     * Combines rule outcomes into one status with fixed precedence: REJECT, then ESCALATE, then WAITLIST, then APPROVE.
     *
     * <b>Ensures:</b> a WAITLIST outcome on a section without a waitlist becomes REJECTED; WARN and BOOST never change the status; deterministic.
     *
     * @param outcomes all fired outcomes
     * @param waitlist whether the section accepts a waitlist
     * @return decision status
     */
    static Status compose(List<Outcome> outcomes, boolean waitlist) {
        Set<Effect> effects = outcomes.stream().map(Outcome::effect).collect(Collectors.toSet());
        if (effects.contains(Effect.REJECT) || effects.contains(Effect.WAITLIST) && !waitlist) return Status.REJECTED;
        if (effects.contains(Effect.ESCALATE)) return Status.PENDING_MANUAL_REVIEW;
        if (effects.contains(Effect.WAITLIST)) return Status.WAITLISTED;
        return Status.APPROVED;
    }

    static Decision unavailable(String reference, String term, String version) {
        String message = "No matching offering exists in " + term + ".";
        return new Decision(reference, reference.split("-")[0], Status.REJECTED,
            List.of(new Issue(Reason.COURSE_NOT_OFFERED, message, Reason.COURSE_NOT_OFFERED.nextStep)), List.of(), List.of(), version, "", "");
    }

    static Issue issue(Reason reason) { return issue(new Outcome(Effect.REJECT, reason, "", 0)); }

    private static Issue issue(Outcome item) {
        String message = item.message().isBlank() ? switch (item.reason()) {
            case COURSE_NOT_OFFERED -> "This course or section is inactive.";
            case WINDOW_CLOSED -> "Registration is closed for this cohort.";
            case SEATS_FULL -> "The section has no open seats.";
            case PREREQ_MISSING -> "One or more prerequisites are unmet.";
            case COREQ_MISSING -> "One or more required co-requisites are missing.";
            case ALREADY_TAKEN -> "This course is completed, enrolled, or awaiting review.";
            case HOLD_ACTIVE -> "A blocking hold applies to this student.";
            case LEVEL_NOT_ALLOWED -> "This course is below the program's minimum level.";
            case CREDIT_LIMIT -> "Adding this course exceeds the credit limit.";
            case TIME_CLASH -> "This section overlaps another approved section.";
            case THESIS_GATE -> "The thesis enrollment requirements are unmet.";
            case PROGRAM_NOT_APPLICABLE -> "This course does not count toward this degree program.";
            case BELOW_MIN_CREDITS -> "The term load is below the recommended minimum.";
            case BATCH_NOT_APPROVED -> "At least one requested course could not be approved.";
            case COREQ_UNAVAILABLE -> "A required course in this batch could not be approved.";
            case MANUAL_REVIEW_DENIED -> "The reviewer declined the request.";
            default -> item.reason().nextStep;
        } : item.message();
        return new Issue(item.reason(), message, item.reason().nextStep);
    }

    /** AF is the total credit value. RI requires a nonnegative integer. */
    private record CreditLoad(int total) {
        CreditLoad {
            if (total < 0) throw new IllegalArgumentException("Negative term credit load");
            assert checkRep(total);
        }
        CreditLoad add(int credits) {
            assert checkRep(total);
            var result = new CreditLoad(Math.addExact(total, credits));
            assert checkRep(result.total);
            return result;
        }
        private static boolean checkRep(int value) { return value >= 0; }
    }
}
