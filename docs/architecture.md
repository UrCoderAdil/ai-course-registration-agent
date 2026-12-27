# Phase A architecture and CEP mapping

## Browser workspace

The Java server serves Meridian's HTML, CSS, scripts, fonts, and artwork from the same origin as the REST API. Browsers hold the active bearer token in per-tab session storage. The browser also keeps a per-account, per-student, per-term course plan in session storage. The server still checks the principal and issues a single-use confirmation token for enrollment and withdrawal. Token-only sign-in is available by default. The opt-in `--demo` mode adds same-origin, loopback sign-in for selected synthetic profiles.

The browser loads paginated catalog results and requests specific sections when it needs registration labels or meeting times. It renders server-supplied course details, eligibility reasons, compatibility scores, and audit records. The dashboard's registration window follows the student's cohort.

The campus banner is [campus.webp](../src/main/resources/web/campus.webp), generated with the built-in ImageGen tool. The prompt was:

> Use case: product-mockup. Create a single wide landscape decorative dashboard cover photograph for Meridian, a premium graduate course planning application. Moody architectural editorial shot of a bold contemporary university library built from overlapping monolithic concrete and glass forms, bold rectilinear modernist silhouette, viewed from below, dark evergreen forest-green and deep charcoal monochrome, daylight gently breaking through fog behind the tallest buildings, glass surfaces holding subtle pale green highlights, fine film grain and richly tactile shadows. Arrange all recognizable architecture from center-right to far right, compact asymmetrical framing with a diagonal silhouette; make the leftmost 40 percent near-black forest green and featureless so white interface text can overlay it. Cinematic atmospheric high-end editorial photography, confident and quiet, straight architectural lines, camera 26 mm, expertly graded, no people, no typography, no text, no logos, no overlays, no graphics, no borders. Wide landscape 3:2 crop safe, main building vertically centered.

## Structure (C-01)

```mermaid
classDiagram
    Portal --> AgentController
    Portal --> RegistrationService
    AgentController --> RegistrationService
    Portal --> SupervisorMatcher
    SupervisorMatcher --> RegistrationService
    SupervisorMatcher --> Advisor
    OpenRouterAdvisor ..|> Advisor
    RegistrationService --> Repository
    H2Repository ..|> Repository
    H2Repository --> SeatLedger
    H2Repository --> PostgresPool
    RegistrationService --> Eligibility
    Eligibility --> RuleEngine
    Eligibility --> Prerequisites
    RegistrationService --> StudentCourseScorer
    StudentCourseScorer ..|> CompatibilityScorer
    RuleEngine --> RuleSet
    RuleSet *-- Rule
    Rule --> Expression
    Expression <|.. Compare
    Expression <|.. Call
    Expression <|.. Binary
    Course --> Prerequisite
    Prerequisite <|.. All
    Prerequisite <|.. Any
    Prerequisite <|.. Required
    Offering --> Course : code
    Registration --> Offering : section ID
    Registration --> Student : student ID
```

```mermaid
sequenceDiagram
    actor Student
    participant Portal
    participant Service as RegistrationService
    participant DB as Scoped H2 repository
    participant DSL as ANTLR rule engine
    Student->>Portal: Preview selected sections
    Portal->>DB: Resolve bearer and check permissions
    Portal->>Service: Evaluate and create bound token
    Service->>DSL: Evaluate all rules
    Service-->>Student: Decision summary and token
    Student->>Portal: Explicit confirmation
    Portal->>Service: Confirm
    Service->>DB: Lock transaction and consume token
    Service->>DSL: Recheck against fresh scoped snapshot
    Service->>DB: Reserve conditionally, write status and audit
    DB-->>Service: Commit
    Service-->>Student: Decisions and optional alternatives
```

## Contracts, ADTs and representation (C-02, C-03, C-06, C-07)

| Abstraction | Representation and invariant | Contract |
| --- | --- | --- |
| Seat ledger | Section represents capacity and current occupancy. H2 checks `0 <= enrolled <= capacity`. The ledger asserts the invariant before and after mutations. | Reserve increments occupancy exactly once if there is room. Release decrements an occupied seat once. Both run inside the registration transaction. |
| Transcript snapshot | Immutable course-to-grade-points map copied when Student is constructed. Seeded entries use the 4.0 scale. | Fetch requires a scoped relationship to the student. The Snapshot exposes immutable collections. |
| Prerequisite expression | Immutable AND/OR/course nodes. Course leaves identify a required code and minimum points. | Evaluate produces unmet nodes with nested paths and any future term from the catalog. OR passes if any branch passes. |
| Credit load | Nonnegative whole-number total. The value represents approved credits in the term plus selected planned approvals so far. | Adding a course creates a checked value and does not mutate earlier snapshots. |
| Rule set | Immutable priority-ordered rules, unique IDs, validated operand types and compatible actions. | A syntax or semantic error prevents activation. Evaluation collects outcomes from all applicable rules. |
| Confirmation | Random opaque token digest bound to principal, subject, action, phase and section selection or registration. | Must be explicitly acknowledged and still unexpired; consume it once, in the same transaction as the write. |
| Audit | Independent append-only insert, with principal, scope subject, action, policy version, reason codes and time. | The runtime account can read and insert entries. It has no UPDATE or DELETE grant on the audit table. |

