package edu.registration;

import static edu.registration.Domain.*;
import static edu.registration.Repository.Data.*;

import org.h2.jdbcx.JdbcConnectionPool;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;

/**
 * JDBC adapter for the embedded H2 database and, when a server address is given, a shared PostgreSQL database.
 * Request transactions have no DDL grants and can only append audit entries in either one.
 */
final class H2Repository implements Repository, AutoCloseable {
    private static final List<String> DOCUMENTS = List.of("actor", "permission", "student", "course", "term",
        "registration", "policy", "notice", "confirmation", "review", "offering", "professor", "supervision");
    private static final String SHARED_ROLE = "registration_runtime";
    private static final List<String> PHASE_B = List.of("prof_research_areas", "prof_publications", "student_thesis_interests");
    private final JdbcConnectionPool pool;
    private final Schema schema;
    private final Connection anchor;
    private final PostgresPool postgres;

    record Opened(H2Repository repository, Map<String, String> newTokens) {}

    private H2Repository(JdbcConnectionPool pool, Schema schema, Connection anchor) {
        this.pool = pool;
        this.schema = schema;
        this.anchor = anchor;
        this.postgres = null;
    }
    private H2Repository(PostgresPool postgres, Schema schema) {
        this.pool = null;
        this.anchor = null;
        this.schema = schema;
        this.postgres = postgres;
    }

    /**
     * Opens a PostgreSQL database that several servers can share.
     * @param secret derives every account's token, so all servers accept the same sessions
     * @param resetAfter age at which the synthetic data is seeded again, or null to keep it
     */
    static Opened openShared(String address, String secret, Instant now, java.time.Duration resetAfter) {
        if (secret == null || secret.isBlank()) throw new IllegalArgumentException("REGISTRATION_TOKEN_SECRET is required with DATABASE_URL.");
        Schema schema = new Schema(Settings.properties("schema.properties", "REGISTRATION_SCHEMA"), true);
        PostgresPool pool = new PostgresPool(address);
        try {
            Connection admin = pool.borrow();
            try (Statement ddl = admin.createStatement()) {
                // Servers may start together. The first one prepares the database and the others wait for it.
                ddl.execute("SELECT pg_advisory_xact_lock(314159)");
                String key = schema.id + " VARCHAR(180) COLLATE \"C\"", body = schema.document + " TEXT NOT NULL";
                for (String logical : DOCUMENTS) {
                    String extra = logical.equals("offering") ? ", " + schema.capacity + " INT NOT NULL, " + schema.enrolled
                        + " INT NOT NULL, CHECK (" + schema.enrolled + " >= 0 AND " + schema.enrolled + " <= " + schema.capacity + ")" : "";
                    ddl.execute("CREATE TABLE IF NOT EXISTS " + schema.table(logical) + " (" + key + " PRIMARY KEY, " + body + extra + ")");
                }
                ddl.execute("CREATE TABLE IF NOT EXISTS " + schema.table("audit") + " (" + schema.sequence
                    + " BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, " + key + " UNIQUE NOT NULL, " + body + ")");
                ddl.execute("CREATE TABLE IF NOT EXISTS " + schema.table("mutex") + " (lock_id INT PRIMARY KEY, seeded_at VARCHAR(40))");
                ddl.execute("INSERT INTO " + schema.table("mutex") + " (lock_id) VALUES (1) ON CONFLICT DO NOTHING");
                ddl.execute("DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='" + SHARED_ROLE + "') THEN CREATE ROLE "
                    + SHARED_ROLE + " NOLOGIN; END IF; END $$");
                ddl.execute("GRANT " + SHARED_ROLE + " TO CURRENT_USER");
                ddl.execute("GRANT USAGE ON SCHEMA public TO " + SHARED_ROLE);
                for (String logical : DOCUMENTS) ddl.execute("GRANT " + grants(logical) + " ON " + schema.table(logical) + " TO " + SHARED_ROLE);
                ddl.execute("GRANT SELECT, INSERT ON " + schema.table("audit") + " TO " + SHARED_ROLE);
                ddl.execute("GRANT SELECT, UPDATE ON " + schema.table("mutex") + " TO " + SHARED_ROLE);
                String seeded;
                try (ResultSet row = ddl.executeQuery("SELECT seeded_at FROM " + schema.table("mutex") + " WHERE lock_id=1 FOR UPDATE")) {
                    row.next();
                    seeded = row.getString(1);
                }
                Rows setup = new Rows(admin, schema);
                if (seeded == null || resetAfter != null && !now.isBefore(Instant.parse(seeded).plus(resetAfter))) {
                    for (String logical : DOCUMENTS) setup.update("DELETE FROM " + schema.table(logical));
                    setup.update("DELETE FROM " + schema.table("audit"));
                    Seed.populate(setup::save, now, secret);
                    setup.update("UPDATE " + schema.table("mutex") + " SET seeded_at=? WHERE lock_id=1", now.toString());
                }
                setup.update("DELETE FROM " + schema.table("professor"));
                Seed.supervisors(setup::save);
                Map<String, String> tokens = new LinkedHashMap<>();
                for (Actor actor : setup.all("actor", Actor.class)) tokens.put(actor.id(), Seed.accountToken(actor.id(), secret));
                admin.commit();
                return new Opened(new H2Repository(pool, schema), Map.copyOf(tokens));
            } finally { pool.giveBack(admin); }
        } catch (SQLException | RuntimeException error) {
            pool.close();
            throw new IllegalStateException("Could not initialize the shared repository", error);
        }
    }

