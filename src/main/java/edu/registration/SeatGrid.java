package edu.registration;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Thread-safe abstract data type: the live seat occupancy of every course section (the "system grid").
 *
 * <h2>Abstraction function</h2>
 * {@code AF(seats) = } the partial function that maps each section ID {@code s} in {@code seats.keySet()} to the
 * pair (capacity, occupancy) = ({@code seats.get(s).capacity()}, {@code seats.get(s).enrolled()}). Sections not in
 * the key set do not exist in the abstract grid.
 *
 * <h2>Representation invariant</h2>
 * <ol>
 *   <li>{@code seats} is non-null and contains no null key or null value;</li>
 *   <li>every key is a non-blank string;</li>
 *   <li>for every entry, {@code 0 <= enrolled <= capacity};</li>
 *   <li>{@code totalEnrolled} equals the sum of all {@code enrolled} values (cached aggregate).</li>
 * </ol>
 * The invariant is verified by {@link #checkRep()}, called through {@code assert} at the start and the end of
 * every public method, and by the immutable {@link Seat} constructor for item 3.
 *
 * <h2>Representation exposure</h2>
 * {@code seats} is private and never returned or stored from a parameter: the constructor copies its argument and
 * {@link #snapshot()} returns an immutable copy of immutable {@link Seat} values. {@code Seat} is a record of two
 * ints, so no mutable object ever crosses the boundary.
 *
 * <h2>Thread safety argument</h2>
 * All access to the mutable fields {@code seats} and {@code totalEnrolled} happens while holding {@code lock}
 * (a {@link ReentrantLock}). Every public method acquires the lock before reading or writing and
 * releases it in a {@code finally} block, so each method is atomic with respect to every other method (the
 * critical sections are totally ordered). A reservation reads the current occupancy and writes the new one inside
 * the same critical section, hence two threads can never both observe the last free seat (no check-then-act race).
 * No method calls foreign code while the lock is held and the grid takes only this one lock, so deadlock is
 * impossible.
 */
final class SeatGrid {
    /** Immutable seat counters for one section. Invariant: {@code 0 <= enrolled <= capacity}. */
    record Seat(int capacity, int enrolled) {
        Seat {
            if (capacity < 0 || enrolled < 0 || enrolled > capacity) {
                throw new IllegalArgumentException("Invalid seat counters: " + enrolled + "/" + capacity);
            }
        }
        /** @return free seats, always {@code >= 0} */
        int free() { return capacity - enrolled; }
    }

    private final Map<String, Seat> seats = new HashMap<>();
    private int totalEnrolled;
    private final ReentrantLock lock = new ReentrantLock();

    /**
     * Creates a grid with empty sections.
     *
     * <p><b>Requires:</b> every key is non-blank and every capacity is {@code >= 0}.<br>
     * <b>Ensures:</b> the grid has exactly the given sections, all with occupancy 0; later changes to
     * {@code capacities} do not affect the grid (defensive copy).
     *
     * @param capacities section ID to capacity
     * @throws NullPointerException     if the map, a key or a value is null
     * @throws IllegalArgumentException if a key is blank or a capacity is negative
     */
    SeatGrid(Map<String, Integer> capacities) {
        for (Map.Entry<String, Integer> entry : Map.copyOf(capacities).entrySet()) {
            if (entry.getKey().isBlank()) throw new IllegalArgumentException("Blank section id");
            seats.put(entry.getKey(), new Seat(entry.getValue(), 0));
        }
        assert checkRep();
    }

    /**
     * Atomically reserves one seat.
     *
     * <p><b>Requires:</b> {@code section} is non-null.<br>
     * <b>Ensures:</b> returns {@code true} iff the section existed and had a free seat, in which case its
     * occupancy increased by exactly one; otherwise the grid is unchanged. Occupancy never exceeds capacity.
     *
     * @param section section ID
     * @return whether a seat was reserved
     * @throws NullPointerException if {@code section} is null
     */
    boolean reserve(String section) {
        java.util.Objects.requireNonNull(section, "section");
        lock.lock();
        try {
            assert checkRep();
            Seat seat = seats.get(section);
            boolean reserved = seat != null && seat.free() > 0;
            if (reserved) {
                seats.put(section, new Seat(seat.capacity(), seat.enrolled() + 1));
                totalEnrolled++;
            }
            assert checkRep();
            return reserved;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Atomically releases one occupied seat.
     *
     * <p><b>Requires:</b> the section exists and has occupancy {@code > 0}.<br>
     * <b>Ensures:</b> its occupancy decreased by exactly one.
     *
     * @param section section ID
     * @throws NullPointerException  if {@code section} is null
     * @throws IllegalStateException if the section is unknown or has no occupied seat (underflow)
     */
    void release(String section) {
        java.util.Objects.requireNonNull(section, "section");
        lock.lock();
        try {
            assert checkRep();
            Seat seat = seats.get(section);
            if (seat == null || seat.enrolled() == 0) throw new IllegalStateException("Seat underflow in " + section);
            seats.put(section, new Seat(seat.capacity(), seat.enrolled() - 1));
            totalEnrolled--;
            assert checkRep();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Reads one section's counters consistently.
     *
     * @param section section ID
     * @return the current immutable counters
     * @throws NullPointerException     if {@code section} is null
     * @throws IllegalArgumentException if the section is unknown
     */
    Seat seat(String section) {
        java.util.Objects.requireNonNull(section, "section");
        lock.lock();
        try {
            assert checkRep();
            Seat seat = seats.get(section);
            if (seat == null) throw new IllegalArgumentException("Unknown section " + section);
            return seat;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Consistent point-in-time copy of the whole grid.
     *
     * <p><b>Ensures:</b> the result is immutable and unaffected by later reservations; all values come from one
     * critical section, so the copy never shows a half-applied change.
     *
     * @return immutable map section ID to counters
     */
    Map<String, Seat> snapshot() {
        lock.lock();
        try {
            assert checkRep();
            return Map.copyOf(seats);
        } finally {
            lock.unlock();
        }
    }

    /** @return total occupied seats across all sections (consistent with {@link #snapshot()}) */
    int totalEnrolled() {
        lock.lock();
        try {
            assert checkRep();
            return totalEnrolled;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Representation-invariant check. Must be called with the lock held (or from the constructor).
     *
     * @return {@code true} if every clause of the representation invariant holds
     */
    private boolean checkRep() {
        if (seats == null) return false;
        int sum = 0;
        for (Map.Entry<String, Seat> entry : seats.entrySet()) {
            Seat seat = entry.getValue();
            if (entry.getKey() == null || entry.getKey().isBlank() || seat == null) return false;
            if (seat.enrolled() < 0 || seat.enrolled() > seat.capacity()) return false;
            sum += seat.enrolled();
        }
        return sum == totalEnrolled;
    }
}
