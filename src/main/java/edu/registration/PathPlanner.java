package edu.registration;

import static edu.registration.Domain.*;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Recursive learning-pathway planner (CEP Phase 1: recursive search/routing).
 *
 * <p>Given a target course, a catalog and the set of courses a student has already completed, the planner
 * returns the shortest ordered list of courses that must still be taken so that every prerequisite of every
 * course on the list is satisfied by an earlier entry (a topological order that ends with the target).
 *
 * <h2>Recursive structure</h2>
 * {@code need(code)} is defined by structural recursion over the immutable prerequisite tree
 * ({@link Required}, {@link All}, {@link Any}).
 * <ul>
 *   <li><b>Base case 1</b> &ndash; the course is already completed: nothing is needed.</li>
 *   <li><b>Base case 2</b> &ndash; the course is not in the catalog: the branch is infeasible.</li>
 *   <li><b>Base case 3</b> &ndash; the course is already on the current recursion path: a prerequisite cycle,
 *       the branch is infeasible.</li>
 *   <li><b>Base case 4</b> &ndash; the course has no prerequisite: the plan is the course itself.</li>
 *   <li><b>Recursive case</b> &ndash; {@code All} unions the plans of its children (all must be feasible);
 *       {@code Any} keeps the feasible child plan with the fewest courses (ties broken by the
 *       lexicographically smallest list, so the result is deterministic).</li>
 * </ul>
 *
 * <h2>Termination proof</h2>
 * Let {@code V = |catalog| - |path|}, where {@code path} is the set of course codes on the current recursion
 * stack. Each recursive call to {@code need} adds one <em>new</em> code to {@code path} (a code already on the
 * path is Base case 3 and returns immediately), so {@code V} strictly decreases on every nested call. Calls with
 * {@code V = 0} cannot recurse further because every catalog code is on the path (Base case 2 or 3 applies).
 * {@code V} is a non-negative integer, hence recursion depth is at most {@code |catalog|} and the algorithm
 * terminates. The prerequisite tree under one course is finite (records are immutable and acyclic by
 * construction), so each loop over children is finite as well.
 */
final class PathPlanner {
    private PathPlanner() {}

    /** Thrown when the target cannot be reached (unknown course or every route passes through a cycle). */
    static final class NoPathException extends IllegalStateException {
        NoPathException(String message) { super(message); }
    }

    /**
     * Plans the remaining courses needed to complete {@code target}.
     *
     * <p><b>Requires:</b> {@code target}, {@code catalog} and {@code completed} are non-null; the catalog's keys
     * are course codes.<br>
     * <b>Ensures:</b> the returned list is immutable; contains no completed course and no duplicates; if the
     * target is not completed it is the last element; every prerequisite course referenced by a listed course is
     * either completed or appears earlier in the list; {@code Any} nodes are satisfied by their cheapest feasible
     * branch. The inputs are not modified.
     *
     * @param target    course code to reach
     * @param catalog   all known courses by code
     * @param completed codes of courses the student already holds
     * @return courses to take, prerequisites first; empty if {@code target} is already completed
     * @throws NullPointerException if an argument is null
     * @throws NoPathException      if {@code target} is unknown or no acyclic route to it exists
     */
    static List<String> plan(String target, Map<String, Course> catalog, Set<String> completed) {
        java.util.Objects.requireNonNull(target, "target");
        Map<String, Course> courses = Map.copyOf(catalog);
        Set<String> done = Set.copyOf(completed);
        Optional<List<String>> result = need(target, courses, done, Set.of());
        if (result.isEmpty()) throw new NoPathException("No acyclic route to " + target);
        List<String> plan = List.copyOf(result.get());
        assert wellFormed(plan, target, courses, done) : "planner postcondition violated";
        return plan;
    }

    private static Optional<List<String>> need(String code, Map<String, Course> catalog, Set<String> completed,
                                               Set<String> path) {
        if (completed.contains(code)) return Optional.of(List.of());          // base case 1
        Course course = catalog.get(code);
        if (course == null || path.contains(code)) return Optional.empty();   // base cases 2 and 3
        Set<String> deeper = new LinkedHashSet<>(path);
        deeper.add(code);                                                    // V strictly decreases
        Optional<List<String>> prerequisites = needs(course.prerequisite(), catalog, completed, deeper);
        if (prerequisites.isEmpty()) return Optional.empty();
        List<String> plan = new ArrayList<>(prerequisites.get());
        plan.add(code);
        return Optional.of(plan);
    }

    private static Optional<List<String>> needs(Prerequisite node, Map<String, Course> catalog, Set<String> completed,
                                                Set<String> path) {
        if (node == null) return Optional.of(List.of());                     // base case 4
        if (node instanceof Required required) return need(required.code(), catalog, completed, path);
        if (node instanceof All all) {
            LinkedHashSet<String> union = new LinkedHashSet<>();
            for (Prerequisite child : all.children()) {
                Optional<List<String>> part = needs(child, catalog, completed, path);
                if (part.isEmpty()) return Optional.empty();
                union.addAll(part.get());
            }
            return Optional.of(new ArrayList<>(union));
        }
        Optional<List<String>> best = Optional.empty();
        for (Prerequisite child : ((Any) node).children()) {
            Optional<List<String>> part = needs(child, catalog, completed, path);
            if (part.isPresent() && (best.isEmpty() || better(part.get(), best.get()))) best = part;
        }
        return best;
    }

    private static boolean better(List<String> candidate, List<String> incumbent) {
        if (candidate.size() != incumbent.size()) return candidate.size() < incumbent.size();
        return String.join(",", candidate).compareTo(String.join(",", incumbent)) < 0;
    }

    /** Postcondition check used by {@code assert}: order, uniqueness and completeness of the plan. */
    static boolean wellFormed(List<String> plan, String target, Map<String, Course> catalog, Set<String> completed) {
        if (completed.contains(target)) return plan.isEmpty();
        if (plan.isEmpty() || !plan.get(plan.size() - 1).equals(target)) return false;
        Set<String> seen = new LinkedHashSet<>();
        for (String code : plan) {
            Course course = catalog.get(code);
            if (completed.contains(code) || seen.contains(code) || course == null
                    || !satisfied(course.prerequisite(), seen, completed)) return false;
            seen.add(code);
        }
        return true;
    }

    private static boolean satisfied(Prerequisite node, Set<String> before, Set<String> completed) {
        if (node == null) return true;
        if (node instanceof Required required) return before.contains(required.code()) || completed.contains(required.code());
        if (node instanceof All all) return all.children().stream().allMatch(child -> satisfied(child, before, completed));
        return ((Any) node).children().stream().anyMatch(child -> satisfied(child, before, completed));
    }
}