    private static String grants(String logical) {
        return switch (logical) {
            case "actor", "permission", "student", "course", "term", "professor" -> "SELECT";
            default -> "SELECT, INSERT, UPDATE";
        };
    }

    /** One request's connection. In the shared database it runs with the restricted role until its transaction ends. */
    private final class Lease implements AutoCloseable {
        final Connection connection;
        Lease() throws SQLException {
            connection = postgres == null ? pool.getConnection() : postgres.borrow();
            if (postgres == null) return;
            try (Statement setup = connection.createStatement()) {
                setup.execute("SET LOCAL ROLE " + SHARED_ROLE + "; SET LOCAL lock_timeout = '10s'");
            } catch (SQLException error) {
                close();
                throw error;
            }
        }
        @Override public void close() throws SQLException {
            if (postgres == null) connection.close(); else postgres.giveBack(connection);
        }
    }

    static Opened open(String url, String adminUser, String adminPassword, Instant now, boolean reseed) {
        Schema schema = new Schema(Settings.properties("schema.properties", "REGISTRATION_SCHEMA"), false);
        String appUser = "REGISTRATION_RUNTIME";
        String appPassword = UUID.randomUUID().toString();
        Connection anchor = null;
        JdbcConnectionPool pool = null;
        try (Connection admin = DriverManager.getConnection(url, adminUser, adminPassword)) {
            try (Statement ddl = admin.createStatement()) {
                for (String logical : DOCUMENTS) {
                    String extra = logical.equals("offering") ? ", " + schema.capacity + " INT NOT NULL, " + schema.enrolled
                        + " INT NOT NULL, CHECK (" + schema.enrolled + " >= 0 AND " + schema.enrolled + " <= " + schema.capacity + ")" : "";
                    ddl.execute("CREATE TABLE IF NOT EXISTS " + schema.table(logical) + " (" + schema.id
                        + " VARCHAR(180) PRIMARY KEY, " + schema.document + " CLOB NOT NULL" + extra + ")");
                }
                ddl.execute("CREATE TABLE IF NOT EXISTS " + schema.table("audit") + " (" + schema.sequence
                    + " BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, " + schema.id + " VARCHAR(180) UNIQUE NOT NULL, "
                    + schema.document + " CLOB NOT NULL)");
                ddl.execute("CREATE TABLE IF NOT EXISTS " + schema.table("mutex") + " (lock_id INT PRIMARY KEY)");
                ddl.execute("MERGE INTO " + schema.table("mutex") + " KEY(lock_id) VALUES (1)");
                for (String name : PHASE_B) ddl.execute("CREATE TABLE IF NOT EXISTS " + name + " (" + schema.id
                    + " VARCHAR(180) PRIMARY KEY, " + schema.document + " CLOB NOT NULL)");
                ddl.execute("CREATE USER IF NOT EXISTS " + appUser + " PASSWORD '" + appPassword + "'");
                ddl.execute("ALTER USER " + appUser + " SET PASSWORD '" + appPassword + "'");
                for (String logical : DOCUMENTS) {
                    ddl.execute("GRANT " + grants(logical) + " ON " + schema.table(logical) + " TO " + appUser);
                }
                ddl.execute("GRANT SELECT, INSERT ON " + schema.table("audit") + " TO " + appUser);
                ddl.execute("GRANT SELECT, UPDATE ON " + schema.table("mutex") + " TO " + appUser);
            }
            admin.setAutoCommit(false);
            Rows setup = new Rows(admin, schema);
            if (reseed) {
                for (String logical : DOCUMENTS) setup.update("DELETE FROM " + schema.table(logical));
                setup.update("DELETE FROM " + schema.table("audit"));
            }
            Map<String, String> tokens = setup.all("actor", Actor.class).isEmpty() ? Seed.populate(setup::save, now) : Map.of();
            // The directory file is the source of truth, so edits apply on restart and older databases gain the feature.
            setup.update("DELETE FROM " + schema.table("professor"));
            Seed.supervisors(setup::save);
            admin.commit();
            anchor = DriverManager.getConnection(url, appUser, appPassword);
            pool = JdbcConnectionPool.create(url, appUser, appPassword);
            pool.setMaxConnections(24);
            pool.setLoginTimeout(10);
            return new Opened(new H2Repository(pool, schema, anchor), Map.copyOf(tokens));
        } catch (SQLException | RuntimeException error) {
            if (pool != null) pool.dispose();
            if (anchor != null) try { anchor.close(); } catch (SQLException close) { error.addSuppressed(close); }
            throw new IllegalStateException("Could not initialize the embedded repository", error);
        }
    }

