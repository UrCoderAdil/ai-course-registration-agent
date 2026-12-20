package edu.registration;

import static edu.registration.Domain.*;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Regression tests for the bugs reproduced, localized and fixed in the Bug Fix Sprint (docs/bug-fix-log.md).
 * Each test was written first and failed on the baseline code (BUG-1, BUG-2) before the fix.
 */
class BugRegressionTest {
    private final RuleEngine engine = new RuleEngine();

    // ---- BUG-1: PRIORITY diagnostics leaked a Java NumberFormatException at the wrong location ----

    @Test void bug1_fractionalPriorityIsReportedAtTheNumberWithAnActionableMessage() {
        var error = assertThrows(RuleEngine.InvalidPolicy.class,
            () -> engine.parse("R1 PRIORITY 1.5: WHEN IN_WINDOW() THEN APPROVE;", "v"));
        var diagnostic = error.diagnostics.get(0);
        assertTrue(diagnostic.message().contains("PRIORITY"), diagnostic.message());
        assertFalse(diagnostic.message().contains("For input string"), "internal exception text must not leak");
        assertEquals(1, diagnostic.line());
        assertEquals(13, diagnostic.column(), "must point at the offending number, not the rule start");
    }

    @Test void bug1_outOfRangePriorityIsRejectedCleanly() {
        for (String number : new String[] {"99999999999", "1001", "-1001"}) {
            var error = assertThrows(RuleEngine.InvalidPolicy.class,
                () -> engine.parse("R1 PRIORITY " + number + ": WHEN IN_WINDOW() THEN APPROVE;", "v"), number);
            assertTrue(error.diagnostics.get(0).message().contains("PRIORITY"), number);
        }
    }

    @Test void bug1_boundaryPrioritiesAreAccepted() {
        for (String number : new String[] {"-1000", "0", "1000"}) {
            assertEquals(1, engine.parse("R1 PRIORITY " + number + ": WHEN IN_WINDOW() THEN APPROVE;", "v").rules().size());
        }
    }

    // ---- BUG-2: Window accepted malformed or inverted dates and failed later, during evaluation ----

    @Test void bug2_malformedWindowIsRejectedWhenConstructedNotWhenUsed() {
        assertThrows(IllegalArgumentException.class, () -> new Window("not-a-date", "2026-12-02T00:00:00Z"));
        assertThrows(IllegalArgumentException.class, () -> new Window("2026-12-01T00:00:00Z", ""));
        assertThrows(IllegalArgumentException.class, () -> new Window(null, "2026-12-02T00:00:00Z"));
    }

    @Test void bug2_invertedWindowIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Window("2026-12-02T00:00:00Z", "2026-12-01T00:00:00Z"));
    }

    @Test void bug2_validWindowsStillWorkIncludingAZeroLengthOne() {
        var instant = "2026-12-01T00:00:00Z";
        var zero = new Window(instant, instant);
        assertTrue(zero.contains(Instant.parse(instant)));
        assertFalse(zero.contains(Instant.parse(instant).plusSeconds(1)));
    }
}
