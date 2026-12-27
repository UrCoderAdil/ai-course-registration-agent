package edu.registration;

import static edu.registration.Domain.*;
import static org.junit.jupiter.api.Assertions.*;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;

/** Runs every registration test on PostgreSQL, then checks what only a shared database can promise. */
class PostgresIntegrationTest extends RegistrationIntegrationTest {
    private static final Instant START = Instant.parse("2026-12-03T12:00:00Z");
    private static final String SECRET = "shared-test-secret";
    private static EmbeddedPostgres server;

    @BeforeAll static void start() throws Exception { server = EmbeddedPostgres.start(); }
    @AfterAll static void stop() throws Exception { server.close(); }

    private static H2Repository.Opened open(Instant now, Duration reset) {
        return H2Repository.openShared("postgres://postgres:postgres@localhost:" + server.getPort() + "/postgres", SECRET, now, reset);
    }
    private static RegistrationService service(H2Repository.Opened opened) {
        return new RegistrationService(opened.repository(), Settings.load(), Clock.fixed(START, ZoneOffset.UTC));
    }
    private static Request course(String code) {
        return new Request("DEMO", List.of(code + "-DEMO-A"), false);
    }

    /** A zero reset age gives every test fresh data. */
    @Override H2Repository.Opened database() { return open(START, Duration.ZERO); }

    @Test void twoServersShareSessionsDataAndTheLastSeat() throws Exception {
        try (var first = open(START, null).repository(); var second = open(START, null).repository()) {
            var one = new RegistrationService(first, Settings.load(), Clock.fixed(START, ZoneOffset.UTC));
            var two = new RegistrationService(second, Settings.load(), Clock.fixed(START, ZoneOffset.UTC));
            String student = Seed.accountToken("S001", SECRET);
            one.submit(student, one.previewSubmit(student, null, course("CS545")).confirmationToken());
            assertEquals(9, two.status(student, null, "DEMO").credits());

            String s3 = Seed.accountToken("S003", SECRET), s4 = Seed.accountToken("S004", SECRET);
            String c3 = one.previewSubmit(s3, null, course("CS530")).confirmationToken();
            String c4 = two.previewSubmit(s4, null, course("CS530")).confirmationToken();
            var gate = new CountDownLatch(1);
            var workers = Executors.newFixedThreadPool(2);
            try {
                var a = workers.submit(() -> { gate.await(); return one.submit(s3, c3).decisions().get(0).status(); });
                var b = workers.submit(() -> { gate.await(); return two.submit(s4, c4).decisions().get(0).status(); });
                gate.countDown();
                assertEquals(Set.of(Status.APPROVED, Status.WAITLISTED), Set.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS)));
            } finally { workers.shutdownNow(); }
        }
    }

    @Test void dataSurvivesARestartUntilTheResetAge() {
        String student = Seed.accountToken("S001", SECRET);
        try (var first = open(START, Duration.ofHours(24)).repository()) {
            var one = new RegistrationService(first, Settings.load(), Clock.fixed(START, ZoneOffset.UTC));
            one.submit(student, one.previewSubmit(student, null, course("CS545")).confirmationToken());
        }
        var kept = open(START.plus(Duration.ofHours(23)), Duration.ofHours(24));
        assertEquals(9, service(kept).status(student, null, "DEMO").credits());
        kept.repository().close();
        var reset = open(START.plus(Duration.ofHours(24)), Duration.ofHours(24));
        assertEquals(6, service(reset).status(student, null, "DEMO").credits());
        reset.repository().close();
    }

    @Test void requestRoleCannotRewriteTheAuditLogOrGrades() throws Exception {
        try (Connection connection = server.getPostgresDatabase().getConnection(); Statement sql = connection.createStatement()) {
            sql.execute("SET ROLE registration_runtime");
            for (String attack : List.of("DELETE FROM audit_log", "UPDATE audit_log SET payload_json='{}'",
                    "UPDATE students SET payload_json='{}'", "DROP TABLE audit_log")) {
                assertEquals("42501", assertThrows(SQLException.class, () -> sql.execute(attack)).getSQLState(), attack);
            }
        }
    }

    @Test void refusesIncompleteAddressesAndAMissingSecret() {
        assertThrows(IllegalArgumentException.class, () -> new PostgresPool("postgres://host/database"));
        assertThrows(IllegalArgumentException.class, () -> H2Repository.openShared("postgres://a:b@localhost/x", " ", START, null));
        assertFalse(PostgresPool.handles(null));
        assertTrue(PostgresPool.handles("postgresql://a:b@localhost/x"));
    }
}
