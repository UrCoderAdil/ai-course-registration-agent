package edu.registration;

import static edu.registration.Domain.*;

import java.util.*;

final class StudentCourseScorer implements CompatibilityScorer<Student, StudentCourseScorer.Pair> {
    record Pair(Eligibility.Evaluation evaluation, Eligibility.Catalog catalog) {}
    private static final List<String> COMPONENTS = List.of("prereq_readiness", "degree_relevance", "interest_match",
        "performance_fit", "schedule_load", "availability");
    private final Settings settings;
    StudentCourseScorer(Settings settings) { this.settings = settings; }

    @Override public Score score(Student student, Pair pair) {
        var evaluation = pair.evaluation();
        var context = evaluation.context();
        var course = context.course();
        var offering = context.offering();
        double degree = switch (context.applicability()) {
            case "PROGRAM" -> context.remainingElectives() > 0 && course.type().equals("ELECTIVE") ? 1.0 : 0.6;
            case "FREE" -> 0.6;
            default -> 0.2;
        };
        var prerequisite = evaluation.prerequisites().grades().stream().mapToDouble(value -> value / 4).average();
        var performance = student.transcript().entrySet().stream().filter(item -> {
            Course related = pair.catalog().courses().get(item.getKey());
            return related != null && (course.department().equals(related.department()) || !Collections.disjoint(course.tags(), related.tags()));
        }).mapToDouble(item -> item.getValue() / 4).average();
        boolean interestKnown = !student.interests().isEmpty() && !course.tags().isEmpty();
        double limit = (double) settings.policy.get("policy.maxCredits");
        double projected = context.credits() + course.credits();
        boolean clash = context.schedule().stream().anyMatch(offering.slot()::overlaps);
        double load = clash ? 0 : 1 - 0.5 * Math.max(0, projected - limit / 2) / (limit / 2);
        double availability = offering.capacity() == 0 ? 0 : (double) offering.free() / offering.capacity();
        List<Double> inputs = List.of(prerequisite.orElse(0.5), degree, interestKnown ? jaccard(student.interests(), course.tags()) : 0.5,
            performance.orElse(0.5), clamp(load), availability);
        Map<String, Component> components = new LinkedHashMap<>();
        for (int index = 0; index < COMPONENTS.size(); index++) {
            components.put(COMPONENTS.get(index), new Component(inputs.get(index), settings.weights.get(index)));
        }
        boolean eligible = evaluation.decision().status() == Status.APPROVED;
        double boost = eligible ? evaluation.boost() : 0;
        double raw = eligible ? weighted(components.values(), boost) : 0;
        List<String> flags = new ArrayList<>();
        int unknown = (interestKnown ? 0 : 1) + (performance.isPresent() ? 0 : 1)
            + (!prerequisite.isPresent() && course.prerequisite() != null ? 1 : 0);
        if (unknown > 0) flags.add("LOW_DATA");
        if (offering.free() > 0 && availability < settings.lowSeats) flags.add("LOW_SEATS");
        String explanation = eligible ? progress(context) + " " + (interestKnown && inputs.get(2) > 0
            ? "Its topics match your recorded interests." : "The ranking reflects your degree plan, schedule, and available seats.")
            : "This section cannot be recommended in its current state. Check the decision reasons for your next step.";
        long hundredths = Math.round(raw * 100);
        double displayed = hundredths / 100.0;
        String band = !eligible ? "INELIGIBLE" : displayed >= settings.strong ? "STRONG" : displayed >= settings.good ? "GOOD"
            : displayed >= settings.fair ? "FAIR" : "WEAK";
        return new Score(displayed, raw, band, (COMPONENTS.size() - unknown) / (double) COMPONENTS.size(),
            components, boost, flags, explanation);
    }

    static double weighted(Collection<Component> components, double boost) {
        return clamp(components.stream().mapToDouble(value -> value.value() * value.weight()).sum() + boost);
    }

    static String progress(EvaluationContext context) {
        if (!context.course().type().equals("ELECTIVE")) return "Counts toward your program's " + context.course().type().toLowerCase(Locale.ROOT) + " requirements.";
        if (context.applicability().equals("PROGRAM") && context.remainingElectives() > 0) {
            return "Fills 1 of " + context.remainingElectives() + " remaining elective slots.";
        }
        return context.applicability().equals("NONE") ? "Does not count toward your degree plan." : "Counts as a free elective.";
    }

    private static double jaccard(Set<String> left, Set<String> right) {
        long overlap = left.stream().filter(right::contains).count();
        return (double) overlap / (left.size() + right.size() - overlap);
    }

    private static double clamp(double value) { return Math.max(0, Math.min(1, value)); }
}