    @Override public <T> T execute(String token, String action, Instant at, Function<Session, T> work) {
        if (token == null || token.isBlank()) throw Fault.unauthenticated();
        try (Lease lease = new Lease()) {
            Connection connection = lease.connection;
            connection.setAutoCommit(false);
            Rows rows = new Rows(connection, schema);
            Actor actor = actor(rows, token);
            try (Statement lock = connection.createStatement()) {
                if (postgres == null) lock.execute("SET LOCK_TIMEOUT 10000");
                try (ResultSet result = lock.executeQuery("SELECT lock_id FROM " + schema.table("mutex") + " WHERE lock_id=1 FOR UPDATE")) {
                    if (!result.next()) throw new IllegalStateException("Missing transaction lock");
                }
            }
            Savepoint beforeWork = connection.setSavepoint();
            Scoped scope = new Scoped(rows, actor);
            try {
                T result = work.apply(scope);
                connection.commit();
                return result;
            } catch (Fault fault) {
                connection.rollback(beforeWork);
                if (fault.http == 403) scope.audit(scope.subject, "DENIAL", scope.version, "FORBIDDEN", List.of(fault.code),
                    Map.of("action", action, "permission", fault.field), at, null);
                connection.commit();
                throw fault;
            } catch (RuntimeException error) {
                connection.rollback();
                throw error;
            }
        } catch (SQLException error) {
            if (List.of("HYT00", "50200", "55P03").contains(String.valueOf(error.getSQLState()))) {
                throw Fault.conflict("The registration store is busy. Try again.");
            }
            throw new IllegalStateException("Database transaction failed", error);
        }
    }

    @Override public void authenticate(String token) {
        if (token == null || token.isBlank()) throw Fault.unauthenticated();
        try (Lease lease = new Lease()) {
            actor(new Rows(lease.connection, schema), token);
        } catch (SQLException error) { throw new IllegalStateException("Authentication store unavailable", error); }
    }

    private static Actor actor(Rows rows, String token) {
        Actor actor = rows.get("actor", digest(token), Actor.class);
        if (actor == null) throw Fault.unauthenticated();
        return actor;
    }

