# Test plan: equivalence partitioning, boundary values, test-first

Run everything with `mvn clean verify` (assertions are enabled for tests; JaCoCo report in `target/site/jacoco/`).
Latest result: **91 tests, 0 failures**; instruction coverage 82.6 %, branch coverage 64.7 % (JaCoCo, whole project including the
browser portal and database adapter). `PostgresIntegrationTest` repeats the 12 registration tests on a real PostgreSQL server that the
build starts by itself, and adds 4 tests of its own.

## Test-first protocol

1. Read the specification (Javadoc requires/ensures) of the unit.
2. Derive partitions and boundaries and write the black-box tests. For `PathPlanner` and `SeatGrid` the tests listed below were
   derived from the written contracts first; the BUG-1 and BUG-2 tests were run against the unfixed code and **failed** before the
   fix was written ([evidence](evidence/bug-baseline-failures.txt)).
3. Implement until green, then add whitebox tests for the representation (checkRep, rep exposure) and the concurrency stress tests.

## Partitions and boundaries

| Unit | Input partition | Boundary / representative values | Test |
| --- | --- | --- | --- |
| `PathPlanner.plan` | target already completed | empty plan | `completedTargetNeedsNothing` |
| | no prerequisite | plan size 1 | `courseWithoutPrerequisiteIsItsOwnPlan` |
| | chain, partly completed | none / one / all prerequisites done | `chainIsOrderedPrerequisitesFirst` |
| | AND with shared prerequisite (diamond) | listed once | `andNeedsEveryBranchAndSharedPrerequisiteIsListedOnce` |
| | OR: cheaper branch / equal cost | deterministic tie-break | `orChoosesTheCheapestBranch`, `orTieIsBrokenDeterministically` |
| | cycle / self prerequisite / acyclic escape | termination | `cyclicRouteIsRejectedButAcyclicAlternativeIsUsed`, `selfPrerequisiteIsACycle` |
| | unknown course, empty catalog, null | exceptions | `unknownCourseAndEmptyCatalogFail`, `nullArgumentsAreRejected` |
| | depth | 200 levels | `deepChainTerminatesWithinTheCatalogBound` |
| | random acyclic catalogs | 300 generated catalogs, postcondition `wellFormed` | `randomAcyclicCatalogsAlwaysProduceWellFormedPlans` |
| `SeatGrid` | capacity 0 / 1 / many | full, empty, last seat | `reserveFillsToCapacityThenRefuses`, `zeroCapacityNeverReserves` |
| | unknown section | refused, not created | `unknownSectionIsRefusedNotCreated` |
| | release on occupied / empty / unknown | underflow detected | `releaseRestoresSeatAndUnderflowIsDetected` |
| `Window` | valid / malformed / inverted / zero length | `opens == closes` | `BugRegressionTest.bug2_*`, `RulesAndScoringTest.windowsAndSlotBoundaries` |
| `Slot` | overlap / touching / other day | `end == start` of the next slot | `windowsAndSlotBoundaries`, `slotAndOfferingRejectInvalidValuesAtConstruction` |
| DSL `PRIORITY` | whole / fractional / huge / negative | -1000, 0, 1000, 1001, -1001 | `BugRegressionTest.bug1_*` |
| DSL parser | valid sample covering every kind, action and operator | all 6 comparison operators, 3 rule kinds | `everyRuleKindActionAndOperatorHasAnAstNode` |
| | many syntax errors | position and message for each | `parserCollectsSeveralSyntaxErrorsWithPositionsInsteadOfCrashing`, `ruleSyntaxAndSemanticFailuresIdentifyTheLocation` |
| | random token soup | 4 000 mutated policies, never an unchecked crash | `mutatedPoliciesNeverEscapeAsUncheckedCrashes` |
| | deep nesting | 300 parentheses | `deeplyNestedExpressionIsHandled` |
| Prerequisite evaluation | met / unmet, AND / OR, grade boundary | 2.69 vs 2.7 | `prerequisitePartitionsAndGradeBoundary` |
| Stream rules | approve / waitlist / hold / credit limit / low-CGPA review / unknown section / duplicate | credits 11 + 3 > 12 | `streamPolicyParsesAndEachRuleOutcomeIsExecuted` |
| `SupervisorMatcher` | complete / incomplete / inconsistent model answers | score -1 and 101, tie, unknown, duplicate and full supervisors | `rejectsIncompleteOrInconsistentComparisons`, `retriesAnUnusableAnswerOnceThenFails` |
| | input length, role, missing key | title 201, description 39 and 4001 | `validatesInputRoleAndConfigurationBeforeCallingTheModel` |
| `OpenRouterAdvisor` | request content, HTTP errors, errors inside a 200 reply | 401, 402, 403, 404, 429, 500 | `sendsOnlyTheThesisAndAvailableProfiles`, `reportsServiceFailuresWithoutRetryingOrLeakingDetails` |
| Shared database | two servers, one database | same session and data on both, one winner for the last seat | `twoServersShareSessionsDataAndTheLastSeat` |
| | restart before / at the reset age | 23 h keeps data, 24 h seeds again | `dataSurvivesARestartUntilTheResetAge` |
| | request role attempts to change the audit log or grades | permission denied | `requestRoleCannotRewriteTheAuditLogOrGrades` |
| Account tokens | with / without a secret | stable / random | `accountTokensAreStableOnlyWithASecret` |
| Event validation | empty id, negative credits, NaN and > 4 CGPA | 4.5 and NaN rejected | `invalidEventsAndConfigurationAreRejected` |
| Immutability | each DTO copies and freezes collections | mutate-after-construct | `ImmutabilityTest` (6 tests) |

## Black-box vs white-box

* **Black-box** (from the specification only): all `PathPlannerTest` cases, the REST integration scenarios in
  `RegistrationIntegrationTest` (approval, rejection with several reasons, waitlist promotion, overrides, scoping), the DSL parser tests.
* **White-box** (use knowledge of the representation): `checkRepDetectsAnInvariantViolation` (reflection corrupts `totalEnrolled`),
  `allFieldsArePrivateAndNoMethodReturnsARawCollection`, the immutability audit, the stress tests that target the lock.

## Runtime assertions

`assert checkRep()` in `SeatGrid`, `CreditLoad`, `SeatLedger`; `assert` postconditions in `PathPlanner.plan`, `RuleSet`, and the
priority parser. They run in every test because Surefire is configured with `enableAssertions=true`.
