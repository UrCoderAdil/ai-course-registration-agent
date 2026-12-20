# Abstract data types: abstraction functions, representation invariants, `checkRep()`

Every mutable or constrained abstraction in the system has the same four-part specification: the abstract value it stands
for (AF), the structural rules it must keep (RI), the check that enforces them (`checkRep`), and the argument that no
mutable representation escapes.

## 1. `SeatGrid` (new; thread-safe mutable ADT) - [`SeatGrid.java`](../src/main/java/edu/registration/SeatGrid.java)

| | |
| --- | --- |
| Abstract value | The live seat occupancy of every section: a partial function from section ID to (capacity, occupancy). |
| Rep | `Map<String, Seat> seats`, `int totalEnrolled`, `ReentrantLock lock`. `Seat` is an immutable record `(capacity, enrolled)`. |
| **AF** | `AF(seats) = { s -> (seats[s].capacity, seats[s].enrolled) \| s in seats.keySet() }` |
| **RI** | 1. `seats` non-null with no null key or value. 2. Every key non-blank. 3. For each entry `0 <= enrolled <= capacity`. 4. `totalEnrolled == sum of enrolled`. |
| `checkRep()` | Private; returns `false` if any clause fails. Called as `assert checkRep()` at the start and end of **every** public method (`reserve`, `release`, `seat`, `snapshot`, `totalEnrolled`) and at the end of the constructor. |
| Rep exposure | No field is returned or assigned from a parameter. The constructor copies its map (`Map.copyOf`). `snapshot()` returns `Map.copyOf` of immutable `Seat` values. All fields are `private`. |
| Thread safety | One lock guards both mutable fields; every public method is one critical section. See [concurrency-proof.md](concurrency-proof.md). |
| Whitebox tests | `constructorMakesADefensiveCopy`, `snapshotIsImmutableAndDetachedFromLaterChanges`, `allFieldsArePrivateAndNoMethodReturnsARawCollection`, `checkRepDetectsAnInvariantViolation`. |

## 2. `SeatLedger` (database-backed) - `H2Repository.SeatLedger`

| | |
| --- | --- |
| Abstract value | A section's seat occupancy. |
| **AF** | Maps the constrained H2 row `(id, capacity, enrolled)` to the pair (capacity, occupancy). |
| **RI** | `0 <= enrolled <= capacity`, enforced twice: by a database `CHECK` constraint and by `checkRep(Offering)`. |
| `checkRep()` | Called with `assert` before and after `reserve` and `release`. |
| Atomicity | `reserve` is a single conditional `UPDATE ... WHERE enrolled < capacity`; the last seat cannot be won twice even by two connections. |

## 3. `CreditLoad` - `Eligibility.CreditLoad`

| | |
| --- | --- |
| **AF** | The total approved plus planned credits of a student in a term. |
| **RI** | `total >= 0`. |
| `checkRep()` | `assert checkRep(total)` in the constructor and at the start and end of `add`. `add` returns a new value (immutable), so earlier snapshots are never mutated. |

## 4. Immutable abstractions (invariants enforced in the constructor)

| ADT | AF | RI (enforced by) |
| --- | --- | --- |
| `Offering` | a section with capacity and occupancy | `0 <= enrolled <= capacity` (compact constructor) |
| `Slot` | a weekly meeting time | `0 <= start < end <= 1440`; days copied (`Set.copyOf`) |
| `Window` | an inclusive registration interval | both ends are ISO instants and `opens <= closes` (compact constructor; BUG-2) |
| `RuleSet` | a priority-ordered policy | non-empty, unique rule IDs, list copied (`List.copyOf`), `assert valid(rules)` |
| `Prerequisite` (`Required`/`All`/`Any`) | an AND/OR requirement tree | sealed interface, children copied with `List.copyOf` |
| `Student`, `Course`, `Request`, `Decision`, `Audit`, `EvaluationContext`, `Score`, ... | immutable snapshots | every collection component copied in the compact constructor |

## 5. Representation-exposure audit

The audit is automated in [`ImmutabilityTest`](../src/test/java/edu/registration/ImmutabilityTest.java) and
[`SeatGridTest`](../src/test/java/edu/registration/SeatGridTest.java):

1. **Constructor copies** - mutate the original collection after construction, assert the ADT value is unchanged.
2. **Getters return frozen values** - `UnsupportedOperationException` on `add`, `put`, `clear`.
3. **`identified()` returns a new object** - the original `Decision` keeps its empty IDs.
4. **Reflection audit** - every field of `SeatGrid` is private and no public method returns a raw `Collection`.

Known limit: Java records are shallowly final. `Map.copyOf`/`List.copyOf` give structural immutability, and every element type
stored in those collections (`Double`, `String`, other records) is itself immutable, so the copies are deep in effect.