    @Override public void close() {
        if (postgres != null) {
            postgres.close();
            return;
        }
        pool.dispose();
        try { anchor.close(); } catch (SQLException error) { throw new IllegalStateException(error); }
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    private static final class Scoped implements Session {
        private final Rows rows;
        private final Actor actor;
        private final List<Permission> permissions;
        private final Map<String, Set<Data>> authorizedStudents = new HashMap<>();
        private final Set<String> authorizedReviews = new HashSet<>();
        private String subject;
        private String version = "";
        private String promotionOffering;

        Scoped(Rows rows, Actor actor) {
            this.rows = rows;
            this.actor = actor;
            subject = actor.id();
            permissions = rows.all("permission", Permission.class).stream().filter(p -> p.role() == actor.role()).toList();
        }

        @Override public Actor actor() { return actor; }
        @Override public StudentData student(String id, Data operation) {
            subject = id == null || id.isBlank() ? actor.id() : id;
            requirePermission(operation);
            if (actor.role() == Role.STUDENT && !actor.id().equals(subject)) throw Fault.forbidden(operation.name());
            Student student = rows.get("student", subject, Student.class);
            if (student == null) throw Fault.missing("student");
            if (!allowed(operation, student)) throw Fault.forbidden(operation.name());
            authorizedStudents.computeIfAbsent(subject, key -> new HashSet<>()).add(operation);
            return studentData(student);
        }
        private StudentData studentData(Student student) {
            return new StudentData(student, rows.find("registration", Registration.class, "/student", student.id()));
        }
        private void requirePermission(Data operation) {
            if (permissions.stream().noneMatch(p -> p.operation().equals(operation.name()))) throw Fault.forbidden(operation.name());
        }
        private boolean allowed(Data operation, Student student) {
            if (student == null) return false;
            return permissions.stream().filter(p -> p.operation().equals(operation.name())).anyMatch(p -> switch (p.scope()) {
                case SELF -> actor.id().equals(student.id());
                case ADVISEES -> actor.id().equals(student.advisor());
                case DEPT -> actor.department().equals(student.department());
                case ALL -> true;
            });
        }
        private boolean authorized(String student, Data operation) {
            return authorizedStudents.getOrDefault(student, Set.of()).contains(operation);
        }

        @Override public List<Course> courses() { requirePermission(SEARCH); return rows.all("course", Course.class); }
        @Override public List<Offering> offerings() { requirePermission(SEARCH); return rows.all("offering", Offering.class); }
        @Override public Term term(String id) {
            requirePermission(SEARCH);
            Term term = rows.get("term", id, Term.class);
            if (term == null) throw Fault.missing("term");
            return term;
        }
        @Override public List<Term> terms() { requirePermission(SEARCH); return rows.all("term", Term.class); }

        @Override public Policy activePolicy(String department) {
            requirePermission(SEARCH);
            List<Policy> policies = rows.find("policy", Policy.class, "/department", department);
            Policy policy = policies.stream().filter(Policy::active).findFirst().orElse(Seed.BASELINE);
            version = policy.version();
            return policy;
        }
        @Override public List<Policy> policies(String department) {
            authorizeDepartment(MANAGE_RULES, department);
            var history = rows.find("policy", Policy.class, "/department", department);
            var baseline = Seed.BASELINE;
            List<Policy> policies = new ArrayList<>();
            policies.add(new Policy(baseline.version(), baseline.department(), baseline.source(), baseline.actor(),
                baseline.createdAt(), history.stream().noneMatch(Policy::active)));
            policies.addAll(history);
            return List.copyOf(policies);
        }
        @Override public void activate(Policy policy) {
            authorizeDepartment(MANAGE_RULES, policy.department());
            for (Policy prior : rows.find("policy", Policy.class, "/department", policy.department())) {
                if (prior.active()) rows.save("policy", prior.version(),
                    new Policy(prior.version(), prior.department(), prior.source(), prior.actor(), prior.createdAt(), false));
            }
            rows.save("policy", policy.version(), policy);
        }
        @Override public void authorizeDepartment(Data operation, String department) {
            if (permissions.stream().filter(p -> p.operation().equals(operation.name())).noneMatch(p ->
                p.scope() == Scope.ALL || p.scope() == Scope.DEPT && actor.department().equals(department))) {
                throw Fault.forbidden(operation.name());
            }
        }

        @Override public List<Registration> waitlist(String offering) {
            if (!offering.equals(promotionOffering)) throw Fault.forbidden("PROMOTE_WAITLIST");
            return waitlistRows(offering);
        }
        private List<Registration> waitlistRows(String offering) {
            return rows.find("registration", Registration.class, "/offering", offering).stream()
                .filter(r -> r.decision().status() == Status.WAITLISTED).sorted(Comparator.comparingLong(Registration::order)).toList();
        }
        @Override public int waitlistPosition(Registration registration) {
            if (!authorized(registration.student(), STATUS)) throw Fault.forbidden(STATUS.name());
            List<Registration> queue = waitlistRows(registration.offering());
            for (int index = 0; index < queue.size(); index++) if (queue.get(index).id().equals(registration.id())) return index + 1;
            return 0;
        }
        @Override public StudentData promotionCandidate(Registration waiting) {
            if (!waitlist(waiting.offering()).contains(waiting)) throw Fault.forbidden("PROMOTE_WAITLIST");
            return studentData(rows.get("student", waiting.student(), Student.class));
        }

        @Override public boolean reserve(Offering expected) {
            if (!Objects.equals(expected.id(), promotionOffering) && authorizedReviews.isEmpty()
                    && authorizedStudents.values().stream().noneMatch(actions -> actions.contains(SUBMIT))) {
                throw Fault.forbidden("RESERVE_SEAT");
            }
            return new SeatLedger(rows).reserve(expected);
        }
        @Override public void release(Offering expected) {
            if (authorizedStudents.values().stream().noneMatch(actions -> actions.contains(WITHDRAW))) throw Fault.forbidden(WITHDRAW.name());
            new SeatLedger(rows).release(expected);
            promotionOffering = expected.id();
        }
        @Override public Offering updateCapacity(Offering item, int capacity) {
            Course course = rows.get("course", item.code(), Course.class);
            authorizeDepartment(MANAGE_CAPACITY, course.department());
            if (capacity < item.enrolled()) throw Fault.invalid("capacity", "Capacity must be at least current enrollment.");
            Offering updated = new Offering(item.id(), item.code(), item.term(), item.section(), item.instructor(),
                item.status(), item.waitlist(), item.slot(), capacity, item.enrolled());
            rows.save("offering", updated.id(), updated);
            if (updated.free() > item.free()) promotionOffering = updated.id();
            return updated;
        }

        @Override public Registration registration(String id, Data operation) {
            requirePermission(operation);
            Registration registration = rows.get("registration", id, Registration.class);
            if (registration == null) throw Fault.missing("registration");
            subject = registration.student();
            if (operation == CONSENT || operation == REVIEW) {
                if (!authorizedReviews.contains(id)) {
                    if (operation != REVIEW || !allowed(REVIEW, rows.get("student", subject, Student.class))) {
                        throw Fault.forbidden(operation.name());
                    }
                    authorizedReviews.add(id);
                }
            } else student(registration.student(), operation);
            return registration;
        }

        @Override public Registration saveRegistration(String id, String student, Offering offering,
                                                       Decision decision, Instant at, String fingerprint) {
            Registration previous = id == null ? null : rows.get("registration", id, Registration.class);
            if (previous != null && (!previous.student().equals(student) || !previous.offering().equals(offering.id()))) {
                throw Fault.forbidden("WRITE_REGISTRATION");
            }
            boolean allowed = decision.status() == Status.WITHDRAWN ? authorized(student, WITHDRAW)
                : authorized(student, SUBMIT) || id != null && authorizedReviews.contains(id)
                || previous != null && offering.id().equals(promotionOffering) && waitlist(offering.id()).contains(previous);
            if (!allowed) throw Fault.forbidden("WRITE_REGISTRATION");
            String key = id == null ? UUID.randomUUID().toString() : id;
            long order = previous == null || previous.decision().status() != Status.WAITLISTED && decision.status() == Status.WAITLISTED
                ? rows.nextOrder() : previous.order();
            Registration saved = new Registration(key, student, offering.term(), offering.id(),
                decision.identified(decision.decisionId(), key), at.toString(), order, fingerprint);
            rows.save("registration", key, saved);
            return saved;
        }

        @Override public void audit(String student, String action, String version, String outcome, List<String> reasons,
                                    Map<String, String> inputs, Instant at, Decision detail) {
            String id = detail == null ? UUID.randomUUID().toString() : detail.decisionId();
            Audit audit = new Audit(id, actor.id(), actor.role(), student, action, version, outcome, reasons, inputs, at.toString(), detail);
            rows.update("INSERT INTO " + rows.schema.table("audit") + " (" + rows.schema.id + ", " + rows.schema.document
                + ") VALUES (?, ?)", id, Json.write(audit));
        }
        @Override public List<Audit> auditLog(String student) {
            if (student != null && !student.isBlank()) student(student, AUDIT); else requirePermission(AUDIT);
            return rows.all("audit", Audit.class).stream()
                .filter(entry -> student == null || student.isBlank() || entry.student().equals(student))
                .filter(this::canSeeAudit).toList();
        }
        private boolean canSeeAudit(Audit audit) {
            if (audit.principal().equals(actor.id()) && audit.detail() == null) return true;
            if (permissions.stream().anyMatch(p -> p.operation().equals(AUDIT.name()) && p.scope() == Scope.ALL)) return true;
            Student student = rows.get("student", audit.student(), Student.class);
            return !audit.action().equals("DENIAL") && allowed(AUDIT, student);
        }
        @Override public Audit decision(String id) {
            requirePermission(AUDIT);
            Audit audit = rows.get("audit", id, Audit.class);
            if (audit == null || audit.detail() == null) throw Fault.missing("decision");
            subject = audit.student();
            if (!canSeeAudit(audit)) throw Fault.forbidden(AUDIT.name());
            return audit;
        }
        @Override public List<Notice> notices(String student) {
            if (!authorized(student, STATUS)) throw Fault.forbidden(STATUS.name());
            return rows.find("notice", Notice.class, "/student", student);
        }
        @Override public void notify(Registration registration, String message, Instant at) {
            String id = UUID.randomUUID().toString();
            try {
                Savepoint beforeNotice = rows.connection.setSavepoint();
                try {
                    rows.save("notice", id, new Notice(id, registration.student(), registration.id(),
                        registration.decision().status(), message, at.toString()));
                } catch (RuntimeException failure) {
                    rows.connection.rollback(beforeNotice);
                    System.getLogger(H2Repository.class.getName()).log(System.Logger.Level.WARNING, "Could not queue a notification.");
                }
            } catch (SQLException failure) {
                throw new IllegalStateException("Could not isolate notification writes", failure);
            }
        }
        @Override public void confirm(Confirmation confirmation) {
            if (!confirmation.principal().equals(actor.id())) throw Fault.forbidden("CONFIRM");
            rows.save("confirmation", confirmation.tokenHash(), confirmation);
        }
        @Override public Confirmation consume(String hash, String action, Instant now) {
            Confirmation record = rows.get("confirmation", hash, Confirmation.class);
            if (record == null || !record.principal().equals(actor.id()) || !record.action().equals(action)
                    || record.used() || !now.isBefore(Instant.parse(record.expiresAt()))) {
                throw Fault.conflict("Confirmation expired or was already used. Preview the action again.");
            }
            rows.save("confirmation", hash, new Confirmation(hash, record.principal(), record.student(), record.action(),
                record.request(), record.registration(), record.expiresAt(), true));
            return record;
        }

        @Override public List<Review> reviews() {
            requirePermission(actor.role() == Role.ADVISOR ? CONSENT : REVIEW);
            return rows.all("review", Review.class).stream().filter(this::canReview).toList();
        }
        @Override public Review review(String id) {
            requirePermission(actor.role() == Role.ADVISOR ? CONSENT : REVIEW);
            Review review = rows.get("review", id, Review.class);
            if (review == null) throw Fault.missing("review");
            subject = review.student();
            if (!canReview(review)) throw Fault.forbidden("REVIEW");
            authorizedReviews.add(review.registration());
            return review;
        }
        @Override public StudentData reviewCandidate(Registration registration) {
            if (!authorizedReviews.contains(registration.id())) throw Fault.forbidden("REVIEW");
            return studentData(rows.get("student", registration.student(), Student.class));
        }
        private boolean canReview(Review review) {
            if (actor.role() == Role.ADVISOR) return actor.id().equals(review.assignee());
            return allowed(REVIEW, rows.get("student", review.student(), Student.class));
        }
        @Override public void saveReview(Review review) {
            if (!authorizedReviews.contains(review.registration()) && !Objects.equals(promotionOffering, review.evidence().offeringId())
                    && !authorized(review.student(), SUBMIT) && !authorized(review.student(), WITHDRAW)
                    && !authorized(review.student(), REQUEST_OVERRIDE)) throw Fault.forbidden("WRITE_REVIEW");
            rows.save("review", review.id(), review);
        }
        @Override public List<Review> reviewsFor(Registration registration) {
            if (!authorizedReviews.contains(registration.id()) && !authorized(registration.student(), SUBMIT)
                    && !authorized(registration.student(), REQUEST_OVERRIDE) && !authorized(registration.student(), WITHDRAW)) {
                throw Fault.forbidden("READ_REVIEW");
            }
            return rows.find("review", Review.class, "/registration", registration.id());
        }
        @Override public List<Supervisor> supervisors() {
            requirePermission(MATCH_SUPERVISOR);
            return rows.all("professor", Supervisor.class);
        }
        @Override public List<SupervisorMatch> supervisorMatches(String student) {
            if (!authorized(student, MATCH_SUPERVISOR)) throw Fault.forbidden(MATCH_SUPERVISOR.name());
            return rows.find("supervision", SupervisorMatch.class, "/student", student);
        }
        @Override public void saveSupervisorMatch(SupervisorMatch match) {
            if (!authorized(match.student(), MATCH_SUPERVISOR)) throw Fault.forbidden(MATCH_SUPERVISOR.name());
            rows.save("supervision", match.id(), match);
        }
        @Override public Map<String, Object> attributes(Student student, Course course, Offering offering) {
            return rows.schema.attributes(Map.of("student", student, "course", course, "offering", offering));
        }
    }

    /** FR-SEAT-01/02/05. AF maps the constrained H2 row to a section's seat occupancy. */
    private record SeatLedger(Rows rows) {
        /** @param offering section being reserved
         * @return true if exactly one seat was reserved
         * @throws IllegalStateException if database access fails
         */
        boolean reserve(Offering offering) {
            assert checkRep(offering);
            int changed = rows.update("UPDATE " + rows.schema.table("offering") + " SET " + rows.schema.enrolled + "="
                + rows.schema.enrolled + "+1 WHERE " + rows.schema.id + "=? AND " + rows.schema.enrolled + "<" + rows.schema.capacity,
                offering.id());
            assert checkRep(rows.get("offering", offering.id(), Offering.class));
            return changed == 1;
        }
        /** @param offering section being released
         * @throws IllegalStateException if an occupied seat cannot be released
         */
        void release(Offering offering) {
            assert checkRep(offering);
            int changed = rows.update("UPDATE " + rows.schema.table("offering") + " SET " + rows.schema.enrolled + "="
                + rows.schema.enrolled + "-1 WHERE " + rows.schema.id + "=? AND " + rows.schema.enrolled + ">0", offering.id());
            if (changed != 1) throw new IllegalStateException("Seat ledger underflow");
            assert checkRep(rows.get("offering", offering.id(), Offering.class));
        }
        private boolean checkRep(Offering offering) {
            return offering != null && offering.enrolled() >= 0 && offering.enrolled() <= offering.capacity();
        }
    }

    private record Rows(Connection connection, Schema schema) {
        void save(String logical, String key, Object value) {
            if (schema.postgres) {
                boolean seats = value instanceof Offering;
                String sql = "INSERT INTO " + schema.table(logical) + " (" + schema.id + ", " + schema.document
                    + (seats ? ", " + schema.capacity + ", " + schema.enrolled + ") VALUES (?, ?, ?, ?)" : ") VALUES (?, ?)")
                    + " ON CONFLICT (" + schema.id + ") DO UPDATE SET " + schema.document + "=EXCLUDED." + schema.document
                    + (seats ? ", " + schema.capacity + "=EXCLUDED." + schema.capacity + ", " + schema.enrolled + "=EXCLUDED." + schema.enrolled : "");
                if (value instanceof Offering offering) update(sql, key, Json.write(value), offering.capacity(), offering.enrolled());
                else update(sql, key, Json.write(value));
                return;
            }
            String prefix = "MERGE INTO " + schema.table(logical) + " (" + schema.id + ", " + schema.document;
            if (value instanceof Offering offering) {
                update(prefix + ", " + schema.capacity + ", " + schema.enrolled + ") KEY(" + schema.id + ") VALUES (?, ?, ?, ?)",
                    key, Json.write(value), offering.capacity(), offering.enrolled());
            } else {
                update(prefix + ") KEY(" + schema.id + ") VALUES (?, ?)", key, Json.write(value));
            }
        }
        long nextOrder() {
            return all("registration", Registration.class).stream().mapToLong(Registration::order).max().orElse(0) + 1;
        }
        <T> T get(String logical, String key, Class<T> type) {
            return query(logical, type, " WHERE " + schema.id + "=?", ignored -> true, key).stream().findFirst().orElse(null);
        }
        <T> List<T> all(String logical, Class<T> type) {
            return query(logical, type, " ORDER BY " + (logical.equals("audit") ? schema.sequence : schema.id), ignored -> true);
        }
        <T> List<T> find(String logical, Class<T> type, String field, String value) {
            return query(logical, type, " ORDER BY " + schema.id, document ->
                Json.read(document, com.fasterxml.jackson.databind.JsonNode.class).at(field).asText().equals(value));
        }
        private <T> List<T> query(String logical, Class<T> type, String tail, java.util.function.Predicate<String> include, Object... arguments) {
            boolean offering = logical.equals("offering");
            String columns = schema.document + (offering ? ", " + schema.capacity + ", " + schema.enrolled : "");
            try (PreparedStatement statement = connection.prepareStatement("SELECT " + columns + " FROM " + schema.table(logical) + tail)) {
                bind(statement, arguments);
                try (ResultSet result = statement.executeQuery()) {
                    List<T> values = new ArrayList<>();
                    while (result.next()) {
                        String document = result.getString(1);
                        if (!include.test(document)) continue;
                        T value = Json.read(document, type);
                        if (value instanceof Offering item) value = type.cast(new Offering(item.id(), item.code(), item.term(),
                            item.section(), item.instructor(), item.status(), item.waitlist(), item.slot(), result.getInt(2), result.getInt(3)));
                        values.add(value);
                    }
                    return List.copyOf(values);
                }
            } catch (SQLException error) { throw new IllegalStateException("Repository read failed", error); }
        }
        int update(String sql, Object... arguments) {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                bind(statement, arguments);
                return statement.executeUpdate();
            } catch (SQLException error) { throw new IllegalStateException("Repository write failed", error); }
        }
        private void bind(PreparedStatement statement, Object[] arguments) throws SQLException {
            for (int i = 0; i < arguments.length; i++) statement.setObject(i + 1, arguments[i]);
        }
    }

