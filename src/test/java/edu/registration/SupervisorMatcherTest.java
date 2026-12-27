package edu.registration;

import static edu.registration.Domain.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** Runs the real OpenRouter client against a local HTTP stand-in. No network or API key is needed. */
class SupervisorMatcherTest {
    private static final Instant NOW = Instant.parse("2026-12-03T12:00:00Z");
    private static final String TITLE = "Drone navigation in forests";
    private static final String DESCRIPTION = "Train a reinforcement learning policy in simulation and transfer it to a real drone.";
    private record Reply(int status, String body) {}

    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private volatile Function<Integer, Reply> replies = attempt -> answer("P007");
    private H2Repository.Opened opened;
    private RegistrationService service;
    private HttpServer openRouter;
    private ExecutorService workers;
    private SupervisorMatcher matcher;

    @BeforeEach void open() throws Exception {
        opened = H2Repository.open("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "", NOW, false);
        service = new RegistrationService(opened.repository(), Settings.load(), Clock.fixed(NOW, ZoneOffset.UTC));
        openRouter = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        workers = Executors.newCachedThreadPool();
        openRouter.setExecutor(workers);
        openRouter.createContext("/", exchange -> {
            requests.add(Json.MAPPER.readTree(exchange.getRequestBody().readAllBytes()));
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            Reply reply = replies.apply(requests.size());
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        openRouter.start();
        matcher = new SupervisorMatcher(service, OpenRouterAdvisor.configured(Map.of("OPENROUTER_API_KEY", "test-key",
            "OPENROUTER_MODEL", "test/model, test/backup", "OPENROUTER_TIMEOUT_SECONDS", "2", "OPENROUTER_URL", "http://127.0.0.1:" + openRouter.getAddress().getPort() + "/v1")));
    }

    @AfterEach void close() {
        openRouter.stop(0);
        workers.shutdownNow();
        opened.repository().close();
    }

    @Test void comparesEveryAvailableSupervisorAndStoresTheVerdict() {
        SupervisorMatch match = matcher.match(token("S001"), "  " + TITLE + " ", DESCRIPTION);
        assertEquals("Dr. Sofia Marinescu", match.supervisor().name());
        assertEquals(TITLE, match.title());
        assertEquals("P007", match.ranking().get(0).supervisorId());
        assertEquals(10, match.ranking().size());
        assertEquals("test/model-used", match.model());
        assertEquals(List.of(match), service.supervisorDesk(token("S001")).matches());
        assertTrue(service.supervisorDesk(token("S003")).matches().isEmpty());
        Audit entry = service.auditLog(token("S001"), null).stream().filter(item -> item.action().equals("SUPERVISOR_MATCH")).findFirst().orElseThrow();
        assertEquals("P007", entry.decision());
        assertFalse(Json.write(entry).contains(TITLE));
    }

    @Test void sendsOnlyTheThesisAndAvailableProfiles() {
        matcher.match(token("S001"), TITLE, DESCRIPTION);
        JsonNode request = requests.get(0);
        assertEquals("Bearer test-key", authorizations.get(0));
        assertEquals(List.of("test/model", "test/backup"), Json.MAPPER.convertValue(request.path("models"), List.class));
        assertTrue(request.at("/response_format/json_schema/strict").asBoolean());
        assertEquals("deny", request.at("/provider/data_collection").asText());
        JsonNode content = Json.read(request.at("/messages/1/content").asText(), JsonNode.class);
        assertEquals(Map.of("title", TITLE, "description", DESCRIPTION), Json.MAPPER.convertValue(content.path("thesis"), Map.class));
        Set<String> sent = new HashSet<>();
        content.path("supervisors").forEach(item -> sent.add(item.path("id").asText()));
        assertEquals(10, sent.size());
        assertFalse(sent.contains("P011"), "full");
        assertFalse(sent.contains("P012"), "not accepting");
        assertFalse(request.toString().contains("S001"));
        assertFalse(request.toString().contains("test-key"));
    }

    @Test void retriesAnUnusableAnswerOnceThenFails() {
        replies = attempt -> attempt == 1 ? new Reply(200, "{\"choices\":[{\"message\":{\"content\":\"not json\"}}]}") : answer("P007");
        assertEquals("P007", matcher.match(token("S001"), TITLE, DESCRIPTION).supervisor().id());
        assertEquals(2, requests.size());
        requests.clear();
        replies = attempt -> answer("P012");
        verifyFault("MATCHING_UNAVAILABLE", () -> matcher.match(token("S001"), TITLE, DESCRIPTION));
        assertEquals(2, requests.size());
        assertEquals(1, service.supervisorDesk(token("S001")).matches().size());
    }

    @Test void rejectsIncompleteOrInconsistentComparisons() {
        var two = service.supervisorDesk(token("S001")).supervisors().subList(0, 2);
        String a = two.get(0).id(), b = two.get(1).id();
        assertEquals(List.of(b, a), SupervisorMatcher.verified(advice(b, score(a, 70), score(b, 70)), two).assessments().stream()
            .map(SupervisorMatcher.Assessment::supervisorId).toList(), "a tie keeps the selected supervisor first");
        for (var bad : List.of(advice(a, score(a, 80)), advice(a, score(a, 60), score(b, 61)), advice(a, score(a, 101), score(b, 5)),
                advice(a, score(a, 80), score(b, -1)), advice(a, score(a, 80), score(a, 80), score(b, 5)), advice("P999", score(a, 80), score(b, 5)),
                advice(a, score(a, 80), score(b, 5), score("P999", 1)))) {
            assertThrows(SupervisorMatcher.UnusableAdvice.class, () -> SupervisorMatcher.verified(bad, two));
        }
    }

    @Test void reportsServiceFailuresWithoutRetryingOrLeakingDetails() {
        Map<Integer, String> expected = Map.of(401, "API key", 402, "credits", 403, "spending limit", 404, "OPENROUTER_MODEL", 429, "busy", 500, "could not be reached");
        expected.forEach((status, words) -> {
            requests.clear();
            replies = attempt -> new Reply(status, "{\"error\":{\"message\":\"upstream secret\"}}");
            Fault fault = verifyFault("MATCHING_UNAVAILABLE", () -> matcher.match(token("S001"), TITLE, DESCRIPTION));
            assertTrue(fault.getMessage().contains(words), fault.getMessage());
            assertFalse(fault.getMessage().contains("secret"));
            assertEquals(502, fault.http);
            assertEquals(1, requests.size());
        });
        for (String body : List.of("{\"error\":{\"code\":429,\"message\":\"x\"}}", "{\"choices\":[{\"finish_reason\":\"error\",\"error\":{\"code\":429}}]}")) {
            replies = attempt -> new Reply(200, body);
            assertTrue(verifyFault("MATCHING_UNAVAILABLE", () -> matcher.match(token("S001"), TITLE, DESCRIPTION)).getMessage().contains("busy"));
        }
    }

    @Test void validatesInputRoleAndConfigurationBeforeCallingTheModel() {
        verifyFault("INVALID_REQUEST", () -> matcher.match(token("S001"), null, DESCRIPTION));
        verifyFault("INVALID_REQUEST", () -> matcher.match(token("S001"), "x".repeat(201), DESCRIPTION));
        verifyFault("INVALID_REQUEST", () -> matcher.match(token("S001"), TITLE, "x".repeat(39)));
        verifyFault("INVALID_REQUEST", () -> matcher.match(token("S001"), TITLE, "x".repeat(4001)));
        verifyFault("FORBIDDEN", () -> matcher.match(token("A001"), TITLE, DESCRIPTION));
        verifyFault("UNAUTHENTICATED", () -> matcher.match("invalid", TITLE, DESCRIPTION));
        assertNull(OpenRouterAdvisor.configured(Map.of()));
        assertEquals(false, matcher.desk(token("S001")).get("mayRetainThesis"));
        assertTrue(OpenRouterAdvisor.configured(Map.of("OPENROUTER_API_KEY", "k", "OPENROUTER_DATA_COLLECTION", "allow")).mayRetainThesis());
        assertThrows(IllegalArgumentException.class, () -> OpenRouterAdvisor.configured(Map.of("OPENROUTER_API_KEY", "k", "OPENROUTER_DATA_COLLECTION", "yes")));
        var off = new SupervisorMatcher(service, null);
        assertEquals(false, off.desk(token("S001")).get("configured"));
        verifyFault("MATCHING_NOT_CONFIGURED", () -> off.match(token("S001"), TITLE, DESCRIPTION));
        assertThrows(IllegalArgumentException.class, () -> OpenRouterAdvisor.configured(Map.of("OPENROUTER_API_KEY", "k", "OPENROUTER_URL", "http://example.com/v1")));
        assertTrue(requests.isEmpty());
    }

    @Test void acceptsJsonInsideAMarkdownFence() {
        replies = attempt -> {
            JsonNode reply = Json.read(answer("P007").body(), JsonNode.class);
            var message = (com.fasterxml.jackson.databind.node.ObjectNode) reply.at("/choices/0/message");
            message.put("content", "```json\n" + message.path("content").asText() + "\n```");
            return new Reply(200, reply.toString());
        };
        assertEquals("P007", matcher.match(token("S001"), TITLE, DESCRIPTION).supervisor().id());
    }

    /** OpenRouter sends headers and keep-alive spaces while a model works, which defeats HttpRequest.timeout. */
    @Test void stopsWaitingWhenTheReplyNeverFinishes() throws Exception {
        try (var socket = new java.net.ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            workers.submit(() -> {
                var connection = socket.accept();
                var out = connection.getOutputStream();
                out.write("HTTP/1.1 200 OK\r\nContent-Length: 100000\r\n\r\n".getBytes(StandardCharsets.UTF_8));
                while (true) { out.write(' '); out.flush(); Thread.sleep(50); }
            });
            var slow = new SupervisorMatcher(service, OpenRouterAdvisor.configured(Map.of("OPENROUTER_API_KEY", "k",
                "OPENROUTER_TIMEOUT_SECONDS", "1", "OPENROUTER_URL", "http://127.0.0.1:" + socket.getLocalPort() + "/v1")));
            assertTimeoutPreemptively(Duration.ofSeconds(8), () -> assertTrue(
                verifyFault("MATCHING_UNAVAILABLE", () -> slow.match(token("S001"), TITLE, DESCRIPTION)).getMessage().contains("too long")));
        }
    }

    @Test void accountTokensAreStableOnlyWithASecret() {
        String token = Seed.accountToken("S001", "secret");
        assertEquals(token, Seed.accountToken("S001", "secret"));
        assertTrue(token.matches("[A-Za-z0-9_-]{43}"));
        assertNotEquals(token, Seed.accountToken("S002", "secret"));
        assertNotEquals(token, Seed.accountToken("S001", "other"));
        assertNotEquals(Seed.accountToken("S001", null), Seed.accountToken("S001", " "));
    }

    @Test void oneStudentCannotRunTwoMatchesAtOnce() throws Exception {
        var release = new CountDownLatch(1);
        replies = attempt -> {
            try { release.await(1500, TimeUnit.MILLISECONDS); } catch (InterruptedException error) { throw new IllegalStateException(error); }
            return answer("P007");
        };
        try {
            var first = workers.submit(() -> matcher.match(token("S001"), TITLE, DESCRIPTION));
            for (int wait = 0; requests.isEmpty() && wait < 500; wait++) Thread.sleep(10);
            verifyFault("CONFLICT", () -> matcher.match(token("S001"), TITLE, DESCRIPTION));
            release.countDown();
            assertEquals("P007", first.get(10, TimeUnit.SECONDS).supervisor().id());
        } finally { release.countDown(); }
    }

    @Test void readsSettingsFromAFileAndLetsTheEnvironmentWin(@TempDir Path folder) throws Exception {
        Path file = folder.resolve(".env");
        assertEquals(Map.of(), Settings.openRouter(Map.of("PATH", "x"), file));
        Files.writeString(file, "\uFEFFOPENROUTER_API_KEY=\"from=file\"\r\n# OPENROUTER_URL=x\r\nOPENROUTER_MODEL = a/b \r\nOTHER=1\r\n");
        assertEquals(Map.of("OPENROUTER_API_KEY", "from=file", "OPENROUTER_MODEL", "a/b"), Settings.openRouter(Map.of(), file));
        assertEquals("from-env", Settings.openRouter(Map.of("OPENROUTER_API_KEY", "from-env"), file).get("OPENROUTER_API_KEY"));
        assertEquals("from=file", Settings.openRouter(Map.of("OPENROUTER_API_KEY", " "), file).get("OPENROUTER_API_KEY"));
        Files.writeString(file, "OPENROUTER_API_KEY=\n");
        assertEquals(Map.of(), Settings.openRouter(Map.of(), file));
    }

    /** Scores the selected supervisor 90 and the other available ones 20. */
    private static Reply answer(String selected) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int number = 1; number <= 10; number++) {
            String id = "P%03d".formatted(number);
            items.add(Map.of("supervisorId", id, "score", id.equals(selected) ? 90 : 20, "reason", "Reason for " + id));
        }
        String content = Json.write(Map.of("assessments", items, "supervisorId", selected, "reasoning", "A clear overlap in robotics."));
        return new Reply(200, Json.write(Map.of("model", "test/model-used", "choices",
            List.of(Map.of("finish_reason", "stop", "message", Map.of("role", "assistant", "content", content))))));
    }
    private static SupervisorMatcher.Assessment score(String id, int score) { return new SupervisorMatcher.Assessment(id, score, "Reason"); }
    private static SupervisorMatcher.Advice advice(String selected, SupervisorMatcher.Assessment... items) {
        return new SupervisorMatcher.Advice("m", selected, "Because.", List.of(items));
    }
    private String token(String id) { return opened.newTokens().get(id); }
    private static Fault verifyFault(String code, org.junit.jupiter.api.function.Executable action) {
        Fault fault = assertThrows(Fault.class, action);
        assertEquals(code, fault.code);
        return fault;
    }
}
