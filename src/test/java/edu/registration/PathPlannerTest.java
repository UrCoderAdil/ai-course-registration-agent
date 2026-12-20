package edu.registration;

import static edu.registration.Domain.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * Black-box tests for {@link PathPlanner#plan}, derived from the specification (equivalence partitions and
 * boundary values) before the algorithm was written.
 *
 * <p>Input partitions: target completed / no prerequisite / chain / AND / OR (cheaper vs. tie) / diamond
 * (shared prerequisite) / cycle / unknown course / partially completed prerequisites.
 * Boundary values: empty catalog, depth 1, depth 200 (stack safety), zero-length plan.
 */
class PathPlannerTest {
    private static Course course(String code, Prerequisite prerequisite) {
        return new Course(code, code, "CS", "CORE", 500, 3, true, "", Set.of(), Set.of("MS"), false,
            prerequisite, Set.of(), Set.of(), false);
    }
    private static Required req(String code) { return new Required(code, 2.0); }
    private static Map<String, Course> catalog(Course... courses) {
        Map<String, Course> map = new HashMap<>();
        for (Course item : courses) map.put(item.code(), item);
        return map;
    }

    @Test void completedTargetNeedsNothing() {
        assertEquals(List.of(), PathPlanner.plan("A", catalog(course("A", null)), Set.of("A")));
    }

    @Test void courseWithoutPrerequisiteIsItsOwnPlan() {
        assertEquals(List.of("A"), PathPlanner.plan("A", catalog(course("A", null)), Set.of()));
    }

    @Test void chainIsOrderedPrerequisitesFirst() {
        var cat = catalog(course("A", null), course("B", req("A")), course("C", req("B")));
        assertEquals(List.of("A", "B", "C"), PathPlanner.plan("C", cat, Set.of()));
        assertEquals(List.of("B", "C"), PathPlanner.plan("C", cat, Set.of("A")));
        assertEquals(List.of("C"), PathPlanner.plan("C", cat, Set.of("A", "B")));
    }

    @Test void andNeedsEveryBranchAndSharedPrerequisiteIsListedOnce() {
        var cat = catalog(course("A", null), course("B", req("A")), course("C", req("A")),
            course("D", new All(List.of(req("B"), req("C")))));
        List<String> plan = PathPlanner.plan("D", cat, Set.of());
        assertEquals(List.of("A", "B", "C", "D"), plan);
        assertTrue(PathPlanner.wellFormed(plan, "D", cat, Set.of()));
    }

    @Test void orChoosesTheCheapestBranch() {
        var cat = catalog(course("A", null), course("B", req("A")), course("X", null),
            course("T", new Any(List.of(req("B"), req("X")))));
        assertEquals(List.of("X", "T"), PathPlanner.plan("T", cat, Set.of()));
        assertEquals(List.of("T"), PathPlanner.plan("T", cat, Set.of("B")));
    }

    @Test void orTieIsBrokenDeterministically() {
        var cat = catalog(course("M", null), course("N", null), course("T", new Any(List.of(req("N"), req("M")))));
        assertEquals(List.of("M", "T"), PathPlanner.plan("T", cat, Set.of()));
    }

    @Test void cyclicRouteIsRejectedButAcyclicAlternativeIsUsed() {
        var pure = catalog(course("A", req("B")), course("B", req("A")));
        assertThrows(PathPlanner.NoPathException.class, () -> PathPlanner.plan("A", pure, Set.of()));
        var withEscape = catalog(course("A", new Any(List.of(req("B"), req("E")))), course("B", req("A")), course("E", null));
        assertEquals(List.of("E", "A"), PathPlanner.plan("A", withEscape, Set.of()));
    }

    @Test void selfPrerequisiteIsACycle() {
        assertThrows(PathPlanner.NoPathException.class, () -> PathPlanner.plan("A", catalog(course("A", req("A"))), Set.of()));
    }

    @Test void unknownCourseAndEmptyCatalogFail() {
        assertThrows(PathPlanner.NoPathException.class, () -> PathPlanner.plan("Z", Map.of(), Set.of()));
        var cat = catalog(course("A", req("MISSING")));
        assertThrows(PathPlanner.NoPathException.class, () -> PathPlanner.plan("A", cat, Set.of()));
    }

    @Test void nullArgumentsAreRejected() {
        assertThrows(NullPointerException.class, () -> PathPlanner.plan(null, Map.of(), Set.of()));
    }

    @Test void deepChainTerminatesWithinTheCatalogBound() {
        Map<String, Course> cat = new HashMap<>();
        for (int i = 0; i < 200; i++) cat.put("C" + i, course("C" + i, i == 0 ? null : req("C" + (i - 1))));
        List<String> plan = PathPlanner.plan("C199", cat, Set.of());
        assertEquals(200, plan.size());
        assertEquals("C0", plan.get(0));
    }

    @Test void resultIsImmutableAndInputsAreNotModified() {
        var cat = catalog(course("A", null), course("B", req("A")));
        Set<String> done = new HashSet<>(Set.of("Q"));
        List<String> plan = PathPlanner.plan("B", cat, done);
        assertThrows(UnsupportedOperationException.class, () -> plan.add("X"));
        assertEquals(Set.of("Q"), done);
        assertEquals(2, cat.size());
    }

    @Test void randomAcyclicCatalogsAlwaysProduceWellFormedPlans() {
        Random random = new Random(7);
        for (int round = 0; round < 300; round++) {
            Map<String, Course> cat = new HashMap<>();
            int size = 2 + random.nextInt(14);
            for (int i = 0; i < size; i++) {
                Prerequisite pre = null;
                if (i > 0) {
                    List<Prerequisite> kids = new ArrayList<>();
                    for (int k = 0; k < 1 + random.nextInt(3); k++) kids.add(req("C" + random.nextInt(i)));
                    pre = random.nextBoolean() ? new All(kids) : new Any(kids);
                }
                cat.put("C" + i, course("C" + i, pre));
            }
            Set<String> done = new HashSet<>();
            for (int i = 0; i < size; i++) if (random.nextInt(4) == 0) done.add("C" + i);
            String target = "C" + (size - 1);
            List<String> plan = PathPlanner.plan(target, cat, done);
            assertTrue(PathPlanner.wellFormed(plan, target, cat, done), plan + " in round " + round);
        }
    }
}