    private static final class Schema {
        final String id, document, sequence, capacity, enrolled;
        final boolean postgres;
        private final Properties mapping;

        Schema(Properties mapping, boolean postgres) {
            this.mapping = mapping;
            this.postgres = postgres;
            id = identifier("column.id"); document = identifier("column.document"); sequence = identifier("column.sequence");
            capacity = identifier("column.offering.capacity"); enrolled = identifier("column.offering.enrolled");
        }
        String table(String name) { return identifier("table." + name); }
        private String identifier(String key) {
            String value = mapping.getProperty(key, "");
            if (!value.matches("[a-zA-Z][a-zA-Z0-9_]*")) throw new IllegalArgumentException("Invalid identifier mapping " + key);
            return value;
        }
        Map<String, Object> attributes(Map<String, Object> documents) {
            Map<String, com.fasterxml.jackson.databind.JsonNode> json = new HashMap<>();
            documents.forEach((name, doc) -> json.put(name, Json.node(doc)));
            Map<String, Object> properties = new HashMap<>();
            for (String key : mapping.stringPropertyNames()) {
                if (!key.startsWith("field.")) continue;
                String name = key.substring("field.".length());
                var root = json.get(name.substring(0, name.indexOf('.')));
                if (root == null) throw new IllegalArgumentException("Unknown schema document " + key);
                var node = root.at(mapping.getProperty(key));
                if (node.isNumber()) properties.put(name, node.doubleValue());
                else if (node.isTextual()) properties.put(name, node.textValue());
                else throw new IllegalStateException("Missing scalar attribute " + key);
            }
            return properties;
        }
    }
}
