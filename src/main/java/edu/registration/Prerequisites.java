package edu.registration;

import static edu.registration.Domain.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.Function;

/** FR-ELIG-02 and FR-DSL-10. A transcript entry proves completion; its own prerequisites do not prove it. */
final class Prerequisites {
    static final Map<String, Double> GRADES = Map.ofEntries(
        Map.entry("A+", 4.0), Map.entry("A", 4.0), Map.entry("A-", 3.7), Map.entry("B+", 3.3),
        Map.entry("B", 3.0), Map.entry("B-", 2.7), Map.entry("C+", 2.3), Map.entry("C", 2.0),
        Map.entry("C-", 1.7), Map.entry("D+", 1.3), Map.entry("D", 1.0), Map.entry("D-", 0.7), Map.entry("F", 0.0));

    record Result(List<Missing> missing, List<Double> grades) {
        Result { missing = List.copyOf(missing); grades = List.copyOf(grades); }
        boolean met() { return missing.isEmpty(); }
    }

    private final Map<String, Double> transcript;
    private final Map<String, Course> catalog;
    private final Function<String, String> nextTerm;

    Prerequisites(Map<String, Double> transcript, Map<String, Course> catalog, Function<String, String> nextTerm) {
        this.transcript = Map.copyOf(transcript);
        this.catalog = Map.copyOf(catalog);
        this.nextTerm = nextTerm;
    }

    /**
     * Recursively evaluates a prerequisite tree against the transcript.
     *
     * <b>Ensures:</b> terminates: a course already on the current branch is not expanded again, so recursion depth is bounded by the catalog size; OR passes if any branch passes.
     *
     * @param prerequisite tree root, or {@code null} for none
     * @return unmet courses with their paths, or an empty list when satisfied
     */
    Result evaluate(Prerequisite prerequisite) {
        return visit(prerequisite, "prerequisites", Set.of());
    }

    /**
     * Tells whether a course (or an accepted equivalent) was completed with at least the given grade points.
     *
     * <b>Ensures:</b> cyclic equivalence references terminate through a visited set.
     *
     * @param code course code
     * @param minimum minimum grade points
     * @return {@code true} if the best recorded grade reaches the minimum
     */
    boolean completed(String code, double minimum) {
        return bestGrade(code, new HashSet<>()).stream().anyMatch(grade -> grade >= minimum);
    }

    private Result visit(Prerequisite node, String path, Set<String> chain) {
        if (node == null) return new Result(List.of(), List.of());
        if (node instanceof Required required) {
            String code = required.code();
            OptionalDouble grade = bestGrade(code, new HashSet<>());
            if (grade.isPresent() && grade.getAsDouble() >= required.minGrade()) {
                return new Result(List.of(), List.of(grade.getAsDouble()));
            }
            List<Missing> missing = new ArrayList<>();
            missing.add(new Missing(code, required.minGrade(), nextTerm.apply(code), path));
            Course course = catalog.get(code);
            if (course != null && !chain.contains(code)) {
                Set<String> visited = new HashSet<>(chain);
                visited.add(code);
                missing.addAll(visit(course.prerequisite(), path + "/" + code, visited).missing());
            }
            return new Result(missing, List.of());
        }
        boolean and = node instanceof All;
        List<Prerequisite> children = and ? ((All) node).children() : ((Any) node).children();
        List<Missing> missing = new ArrayList<>();
        List<Double> grades = new ArrayList<>();
        Result bestAlternative = null;
        for (int index = 0; index < children.size(); index++) {
            Result result = visit(children.get(index), path + "/" + (and ? "AND" : "OR") + "/" + (index + 1), chain);
            if (!and && result.met()) {
                if (bestAlternative == null || average(result) > average(bestAlternative)) bestAlternative = result;
            }
            missing.addAll(result.missing());
            grades.addAll(result.grades());
        }
        if (bestAlternative != null) return bestAlternative;
        return new Result(missing, grades);
    }

    private static double average(Result result) {
        return result.grades().stream().mapToDouble(Double::doubleValue).average().orElse(0);
    }

    private OptionalDouble bestGrade(String code, Set<String> visited) {
        if (!visited.add(code)) return OptionalDouble.empty();
        double best = Objects.requireNonNullElse(transcript.get(code), -1.0);
        Course course = catalog.get(code);
        if (course != null) {
            for (String equivalent : course.equivalents()) {
                best = Math.max(best, bestGrade(equivalent, visited).orElse(-1));
            }
        }
        return best >= 0 ? OptionalDouble.of(best) : OptionalDouble.empty();
    }
}
