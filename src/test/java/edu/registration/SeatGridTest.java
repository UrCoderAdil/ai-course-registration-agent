package edu.registration;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Tests for the {@link SeatGrid} ADT. Partitions: capacity 0 / 1 / many; reserve on free / full / unknown;
 * release on occupied / empty / unknown. Whitebox: rep invariant, defensive copying, rep exposure.
 */
class SeatGridTest {
    @Test void reserveFillsToCapacityThenRefuses() {
        var grid = new SeatGrid(Map.of("S1", 2));
        assertTrue(grid.reserve("S1"));
        assertTrue(grid.reserve("S1"));
        assertFalse(grid.reserve("S1"));
        assertEquals(new SeatGrid.Seat(2, 2), grid.seat("S1"));
        assertEquals(2, grid.totalEnrolled());
    }

    @Test void zeroCapacityNeverReserves() {
        var grid = new SeatGrid(Map.of("S0", 0));
        assertFalse(grid.reserve("S0"));
        assertEquals(0, grid.totalEnrolled());
    }

    @Test void unknownSectionIsRefusedNotCreated() {
        var grid = new SeatGrid(Map.of("S1", 1));
        assertFalse(grid.reserve("NOPE"));
        assertThrows(IllegalArgumentException.class, () -> grid.seat("NOPE"));
        assertEquals(1, grid.snapshot().size());
    }

    @Test void releaseRestoresSeatAndUnderflowIsDetected() {
        var grid = new SeatGrid(Map.of("S1", 1));
        assertThrows(IllegalStateException.class, () -> grid.release("S1"));
        assertTrue(grid.reserve("S1"));
        grid.release("S1");
        assertEquals(0, grid.seat("S1").enrolled());
        assertThrows(IllegalStateException.class, () -> grid.release("S1"));
        assertThrows(IllegalStateException.class, () -> grid.release("NOPE"));
        assertEquals(0, grid.totalEnrolled());
    }

    @Test void constructorRejectsBadInputs() {
        assertThrows(IllegalArgumentException.class, () -> new SeatGrid(Map.of("S", -1)));
        assertThrows(IllegalArgumentException.class, () -> new SeatGrid(Map.of(" ", 1)));
        assertThrows(NullPointerException.class, () -> new SeatGrid(null));
        assertThrows(IllegalArgumentException.class, () -> new SeatGrid.Seat(1, 2));
        assertThrows(IllegalArgumentException.class, () -> new SeatGrid.Seat(1, -1));
        assertThrows(NullPointerException.class, () -> new SeatGrid(Map.of("S1", 1)).reserve(null));
    }

    // ---- representation-exposure audit (whitebox) ----

    @Test void constructorMakesADefensiveCopy() {
        Map<String, Integer> input = new HashMap<>(Map.of("S1", 1));
        var grid = new SeatGrid(input);
        input.put("S2", 9);
        input.put("S1", 99);
        assertEquals(Set.of("S1"), grid.snapshot().keySet());
        assertEquals(1, grid.seat("S1").capacity());
    }

    @Test void snapshotIsImmutableAndDetachedFromLaterChanges() {
        var grid = new SeatGrid(Map.of("S1", 3));
        Map<String, SeatGrid.Seat> before = grid.snapshot();
        assertThrows(UnsupportedOperationException.class, () -> before.put("S2", new SeatGrid.Seat(1, 0)));
        assertThrows(UnsupportedOperationException.class, () -> before.remove("S1"));
        grid.reserve("S1");
        assertEquals(0, before.get("S1").enrolled(), "old snapshot must not change");
        assertEquals(1, grid.snapshot().get("S1").enrolled());
    }

    @Test void allFieldsArePrivateAndNoMethodReturnsARawCollection() {
        for (var method : SeatGrid.class.getDeclaredMethods()) {
            if (method.isSynthetic() || java.lang.reflect.Modifier.isPrivate(method.getModifiers())) continue;
            Class<?> type = method.getReturnType();
            assertFalse(java.util.Collection.class.isAssignableFrom(type), method.getName() + " returns a raw collection");
        }
        for (var field : SeatGrid.class.getDeclaredFields()) {
            if (field.isSynthetic()) continue;
            assertTrue(java.lang.reflect.Modifier.isPrivate(field.getModifiers()), field.getName() + " must be private");
        }
    }

    @Test void checkRepDetectsAnInvariantViolation() throws Exception {
        var grid = new SeatGrid(Map.of("S1", 1));
        var total = SeatGrid.class.getDeclaredField("totalEnrolled");
        total.setAccessible(true);
        total.setInt(grid, 5); // simulate memory corruption / a buggy mutator
        assertThrows(AssertionError.class, () -> grid.reserve("S1"),
            "assert checkRep() must fire when RI clause 4 is broken (tests run with -ea)");
    }

    // ---- thread safety ----

    @Test void concurrentReserveNeverOversells() throws Exception {
        int seats = 50, threads = 200;
        var grid = new SeatGrid(Map.of("S1", seats));
        var wins = new AtomicInteger();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) futures.add(pool.submit(() -> {
                start.await();
                if (grid.reserve("S1")) wins.incrementAndGet();
                return null;
            }));
            start.countDown();
            for (var future : futures) future.get(10, TimeUnit.SECONDS);
        } finally { pool.shutdown(); }
        assertEquals(seats, wins.get());
        assertEquals(new SeatGrid.Seat(seats, seats), grid.seat("S1"));
    }

    @Test void interleavedReserveAndReleaseKeepTheInvariantAndTheBookkeeping() throws Exception {
        var grid = new SeatGrid(Map.of("A", 5, "B", 3, "C", 8));
        var net = new AtomicInteger();
        var failure = new ConcurrentLinkedQueue<Throwable>();
        var pool = Executors.newFixedThreadPool(16);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 16; t++) {
                final long seed = t;
                futures.add(pool.submit(() -> {
                    Random random = new Random(seed);
                    List<String> held = new ArrayList<>();
                    try {
                        for (int i = 0; i < 20_000; i++) {
                            String section = List.of("A", "B", "C").get(random.nextInt(3));
                            if (random.nextBoolean() || held.isEmpty()) {
                                if (grid.reserve(section)) { held.add(section); net.incrementAndGet(); }
                            } else {
                                grid.release(held.remove(held.size() - 1));
                                net.decrementAndGet();
                            }
                            if (i % 997 == 0) {
                                for (var seat : grid.snapshot().values()) assertTrue(seat.enrolled() <= seat.capacity());
                            }
                        }
                    } catch (Throwable error) { failure.add(error); }
                }));
            }
            for (var future : futures) future.get(60, TimeUnit.SECONDS);
        } finally { pool.shutdown(); }
        assertTrue(failure.isEmpty(), () -> String.valueOf(failure.peek()));
        assertEquals(net.get(), grid.totalEnrolled());
        assertEquals(grid.totalEnrolled(), grid.snapshot().values().stream().mapToInt(SeatGrid.Seat::enrolled).sum());
    }
}
