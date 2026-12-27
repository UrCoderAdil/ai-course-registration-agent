package edu.registration;

import static edu.registration.Domain.*;
import static edu.registration.Repository.Data.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Synthetic, reproducible course and student fixtures with fresh random bearer tokens. */
final class Seed {
    static final String TERM = "DEMO";
    static final Policy BASELINE = new Policy("default-v1", "*", defaultRules(), "BOOTSTRAP", "", true);
    private static final SecureRandom RANDOM = new SecureRandom();
    @FunctionalInterface interface Writer { void save(String logical, String key, Object value); }

    /** @return the DSL source of the live enrollment-stream policy executed by {@code AgentRuntime} */
    static String streamRules() { return resource("/stream.rules"); }

    private static String resource(String name) {
        try (InputStream source = Seed.class.getResourceAsStream(name)) {
            if (source == null) throw new IllegalStateException("Missing " + name);
            return new String(source.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) { throw new IllegalStateException("Cannot read " + name, error); }
    }

    static String defaultRules() {
        try (InputStream source = Seed.class.getResourceAsStream("/default.rules")) {
            if (source == null) throw new IllegalStateException("Missing default.rules");
            return new String(source.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) { throw new IllegalStateException("Cannot read default rules", error); }
    }

    static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static Map<String, String> populate(Writer rows, Instant now) {
        return populate(rows, now, System.getenv("REGISTRATION_TOKEN_SECRET"));
    }
    static Map<String, String> populate(Writer rows, Instant now, String secret) {
        Map<String, String> tokens = new LinkedHashMap<>();
        for (int number = 1; number <= 110; number++) {
            String id = "S%03d".formatted(number);
            String dept = number == 20 ? "DATA" : "CS";
            actor(rows, secret, tokens, id, Role.STUDENT, dept);
            Map<String, Double> transcript = switch (number) {
                case 5 -> Map.of("DS501", 3.7, "CS510", 3.0);
                case 14 -> Map.of("CS501", 3.7);
                case 15 -> Map.of();
                case 1 -> Map.of("CS501", 3.7, "CS510", 3.7);
                default -> Map.of("CS501", 3.7, "CS510", 3.0);
            };
            Student student = new Student(id, dept, "MS-" + dept, number == 19 ? "LATE" : "STANDARD",
                number == 20 ? "A002" : "A001", number == 1 ? 3.4 : number == 2 ? 2.49 : number == 3 ? 2.50
                : number == 4 ? 2.51 : 2.8 + (number % 11) / 10.0, number == 15 ? 0 : 12 + number % 13,
                500, 3, transcript, number == 15 ? Set.of() : number % 2 == 0 ? Set.of("systems", "data")
                : Set.of("ai", "data", "research"), number == 14 ? Set.of("FEE") : Set.of());
            rows.save("student", id, student);
        }
        actor(rows, secret, tokens, "B001", Role.BRANCH_OFFICER, "CS");
        actor(rows, secret, tokens, "A001", Role.ADVISOR, "CS");
        actor(rows, secret, tokens, "A002", Role.ADVISOR, "DATA");
        actor(rows, secret, tokens, "D001", Role.DEPT_ADMIN, "CS");
        actor(rows, secret, tokens, "X001", Role.SYS_ADMIN, "OPS");

        permission(rows, Role.STUDENT, Scope.SELF, READ_ELIGIBILITY, SUBMIT, RECOMMEND, STATUS, TRANSCRIPT, WITHDRAW, REQUEST_OVERRIDE, AUDIT);
        permission(rows, Role.BRANCH_OFFICER, Scope.ALL, READ_ELIGIBILITY, SUBMIT, RECOMMEND, STATUS, TRANSCRIPT, WITHDRAW, REVIEW, AUDIT);
        permission(rows, Role.ADVISOR, Scope.ADVISEES, READ_ELIGIBILITY, RECOMMEND, STATUS, TRANSCRIPT, CONSENT, AUDIT);
        permission(rows, Role.DEPT_ADMIN, Scope.DEPT, READ_ELIGIBILITY, RECOMMEND, STATUS, TRANSCRIPT, REVIEW, MANAGE_CAPACITY, MANAGE_RULES, AUDIT);
        permission(rows, Role.SYS_ADMIN, Scope.ALL, MANAGE_CAPACITY, MANAGE_RULES, AUDIT);
        for (Role role : Role.values()) permission(rows, role, Scope.ALL, SEARCH);

        Term term = new Term(TERM, "Current demo term", now.plus(40, ChronoUnit.DAYS).toString(), now.plus(60, ChronoUnit.DAYS).toString(),
            Map.of("STANDARD", window(now, -10, 30), "LATE", window(now, 10, 30)));
        Term next = new Term("NEXT", "Next demo term", now.plus(190, ChronoUnit.DAYS).toString(), now.plus(210, ChronoUnit.DAYS).toString(),
            Map.of("*", window(now, 130, 190)));
        rows.save("term", term.id(), term);
        rows.save("term", next.id(), next);
        rows.save("policy", BASELINE.version(), BASELINE);

        add(rows, course("CS501", "Graduate Computing Foundations", "CORE", "systems", null, Set.of("DS501"), Set.of(), false),
            24, 10, "MON", 540, 600);
        rows.save("offering", "CS501-NEXT-A", offering("CS501", "NEXT", 24, 0, true, "MON", 540, 600, "A001"));
        add(rows, course("DS501", "Data Computing Foundations", "CORE", "systems", null, Set.of("CS501"), Set.of(), false),
            22, 6, "WED", 620, 680);
        add(rows, course("CS510", "Advanced Algorithms", "CORE", "systems", req("CS501", 2.7), Set.of(), Set.of(), false),
            24, 12, "WED", 540, 600);
        rows.save("offering", "CS510-NEXT-A", offering("CS510", "NEXT", 24, 0, true, "WED", 540, 600, "A001"));
        add(rows, course("CS520", "Research Methods", "CORE", "research", null, Set.of(), Set.of(), false),
            25, 5, "MON", 480, 540);
        add(rows, course("CS521", "Graduate Seminar", "CORE", "research", null, Set.of(), Set.of(), false),
            25, 5, "TUE", 480, 540);
        add(rows, course("CS522", "Empirical Methods", "CORE", "research", null, Set.of(), Set.of(), false),
            25, 4, "THU", 480, 540);
        baseline(rows, "S001", "CS520", 1, now);
        baseline(rows, "S001", "CS521", 2, now);
        for (String student : List.of("S002", "S006")) {
            int offset = student.equals("S002") ? 3 : 6;
            baseline(rows, student, "CS520", offset, now);
            baseline(rows, student, "CS521", offset + 1, now);
            baseline(rows, student, "CS522", offset + 2, now);
        }
        add(rows, course("CS530", "Distributed Systems", "ELECTIVE", "systems", req("CS501", 2.7), Set.of(), Set.of(), false),
            24, 23, "MON", 600, 680);
        add(rows, course("CS531", "Cloud Computing", "ELECTIVE", "systems", req("CS510", 2.7), Set.of(), Set.of(), false),
            12, 12, "MON", 630, 710);
        add(rows, course("CS532", "Dependable Systems", "ELECTIVE", "systems", req("CS531", 2.7), Set.of(), Set.of(), false),
            15, 14, "TUE", 600, 680);
        add(rows, course("CS533", "Systems Verification", "ELECTIVE", "systems", req("CS532", 3.0), Set.of(), Set.of(), false),
            20, 3, "TUE", 680, 760);
        add(rows, course("CS540", "Applied Statistics", "ELECTIVE", "data", null, Set.of(), Set.of(), false),
            24, 15, "WED", 720, 800);
        add(rows, course("CS545", "Machine Learning", "ELECTIVE", "ai",
            new Any(List.of(req("CS501", 3.0), req("CS540", 3.3))), Set.of(), Set.of(), false),
            20, 17, "TUE", 600, 680);
        add(rows, course("CS546", "Machine Learning Systems", "ELECTIVE", "ai", req("CS545", 3.0), Set.of(), Set.of(), false),
            20, 12, "TUE", 720, 800);
        add(rows, course("CS550", "Advanced Databases", "ELECTIVE", "data", req("CS501", 2.7), Set.of(), Set.of(), false),
            24, 12, "THU", 600, 680);
        add(rows, course("CS555", "Data Visualization", "ELECTIVE", "data", null, Set.of(), Set.of(), false),
            18, 8, "FRI", 600, 680);
        add(rows, course("CS560", "Advanced Artificial Intelligence", "ELECTIVE", "ai",
            new All(List.of(req("CS501", 3.0), req("CS510", 3.0))), Set.of(), Set.of(), false),
            25, 13, "WED", 600, 680);
        add(rows, course("CS561", "Natural Language Processing", "ELECTIVE", "ai", req("CS501", 3.0), Set.of(), Set.of(), false),
            25, 12, "THU", 720, 800);
        add(rows, course("CS570", "Computing Studio", "ELECTIVE", "systems", null, Set.of(), Set.of("CS571"), false),
            20, 6, "TUE", 780, 860);
        add(rows, course("CS571", "Computing Studio Lab", "ELECTIVE", "systems", null, Set.of(), Set.of("CS570"), false),
            20, 6, "FRI", 720, 800);
        add(rows, course("CS580", "Privacy Engineering", "ELECTIVE", "systems", null, Set.of(), Set.of(), false),
            18, 8, "FRI", 810, 890);
        add(rows, course("CS582", "Independent Reading", "ELECTIVE", "research", null, Set.of(), Set.of(), true),
            12, 4, "MON", 840, 920);
        add(rows, course("CS590", "Cyclic Topics A", "ELECTIVE", "research", req("CS591", 3.0), Set.of(), Set.of(), false),
            8, 2, "MON", 720, 800);
        add(rows, course("CS591", "Cyclic Topics B", "ELECTIVE", "research", req("CS590", 3.0), Set.of(), Set.of(), false),
            8, 2, "FRI", 480, 560);
        add(rows, course("CS599", "Master's Thesis", "THESIS", "research", null, Set.of(), Set.of(), true),
            25, 10, "FRI", 900, 980);
        add(rows, course("DS560", "Statistical Learning", "ELECTIVE", "data", req("CS540", 3.0), Set.of(), Set.of(), false),
            22, 8, "MON", 800, 880);
        add(rows, course("DS575", "Data Ethics", "ELECTIVE", "data", null, Set.of(), Set.of(), false),
            18, 7, "THU", 810, 890);
        add(rows, new Course("CS450", "Undergraduate Systems", "CS", "ELECTIVE", 450, 3, true,
            "Systems for undergraduate programs.", Set.of("systems"), Set.of("BS-CS"), false, null, Set.of(), Set.of(), false),
            18, 7, "FRI", 540, 600);
        add(rows, new Course("CS598", "Archived Topics", "CS", "ELECTIVE", 500, 3, false,
            "Archived offering.", Set.of("systems"), Set.of("MS-CS"), true, null, Set.of(), Set.of(), false),
            18, 7, "THU", 840, 910);
        return tokens;
    }

    /** Loads the supervisor directory and lets students use it. REGISTRATION_SUPERVISORS can name a replacement JSON file. */
    static void supervisors(Writer rows) {
        String override = System.getenv("REGISTRATION_SUPERVISORS");
        List<Supervisor> directory;
        try {
            directory = List.of(Json.read(override == null || override.isBlank() ? resource("/supervisors.json")
                : java.nio.file.Files.readString(java.nio.file.Path.of(override)), Supervisor[].class));
        } catch (IOException | IllegalArgumentException error) { throw new IllegalStateException("Cannot read the supervisor directory", error); }
        if (directory.stream().map(Supervisor::id).distinct().count() != directory.size()) {
            throw new IllegalStateException("Supervisor IDs must be unique");
        }
        for (Supervisor supervisor : directory) rows.save("professor", supervisor.id(), supervisor);
        permission(rows, Role.STUDENT, Scope.SELF, MATCH_SUPERVISOR);
    }

    static Offering offering(String code, String term, int capacity, int enrolled, boolean waitlist, String day, int start, int end, String instructor) {
        return new Offering(code + "-" + term + "-A", code, term, "A", instructor, "ACTIVE", waitlist, new Slot(Set.of(day), start, end),
            capacity, enrolled);
    }

    private static void add(Writer rows, Course course, int capacity, int enrolled, String day, int start, int end) {
        rows.save("course", course.code(), course);
        Offering offering = offering(course.code(), TERM, capacity, enrolled, !course.code().equals("CS531"), day, start, end,
            course.department().equals("CS") ? "A001" : "A002");
        rows.save("offering", offering.id(), offering);
    }

    private static Course course(String code, String title, String type, String tag, Prerequisite prerequisite, Set<String> equivalents,
                                 Set<String> corequisites, boolean consent) {
        String department = code.startsWith("DS") ? "DATA" : "CS";
        Set<String> programs = department.equals("CS") ? Set.of("MS-CS") : Set.of("MS-DATA");
        return new Course(code, title, department, type, 500, 3, true, title + " for graduate students.", Set.of(tag),
            programs, type.equals("ELECTIVE"), prerequisite, equivalents, corequisites, consent);
    }

    private static Required req(String code, double minimum) { return new Required(code, minimum); }
    private static Window window(Instant now, int opens, int closes) {
        return new Window(now.plus(opens, ChronoUnit.DAYS).toString(), now.plus(closes, ChronoUnit.DAYS).toString());
    }
    private static void baseline(Writer rows, String student, String code, long order, Instant now) {
        String id = student + "-" + code;
        String offering = code + "-DEMO-A";
        var decision = new Decision(offering, code, Status.APPROVED, List.of(), List.of(), List.of(), BASELINE.version(), "", id);
        rows.save("registration", id, new Registration(id, student, TERM, offering, decision, now.toString(), order, "seed"));
    }
    /** With a secret, the same account always gets the same token, so sessions survive a restart that rebuilds the database. */
    static String accountToken(String id, String secret) {
        if (secret == null || secret.isBlank()) return token();
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(id.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException error) { throw new IllegalStateException(error); }
    }
    private static void actor(Writer rows, String secret, Map<String, String> tokens, String id, Role role, String department) {
        String token = accountToken(id, secret);
        tokens.put(id, token);
        String hash = H2Repository.digest(token);
        rows.save("actor", hash, new Actor(id, role, department, hash));
    }
    private static void permission(Writer rows, Role role, Scope scope, Repository.Data... operations) {
        for (var operation : operations) rows.save("permission", role + "_" + operation, new Permission(role, operation.name(), scope));
    }
}
