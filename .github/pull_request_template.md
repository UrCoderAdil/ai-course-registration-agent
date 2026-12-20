## What and why
<!-- One paragraph. Reference the requirement group, e.g. (C-04, FR-DSL-05). -->

## Type
- [ ] feature/*  - [ ] bugfix/*  - [ ] docs/*

## Evidence
- [ ] `mvn clean verify` passes locally (paste the test count)
- [ ] New or changed public methods have Javadoc with @param, @return, @throws, requires/ensures
- [ ] New data types are immutable or document AF, RI and checkRep()
- [ ] Tests were written from the specification (partitions and boundaries listed in the PR)
- [ ] Bug fixes include a test that failed before the fix

## Peer review (reviewer fills this in; the author must not review their own PR)
| Check | Result | Comment |
| --- | --- | --- |
| Contract matches the code (pre/postconditions) | | |
| No representation exposure (copies in, copies out) | | |
| Thread-safety argument is stated and plausible | | |
| Tests cover the partitions and boundaries | | |
| Commit messages are atomic and descriptive | | |

Reviewer: @______  Verdict: approve / request changes
