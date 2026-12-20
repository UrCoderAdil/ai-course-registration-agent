package edu.registration;

import static edu.registration.Domain.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

/** Defensive-copying and immutability audit of the data-transfer records (TelemetryRecord / EventLog equivalents). */
class ImmutabilityTest {
    @Test void studentCopiesAndFreezesItsCollections() {
        Map<String, Double> transcript = new HashMap<>(Map.of("CS501", 3.0));
        Set<String> interests = new HashSet<>(Set.of("AI"));
        Set<String> holds = new HashSet<>();
        var student = new Student("S1", "CS", "MS", "c", "A", 3.2, 6, 0, 0, transcript, interests, holds);
        transcript.put("CS999", 4.0); interests.add("X"); holds.add("FINANCE");
        assertEquals(Map.of("CS501", 3.0), student.transcript());
        assertEquals(Set.of("AI"), student.interests());
        assertTrue(student.holds().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> student.transcript().put("Y", 1.0));
        assertThrows(UnsupportedOperationException.class, () -> student.holds().add("Z"));
    }

    @Test void requestDecisionAndAuditCopyLists() {
        List<String> sections = new ArrayList<>(List.of("CS545-DEMO-A"));
        var request = new Request("DEMO", sections, false);
        sections.add("EVIL");
        assertEquals(List.of("CS545-DEMO-A"), request.offerings());
        assertThrows(UnsupportedOperationException.class, () -> request.offerings().add("x"));

        List<Issue> reasons = new ArrayList<>(List.of(Eligibility.issue(Reason.HOLD_ACTIVE)));
        var decision = new Decision("o", "c", Status.REJECTED, reasons, List.of(), List.of(), "v", "", "");
        reasons.clear();
        assertEquals(1, decision.reasons().size());
        assertThrows(UnsupportedOperationException.class, () -> decision.reasons().clear());
        assertEquals("id", decision.identified("id", "r").decisionId());
        assertEquals("", decision.decisionId(), "identified() must not mutate the original");

        Map<String, String> inputs = new HashMap<>(Map.of("k", "v"));
        var audit = new Audit("a", "p", Role.STUDENT, "S", "CHECK", "v", "APPROVED", new ArrayList<>(List.of("X")), inputs, "t", decision);
        inputs.put("late", "mutation");
        assertEquals(Map.of("k", "v"), audit.inputs());
        assertThrows(UnsupportedOperationException.class, () -> audit.reasonCodes().add("Y"));
    }

    @Test void prerequisiteTreesAreDeeplyImmutable() {
        List<Prerequisite> kids = new ArrayList<>(List.of(new Required("A", 2.0)));
        var all = new All(kids);
        kids.add(new Required("B", 2.0));
        assertEquals(1, all.children().size());
        assertThrows(UnsupportedOperationException.class, () -> all.children().add(new Required("C", 2.0)));
    }

    @Test void courseTermAndEvaluationContextCopyTheirInputs() {
        Set<String> tags = new HashSet<>(Set.of("AI"));
        var course = new Course("C", "T", "CS", "CORE", 500, 3, true, "", tags, Set.of(), false, null, Set.of(), Set.of(), false);
        tags.add("late");
        assertEquals(Set.of("AI"), course.tags());
        Map<String, Window> windows = new HashMap<>(Map.of("*", new Window("2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z")));
        var term = new Term("T", "n", "2026-01-01T00:00:00Z", "2026-01-01T00:00:00Z", windows);
        windows.clear();
        assertEquals(1, term.windows().size());
    }

    @Test void slotAndOfferingRejectInvalidValuesAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new Slot(Set.of("MON"), 600, 600));
        assertThrows(IllegalArgumentException.class, () -> new Slot(Set.of("MON"), -1, 10));
        assertThrows(IllegalArgumentException.class, () -> new Slot(Set.of("MON"), 0, 1441));
        assertThrows(IllegalArgumentException.class,
            () -> new Offering("o", "c", "t", "A", "i", "ACTIVE", true, new Slot(Set.of("MON"), 1, 2), 1, 2));
    }

    @Test void ruleSetAstIsImmutable() {
        var set = new RuleEngine().parse(Seed.defaultRules(), "v");
        assertThrows(UnsupportedOperationException.class, () -> set.rules().remove(0));
    }
}