Decision, score, policy and audit records are snapshots. Collection-valued fields are copied. The repository owns SQL and schema mappings. It refreshes the role and role permissions on each request and enforces ownership, advisee and departmental scopes before exposing records. Instructors can see specifically assigned consent evidence. Capacity changes and promotions identify affected students only inside the store and audit. The remaining placeholder Phase B tables are unused.

## Supervisor matching

`SupervisorMatcher` reads the available supervisors in one short transaction, calls the `Advisor` with no transaction open, and stores the verified result and its audit entry in a second transaction. `OpenRouterAdvisor` is the only class that knows the OpenRouter API. It sends a list of models for OpenRouter to try in order and asks for a JSON schema. Free models often ignore the schema, so `SupervisorMatcher.verified` checks every answer. Its postcondition is that the ranking covers the available supervisors exactly once and starts with the selected, top-scoring supervisor.

The `professors` table mirrors `supervisors.json` and reloads on each start. `supervision_matches` keeps a snapshot of the selected supervisor, so later directory edits do not change past results. A student can run one match at a time, and at most eight run at once to keep REST workers free.

## Traversal and policy (C-05, C-08, C-09)

The grammar resides in `src/main/antlr4/edu/registration/dsl/RegistrationRules.g4`. A custom ANTLR visitor translates the parse tree into typed records. The interpreter pattern-matches the immutable nodes and reads a frozen evaluation context. Priorities affect evaluation ordering; the final status uses rejection, escalation, waitlist and approval in descending precedence. A full section with waitlisting disabled becomes a rejection. Warnings are separate from the status. A score boost affects only eligible candidates.

An AND/OR traversal descends a finite tree. Expanding a required course's prerequisite path adds that course to the current branch's visited set. A repeated course ends expansion for that branch. Equivalent search uses a second visited set per lookup. Every edge explored either visits a new finite catalog node or returns immediately, so cycles terminate. Only actual transcript grades (including accepted equivalents) count as completion.

## Threads and transactions (C-10, C-11)

A bounded blocking queue feeds 24 REST workers. A short database transaction acquires a single coordinator row before reading the current registration snapshot. This deliberately serializes the seeded prototype's store operations so requests touching multiple sections, reviews and waitlist promotion use one lock order. There are no nested locks or network calls while the transaction is open. The last-seat guarantee also lives in the conditional UPDATE and occupancy constraint. The state and audit writes share the commit. Optional recommendation generation runs afterward and returns an unavailable message if it fails. The notification insert uses a savepoint so a failed insert can roll back independently of the enrollment.

When `DATABASE_URL` is set, `H2Repository.openShared` stores the same tables in PostgreSQL through `PostgresPool`. The coordinator row then orders transactions from every running server, so the last-seat guarantee holds across copies. Each request transaction switches to a role that can only add audit entries. An advisory lock lets one starting server create and seed the tables while the others wait.

FIFO waitlist order uses the request insertion sequence, with eligibility checked again before promotion. A withdrawn and later waitlisted registration receives a new queue position. The production adapter can partition transaction locks after defining a consistent student/section lock order.

## Verification and Git (C-04, C-12, C-13)

Run `mvn clean verify`. The test plan covers valid and invalid DSL files, decision precedence, holds, prerequisites and cyclic equivalents, credit limits, schedule and date boundaries, approval retries, confirmation scope, atomic bundles, promotion, department scoping, reviewer consent, and score bounds. The concurrency suite starts 100 request threads simultaneously against one free seat and against ten free seats. JaCoCo reports coverage under `target/site/jacoco/`.

### Regression fixes

- **Batch co-requisites.** The first planning pass can see both requested courses even when one independently fails its seat or eligibility checks. The planner contracts the set of viable co-requisites and evaluates again before reserving. The batch regression exercises a co-requisite pair with one full section and checks that a dependent section cannot be enrolled alone.
- **Cyclic catalog references.** The synthetic catalog includes mutually dependent prerequisite courses and a cycle in equivalence relationships. Regression coverage verifies that the visited sets bound traversal and that accepted equivalent grades still satisfy requirements. The ledger's runtime assertions and database constraint cover capacity invariants.

Commits reference SRS requirement groups. A single implementer can exercise the GitHub PR flow. Independent peer review requires a second repository collaborator.
