# Concurrency design and race-freedom argument

## Model

Registration traffic is a stream of immutable `EnrollmentEvent` messages. Both concurrency models of the course are used on
purpose, each where it fits:

| Model | Where | Why |
| --- | --- | --- |
| **Message passing** | Producers `submit()` an event; each `SectionAgentWorker` thread takes events from its own `LinkedBlockingQueue`. Events are routed by `floorMod(sectionId.hashCode(), workers)`. | One section has exactly one owner thread, so per-section order equals submission order and no two workers ever decide on the same section. |
| **Shared memory** | All workers share one `SeatGrid`, guarded by one `ReentrantLock`. | The seat count is global state that the REST side, tests and snapshots must read consistently. |

The REST service is a second concurrent client: a bounded queue feeds 24 request workers, and each request runs in one
short H2 transaction behind a single coordinator row (see `architecture.md`, "Threads and transactions").

## Claims and proofs

**Claim 1 - no oversell.** At every point in time, for every section `0 <= enrolled <= capacity`.

*Proof.* `enrolled` changes only in `SeatGrid.reserve` and `SeatGrid.release`. Both run entirely inside `lock.lock() ... finally
lock.unlock()`, so critical sections are totally ordered. `reserve` reads `seat.free()` and writes `enrolled + 1` in the same
critical section, and only when `free() > 0`; therefore the write cannot exceed capacity. `release` writes `enrolled - 1`
only when `enrolled > 0`. The `Seat` constructor also rejects any pair that violates the bound, so even a coding mistake
would throw instead of storing an invalid value. By induction over the totally ordered critical sections the invariant holds
after each one. Q.E.D.

**Claim 2 - the last seat is won by exactly one thread (no check-then-act race).** The decision "is there a seat?" and the
action "take it" are one critical section (`reserve` returns a boolean). A worker never reads the occupancy and reserves
later as two steps: the read in `handle()` is only used to *evaluate the DSL policy*, and the final authority is the boolean
from `reserve`. If the policy said APPROVED but `reserve` returns false, the worker downgrades the result to WAITLISTED
(`AgentRuntime.handle`). Hence two threads can both pass the policy but only one reserves.

**Claim 3 - bookkeeping is consistent.** `totalEnrolled` is updated in the same critical section as the section counter
(RI clause 4). `snapshot()` copies the whole map inside one critical section, so a snapshot never shows a half-applied
change.

**Claim 4 - no data race on messages.** `EnrollmentEvent` and `AgentResult` are records with immutable components. A
`BlockingQueue.put` happens-before the corresponding `take`, so the consumer sees the fully constructed object.

**Claim 5 - thread confinement.** The duplicate-request set `seen` belongs to one worker and is touched only by that
worker's thread; it needs no lock. Because routing is by section and the key includes the section, the same student/section
pair always reaches the same worker.

**Claim 6 - deadlock freedom.** `SeatGrid` takes one lock and calls no foreign code while holding it. Workers hold no lock
while evaluating rules or blocking on their queue. A wait-for cycle needs at least two locks, so none can form.

**Claim 7 - termination and no lost event.** Each event increments `submitted` before it is queued and `processed` in a
`finally` block after handling, even if handling throws (the worker turns the failure into a REJECTED result and keeps
running). `awaitIdle` therefore completes when every submitted event has a result. `close()` sends one poison pill per queue,
so workers end after finishing the queued events and without `Thread.stop`.

**Claim 8 - determinism for a single producer.** With one producer thread, events of a section enter one FIFO queue in
submission order and are handled by one thread, so every decision depends only on that section's earlier events. The number
of workers therefore cannot change any decision.

## Evidence (all run with assertions enabled)

| Test | What it demonstrates |
| --- | --- |
| `SeatGridTest.concurrentReserveNeverOversells` | 200 threads released at once by a latch compete for 50 seats; exactly 50 succeed. |
| `SeatGridTest.interleavedReserveAndReleaseKeepTheInvariantAndTheBookkeeping` | 16 threads x 20 000 random reserve/release operations on 3 sections; invariant sampled during the run; the net count equals `totalEnrolled()`. |
| `AgentRuntimeTest.everyEventGetsExactlyOneResultAndNoSectionIsOversold` | 4 producers, 8 workers, 20 000 events, 16 sections: one result per event, `approved == reserved == sections x capacity`, one owner worker per section. |
| `AgentRuntimeTest.singleProducerResultsAreIdenticalForOneAndManyWorkers` | Identical outcomes for 1, 3 and 8 workers (Claim 8). |
| `RegistrationIntegrationTest` (existing) | 100 request threads against one free seat and against ten free seats through the REST service and H2. |

## Limits

The proof covers the in-memory runtime and the in-process service. A production deployment across several JVMs needs the
database constraint (already present) as the single source of truth, which is why the H2 ledger uses a conditional `UPDATE`
and a `CHECK` constraint instead of only an application lock.
