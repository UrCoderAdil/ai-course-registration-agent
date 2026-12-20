# Peer code review log

Complete one block per merged pull request. The reviewer must be a different team member from the author.
Author self-checks below are filled in from the work done; the reviewer columns are for the teammate.

| PR / branch | Author self-check (done) | Reviewer | Date | Verdict | Findings and how they were resolved |
| --- | --- | --- | --- | --- | --- |
| `feature/path-planner` | Javadoc with requires/ensures; termination proof in class comment; 13 tests incl. cycle and 300 random catalogs | ________ | ______ | ______ | |
| `feature/seat-grid-adt` | AF, RI, `checkRep()` at start and end of each public method; rep-exposure tests; 2 stress tests | ________ | ______ | ______ | |
| `feature/agent-runtime` | Thread-safety argument in `concurrency-proof.md`; 20 000-event stress test; determinism test | ________ | ______ | ______ | |
| `bugfix/priority-and-window` | Failing tests committed first (`evidence/bug-baseline-failures.txt`), then the fix | ________ | ______ | ______ | |
| `docs/javadoc-contracts` | Contracts checked against method bodies (see commit message) | ________ | ______ | ______ | |

## Review checklist used

1. Does every public method state requires and ensures, and does the code honour them?
2. Is any mutable field returned or stored from a parameter without a copy?
3. For shared state: which lock or confinement rule protects each field? Is there any check-then-act sequence?
4. Do the tests include boundary values and at least one failure case per exception in the contract?
5. Are commits atomic, and is the message explaining why?
