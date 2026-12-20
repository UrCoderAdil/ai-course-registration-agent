package edu.registration;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

/** Grammar, AST and error-recovery tests: the parser may reject input but must never crash the application. */
class GrammarRobustnessTest {
    private final RuleEngine engine = new RuleEngine();

    @Test void everyRuleKindActionAndOperatorHasAnAstNode() {
        String source = """
            R1 HARD PRIORITY 5: WHEN student.cgpa >= 3.0 AND NOT HAS_HOLD() THEN APPROVE OTHERWISE REJECT HOLD_ACTIVE;
            R2 SOFT: WHEN student.credits_this_term + course.credits < policy.minCredits OR (CLASHES() AND NOT IN_WINDOW()) THEN WARN BELOW_MIN_CREDITS;
            R3 RANK: WHEN student.remaining_electives > 0 THEN BOOST 0.1;
            R4: WHEN offering.enrolled == offering.capacity THEN WAITLIST SEATS_FULL;
            R5: WHEN COMPLETED(course.code MIN_GRADE B-) THEN ESCALATE INSTRUCTOR_CONSENT "Needs consent";
            """;
        var set = engine.parse(source, "ast");
        assertEquals(5, set.rules().size());
        assertEquals("R1", set.rules().get(0).id(), "highest priority is evaluated first");
        assertInstanceOf(RuleEngine.Binary.class, set.rules().get(0).expression());
        assertNotNull(set.rules().get(0).otherwise());
    }

    @Test void parserCollectsSeveralSyntaxErrorsWithPositionsInsteadOfCrashing() {
        String source = "R1 WHEN THEN APPROVE;\nR2 WHEN IN_WINDOW() THEN ;\n@@@ garbage\nR3 WHEN IN_WINDOW() THEN APPROVE;";
        var error = assertThrows(RuleEngine.InvalidPolicy.class, () -> engine.parse(source, "v"));
        assertTrue(error.diagnostics.size() >= 2, "multiple diagnostics expected: " + error.diagnostics);
        assertTrue(error.diagnostics.stream().anyMatch(d -> d.line() == 1));
        assertTrue(error.diagnostics.stream().anyMatch(d -> d.line() >= 2));
    }

    @Test void applicationKeepsWorkingAfterAnInvalidPolicy() {
        assertThrows(RuleEngine.InvalidPolicy.class, () -> engine.parse("R1 WHEN ??? THEN APPROVE;", "bad"));
        assertEquals(17, engine.parse(Seed.defaultRules(), "good").rules().size());
    }

    @Test void mutatedPoliciesNeverEscapeAsUncheckedCrashes() {
        List<String> fragments = List.of("R", "R1", "R99999999999999999999", "HARD", "SOFT", "RANK", "PRIORITY", "PRIORITY -3", "PRIORITY 1.5",
            ":", "WHEN", "THEN", "OTHERWISE", ";", "AND", "OR", "NOT", "(", ")", "student.cgpa", "course.credits", "policy.maxCredits",
            "1", "-1", "1e999", "99999999999999999999999999", "\"s\"", "\"unterminated", "APPROVE", "REJECT HOLD_ACTIVE", "WAITLIST SEATS_FULL",
            "BOOST 5", "BOOST -1", "WARN BELOW_MIN_CREDITS", "HAS_HOLD()", "IN_WINDOW(", "COMPLETED(course.code MIN_GRADE A)", "<", ">=", "==",
            "+", "#c\n", "\n", " ", "\u0000", "\u00e9", "student.dept == \"CS\"", "course.type != 3");
        Random random = new Random(2026);
        int rejected = 0;
        for (int i = 0; i < 4_000; i++) {
            StringBuilder source = new StringBuilder();
            int length = 1 + random.nextInt(24);
            for (int k = 0; k < length; k++) source.append(fragments.get(random.nextInt(fragments.size()))).append(' ');
            try {
                engine.parse(source.toString(), "fuzz");
            } catch (RuleEngine.InvalidPolicy expected) {
                assertFalse(expected.diagnostics.isEmpty());
                rejected++;
            } catch (Throwable crash) {
                fail("Uncaught " + crash + " for source: " + source, crash);
            }
        }
        assertTrue(rejected > 3_000);
    }

    @Test void deeplyNestedExpressionIsHandled() {
        String nested = "(".repeat(300) + "IN_WINDOW()" + ")".repeat(300);
        try {
            engine.parse("R1 WHEN " + nested + " THEN APPROVE;", "deep");
        } catch (RuleEngine.InvalidPolicy accepted) {
            // a clean diagnostic is acceptable; a StackOverflowError is not
        }
    }
}
