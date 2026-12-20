# Bug Fix Sprint log

Method for every bug: **reproduce** with a failing test written first, **localize** with a probe, stack trace or runtime
assertion, **fix** the root cause, then **verify** that the new test and the full suite pass (`mvn clean verify`, 64 tests).
The failing baseline output is kept in [`evidence/bug-baseline-failures.txt`](evidence/bug-baseline-failures.txt).
Regression tests: [`BugRegressionTest.java`](../src/test/java/edu/registration/BugRegressionTest.java).

How the bugs were found: after the Phase A baseline passed its 18 tests, a 22-case probe of the DSL parser and the term
model (malformed priorities, escapes, mismatched actions, malformed dates and so on) was run, plus a 4 000-case grammar
fuzz test. The fuzz run found no crash. The probe found the two defects below.

---

## BUG-1. Rule `PRIORITY` diagnostics leak a Java exception at the wrong location

| Item | Detail |
| --- | --- |
| Severity | Medium. A policy author who mistypes a priority gets a message they cannot act on, and the editor marks the wrong place. Wrong values such as 1001 or a huge number are not bounded at all. |
| Reproduce | `engine.parse("R1 PRIORITY 1.5: WHEN IN_WINDOW() THEN APPROVE;", "v")`. The grammar accepts `NUMBER` (which allows decimals), the visitor then calls `Integer.parseInt`. |
| Observed (baseline) | `Diagnostic[line=1, column=1, message=For input string: "1.5"]`. The same happened for `99999999999`. `PRIORITY 5000` was accepted silently. |
| Expected | A message naming `PRIORITY`, a position that points at the number (column 13 in the example above), and a documented range of -1000 to 1000. |
| Localize | The probe showed the message text of `NumberFormatException`, which exists only in `Integer.parseInt`. Searching for the call found `RuleEngine.AstBuilder.visitRuleDecl`. The error handler in `parse` always used `item.getStart()` (the start of the rule), which explains column 1. |
| Root cause | (1) The visitor trusts the lexer's `NUMBER` token to be a bounded integer. (2) The catch block in `parse` has only one location source, the rule start. |
| Fix | New `AstBuilder.priority(Token)`: parses the integer, checks the range, and throws `AtToken` (a validation exception that carries the offending token). `parse` now blames `AtToken.token` when present. A runtime assertion `assert value >= MIN_PRIORITY && value <= MAX_PRIORITY` documents the postcondition. |
| Tests | `bug1_fractionalPriorityIsReportedAtTheNumberWithAnActionableMessage`, `bug1_outOfRangePriorityIsRejectedCleanly`, `bug1_boundaryPrioritiesAreAccepted` (-1000, 0, 1000). |
| Result | Baseline: 2 of 3 BUG-1 tests fail (fractional and out-of-range); the boundary test passes on both versions, which proves the fix did not shrink the valid range. After fix: all 3 pass. |

## BUG-2. `Window` accepts malformed or inverted dates and fails later during evaluation

| Item | Detail |
| --- | --- |
| Severity | High for availability. Term windows come from stored term data. A single bad date makes every eligibility evaluation for that cohort throw from inside the rule interpreter (`IN_WINDOW()`), not at load time. An inverted window (`opens` after `closes`) silently closes registration for everyone. |
| Reproduce | `new Window("x", "y").contains(Instant.now())` throws `DateTimeParseException`. `new Window("2026-12-02T00:00:00Z", "2026-12-01T00:00:00Z")` is accepted and `contains` is always `false`. |
| Observed (baseline) | The constructor returns normally; the exception appears only when `contains` is called, deep inside `RuleEngine.Interpreter.test`. |
| Expected | A record that represents an impossible window must not exist: construction fails fast with `IllegalArgumentException`. |
| Localize | The stack trace of the probe ended in `Window.contains -> Instant.parse`. Asking "when should this value have been rejected?" points to the record's constructor: its representation invariant (two ISO instants, `opens <= closes`) was never enforced. |
| Root cause | `Window` was a plain record without a compact constructor, so its representation invariant existed only in people's heads. |
| Fix | Compact constructor parses both strings, rejects null or malformed input, and rejects `opens > closes`. A zero-length window remains valid (inclusive boundaries are tested). Javadoc states the invariant. |
| Tests | `bug2_malformedWindowIsRejectedWhenConstructedNotWhenUsed`, `bug2_invertedWindowIsRejected`, `bug2_validWindowsStillWorkIncludingAZeroLengthOne`. |
| Result | Baseline: the first two fail ("Expected IllegalArgumentException ... but nothing was thrown"). After fix: pass, and the 12 integration tests that use real windows still pass. |

---

## Pre-sprint regressions (from the team's own notes)

`docs/architecture.md` records two earlier fixes: batch co-requisites and cyclic catalog references. Their regression tests
(`RegistrationIntegrationTest`, `RulesAndScoringTest`) are in the suite. The failing-before evidence for those two was
not preserved, so they are listed here but not counted toward the two sprint bugs above.

## Defects caught while building the new components (before they reached a test run)

| ID | Where | Defect | How it was caught |
| --- | --- | --- | --- |
| H-1 | `PathPlanner.wellFormed` | The postcondition added a course to the "seen" set before checking its prerequisites, so a course that required itself would have passed the check. | Code review of the postcondition against its own specification. Fixed by checking first, then adding. A cycle test (`selfPrerequisiteIsACycle`) pins the behaviour. |
| H-2 | `AgentRuntimeTest` | The test expected a held student to get only `HOLD_ACTIVE`; the engine correctly reported every applicable reason (`HOLD_ACTIVE` and `SEATS_FULL`). | The first run failed. The test was wrong, not the engine: the specification says all rules are evaluated. The assertion was relaxed to "contains". |

## Runtime assertions used for localization

`SeatGrid` calls `assert checkRep()` at the start and end of every public method. `SeatGridTest.checkRepDetectsAnInvariantViolation`
corrupts the cached total through reflection and shows that the next call fails with `AssertionError` instead of returning wrong
data. Surefire runs with `-ea` (see `pom.xml`).
