# Team Git flow and peer review

## Branching

| Branch | Purpose | Merge rule |
| --- | --- | --- |
| `main` | always green (`mvn clean verify`) | only by merged pull request with a review |
| `feature/<topic>` | one new capability | rebase on `main`, open a PR, merge with `--no-ff` so the PR stays visible in history |
| `bugfix/<id>-<topic>` | one defect; first commit is the failing regression test | same |
| `docs/<topic>` | documentation only | same |

## Commit rules

* Atomic: one logical change per commit, the build is green after each commit that changes code.
* Subject in the imperative, at most 72 characters, with a requirement tag when one exists, e.g. `Add recursive PathPlanner (C-05)`.
* Body answers *why*; test-first for bug fixes: commit 1 = failing test and evidence, commit 2 = fix.

## Pull request process

1. Author opens a PR from the branch using `.github/pull_request_template.md`.
2. A **different** team member reviews using the checklist in the template (contracts, rep exposure, thread safety,
   tests, commit hygiene) and records the verdict in the PR.
3. The author answers each comment with a commit or a written reason; the reviewer approves.
4. Merge with `--no-ff`; delete the branch.

## History of this repository

The full history, including the branches and merge commits created during the final hardening sprint, is exported in
[`evidence/git-history.txt`](evidence/git-history.txt) (`git log --graph --date=short`).

Merged branches:

| Branch | Content | Related requirement |
| --- | --- | --- |
| `feature/phase-a-registration` | registration service, rule engine, seat ledger | FR-AUTH, FR-DSL, FR-SEAT |
| `feature/meridian-workspace` | browser workspace | UI |
| `docs/javadoc-contracts` | Javadoc contracts on the service API | C-02 |
| `feature/path-planner` | recursive pathway planner with termination proof | C-05 |
| `feature/seat-grid-adt` | thread-safe ADT with AF, RI, checkRep | C-06, C-07, C-10 |
| `feature/agent-runtime` | concurrent DSL-driven agent workers | C-10, C-11 |
| `bugfix/priority-and-window` | BUG-1, BUG-2 with failing tests first | C-04 |
| `docs/deliverables` | report, diagrams, test plan, logs | documentation |

## Honest note on peer review

The repository so far has a single author. The process above and the PR template are ready for a second team member. The
"Reviewer" fields of the sprint PRs in [`peer-review-log.md`](peer-review-log.md) must be completed by a real teammate; they
are intentionally left open rather than filled with invented sign-offs.
