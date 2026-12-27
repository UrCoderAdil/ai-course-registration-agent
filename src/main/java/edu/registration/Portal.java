package edu.registration;

import static edu.registration.Domain.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Local REST portal for the synthetic Phase A demonstration. */
public final class Portal {
    private static final int MAX_BODY = 65_536;
    private static final System.Logger LOG = System.getLogger(Portal.class.getName());
    private final RegistrationService service;
    private final AgentController agent;
    private final SupervisorMatcher supervisors;
    private final BrowserPortal browser;

    private Portal(RegistrationService service, AgentController agent, SupervisorMatcher supervisors, BrowserPortal browser) {
        this.service = service;
        this.agent = agent;
        this.supervisors = supervisors;
        this.browser = browser;
    }

    /**
     * Bootstrap the local database, then run the loopback REST service or reseed and exit.
     * @param args zero arguments or the single option --reseed or --demo
     * @throws IOException if the service cannot bind or the demo credentials cannot be written
     */
    public static void main(String[] args) throws IOException {
        if (args.length > 1 || args.length == 1 && !Set.of("--reseed", "--demo").contains(args[0])) {
            throw new IllegalArgumentException("Usage: java -jar registration-agent-1.0.0.jar [--demo | --reseed]");
        }
        boolean reseed = args.length == 1 && args[0].equals("--reseed");
        boolean demo = args.length == 1 && args[0].equals("--demo");
        var environment = System.getenv();
        Clock clock = Clock.systemUTC();
        Settings settings = Settings.load();
        var model = AgentController.configuredModel(environment);
        var advisor = OpenRouterAdvisor.configured(Settings.openRouter(environment, Path.of(".env")));
        Path data = Path.of(environment.getOrDefault("REGISTRATION_DATA", "data")).toAbsolutePath().normalize();
        Files.createDirectories(data);
        int port = Integer.parseInt(environment.getOrDefault("REGISTRATION_PORT", environment.getOrDefault("PORT", "8080")));
        // Hosting platforms terminate HTTPS and forward to the container, so only then listen beyond this machine.
        boolean hosted = Boolean.parseBoolean(environment.get("REGISTRATION_PUBLIC"));
        String shared = environment.get("DATABASE_URL");
        String resetHours = environment.get("REGISTRATION_RESET_HOURS");
        var opened = PostgresPool.handles(shared) ? H2Repository.openShared(shared, environment.get("REGISTRATION_TOKEN_SECRET"), clock.instant(),
            resetHours == null ? null : Duration.ofHours(Long.parseLong(resetHours))) : H2Repository.open("jdbc:h2:file:" + data.resolve("registration").toString().replace('\\', '/'),
            environment.getOrDefault("REGISTRATION_DB_ADMIN", "sa"), environment.getOrDefault("REGISTRATION_DB_PASSWORD", ""),
            clock.instant(), reseed);
        try {
            if (!opened.newTokens().isEmpty()) {
                Path keys = data.resolve("demo-tokens.json");
                Path temporary = Files.createTempFile(data, "demo-tokens-", ".tmp");
                try {
                    if (Files.getFileStore(temporary).supportsFileAttributeView("posix")) {
                        Files.setPosixFilePermissions(temporary, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                    }
                    Files.writeString(temporary, Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(opened.newTokens()));
                    try { Files.move(temporary, keys, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                    catch (AtomicMoveNotSupportedException ignored) { Files.move(temporary, keys, StandardCopyOption.REPLACE_EXISTING); }
                } finally { Files.deleteIfExists(temporary); }
                System.out.println("Generated local demo tokens in " + keys);
            }
            if (reseed) {
                opened.repository().close();
                return;
            }
            var service = new RegistrationService(opened.repository(), settings, clock);
            var portal = new Portal(service, new AgentController(service, model), new SupervisorMatcher(service, advisor),
                new BrowserPortal(demo ? data.resolve("demo-tokens.json") : null, hosted));
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName(hosted ? "0.0.0.0" : "127.0.0.1"), port), 128);
            var workers = new ThreadPoolExecutor(24, 24, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(256), new ThreadPoolExecutor.CallerRunsPolicy());
            server.setExecutor(workers);
            server.createContext("/", portal::handle);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                server.stop(1);
                workers.shutdown();
                try {
                    if (!workers.awaitTermination(5, TimeUnit.SECONDS)) workers.shutdownNow();
                } catch (InterruptedException error) {
                    workers.shutdownNow();
                    Thread.currentThread().interrupt();
                } finally { opened.repository().close(); }
            }, "registration-shutdown"));
            server.start();
            if (advisor == null) System.out.println("Supervisor matching is off. Set OPENROUTER_API_KEY to turn it on.");
            System.out.println("Meridian workspace listening on http://" + (hosted ? "0.0.0.0:" : "127.0.0.1:") + server.getAddress().getPort());
        } catch (IOException | RuntimeException error) {
            opened.repository().close();
            throw error;
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            if (browser.serveAsset(exchange)) return;
            send(exchange, 200, route(exchange));
        } catch (RuleEngine.InvalidPolicy error) {
            send(exchange, 400, Map.of("code", "INVALID_REQUEST", "field", "source", "message", error.getMessage(),
                "diagnostics", error.diagnostics));
        } catch (Fault fault) {
            send(exchange, fault.http, Map.of("code", fault.code, "field", fault.field, "message", fault.getMessage()));
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.ERROR, "Registration operation failed.", failure);
            send(exchange, 500, Map.of("code", "INTERNAL", "message", "The registration tool could not complete this request."));
        } finally { exchange.close(); }
    }

    private Object route(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String key = method + " " + path;
        if (key.equals("GET /health")) return Map.of("status", "ok");
        if (key.equals("GET /app-config")) return browser.config();
        if (key.equals("POST /demo/session")) return browser.signIn(exchange, text(body(exchange), "profile"), service);
        if (!path.startsWith("/api/")) throw Fault.missing("route");
        String token = bearer(exchange);
        if (token == null) throw Fault.unauthenticated();
        if (method.equals("POST")) service.authenticate(token);
        Map<String, String> query = query(exchange);
        JsonNode body = method.equals("POST") ? body(exchange) : Json.node(Map.of());
        String term = query.getOrDefault("term", Seed.TERM);
        String student = query.get("student");
        return switch (key) {
            case "GET /api/session" -> service.whoami(token);
            case "GET /api/terms" -> service.terms(token);
            case "GET /api/courses" -> service.search(token, term, filters(query, 20));
            case "GET /api/catalog" -> service.catalog(token, term, filters(query, 12), Optional.ofNullable(number(query, "offset", 0, 10_000)).orElse(0));
            case "GET /api/offerings" -> service.lookupOfferings(token, term, query.get("ids"));
            case "GET /api/recommend" -> service.recommend(token, student, term, filters(query, 5), Set.of());
            case "GET /api/status" -> service.status(token, student, term);
            case "GET /api/transcript" -> service.transcript(token, student);
            case "GET /api/audit" -> service.auditLog(token, student);
            case "GET /api/explain" -> service.explain(token, query.get("decision"), query.get("registration"));
            case "GET /api/rules" -> service.policies(token, query.get("department"));
            case "GET /api/reviews" -> service.reviews(token);
            case "POST /api/agent/resolve" -> agent.resolve(token, defaultTerm(body), text(body, "text"));
            case "GET /api/supervisors" -> supervisors.desk(token);
            case "POST /api/supervisors/match" -> supervisors.match(token, text(body, "title"), text(body, "description"));
            case "POST /api/check" -> service.check(token, text(body, "student"), request(body));
            case "POST /api/registration/preview" -> service.previewSubmit(token, text(body, "student"), request(body));
            case "POST /api/registration/confirm" -> service.submit(token, explicitConfirmation(body));
            case "POST /api/withdrawal/preview" -> service.previewWithdraw(token, text(body, "registration"));
            case "POST /api/withdrawal/confirm" -> service.withdraw(token, explicitConfirmation(body));
            case "POST /api/overrides" -> service.requestOverride(token, text(body, "registration"), text(body, "justification"));
            case "POST /api/overrides/approve" -> service.override(token, text(body, "registration"), text(body, "justification"));
            case "POST /api/reviews/resolve" -> service.resolveReview(token, text(body, "review"), bool(body, "approve", true), text(body, "justification"));
            case "POST /api/rules" -> service.activate(token, text(body, "department"), text(body, "source"));
            case "POST /api/capacity" -> service.capacity(token, text(body, "offering"), integer(body, "capacity"));
            default -> throw Fault.missing("route");
        };
    }

    private static Request request(JsonNode body) {
        JsonNode offerings = body.path("offerings");
        if (!offerings.isArray()) throw Fault.invalid("offerings", "Enter a list of course codes or section IDs.");
        List<String> selected = new ArrayList<>();
        for (JsonNode item : offerings) {
            if (!item.isTextual()) throw Fault.invalid("offerings", "Each course or section must be a string.");
            selected.add(item.asText());
        }
        return new Request(defaultTerm(body), selected, bool(body, "allOrNone", false));
    }

    private static String explicitConfirmation(JsonNode body) {
        if (!bool(body, "confirmed", true)) throw Fault.invalid("confirmed", "Review the summary and explicitly confirm the action.");
        return text(body, "confirmationToken");
    }

    private static String defaultTerm(JsonNode body) {
        return body.has("term") ? text(body, "term") : Seed.TERM;
    }

    private static String text(JsonNode body, String field) {
        JsonNode value = body.path(field);
        if (value.isMissingNode()) return null;
        if (!value.isTextual()) throw Fault.invalid(field, "Enter a text value.");
        return value.asText();
    }

    private static boolean bool(JsonNode body, String field, boolean required) {
        JsonNode value = body.path(field);
        if (!required && value.isMissingNode()) return false;
        if (!value.isBoolean()) throw Fault.invalid(field, "Enter true or false.");
        return value.asBoolean();
    }

    private static int integer(JsonNode body, String field) {
        JsonNode value = body.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) throw Fault.invalid(field, "Enter a whole number.");
        return value.asInt();
    }

    private static SearchFilter filters(Map<String, String> query, int defaultLimit) {
        Integer count = number(query, "limit", 1, 20);
        String day = query.getOrDefault("day", "").toUpperCase(Locale.ROOT);
        if (!day.isEmpty() && !Set.of("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN").contains(day)) {
            throw Fault.invalid("day", "Enter a three-letter weekday such as MON.");
        }
        Integer after = number(query, "after", 0, 1440), before = number(query, "before", 0, 1440);
        if (after != null && before != null && after > before) throw Fault.invalid("before", "The end must follow the start.");
        String weak = query.getOrDefault("includeWeak", "false");
        if (!Set.of("true", "false").contains(weak)) throw Fault.invalid("includeWeak", "Enter true or false.");
        return new SearchFilter(query.getOrDefault("q", ""), number(query, "credits", 1, 30), day, after, before,
            query.getOrDefault("instructor", ""), query.getOrDefault("department", ""), count == null ? defaultLimit : count, Boolean.parseBoolean(weak));
    }

    private static Integer number(Map<String, String> query, String field, int min, int max) {
        try {
            if (!query.containsKey(field)) return null;
            int value = Integer.parseInt(query.get(field));
            if (value < min || value > max) throw new NumberFormatException();
            return value;
        } catch (NumberFormatException error) { throw Fault.invalid(field, "Enter a whole number from " + min + " to " + max + "."); }
    }

    private static String bearer(HttpExchange exchange) {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) return null;
        String token = authorization.substring(7).strip();
        return token.matches("[A-Za-z0-9_-]{43}") ? token : null;
    }

    private static Map<String, String> query(HttpExchange exchange) {
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null || raw.isEmpty()) return Map.of();
        if (raw.length() > 2048) throw Fault.invalid("query", "The query is too long.");
        Map<String, String> values = new HashMap<>();
        try {
            for (String pair : raw.split("&")) {
                String[] parts = pair.split("=", 2);
                String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
                String value = parts.length == 1 ? "" : URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
                if (values.putIfAbsent(key, value) != null) throw Fault.invalid("query", "Each query parameter may appear once.");
            }
        } catch (IllegalArgumentException error) { throw Fault.invalid("query", "The query contains invalid URL encoding."); }
        return values;
    }

    private static JsonNode body(HttpExchange exchange) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            throw new Fault("INVALID_REQUEST", 415, "Use application/json.", "Content-Type");
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        if (bytes.length > MAX_BODY) throw new Fault("INVALID_REQUEST", 413, "The request body is too large.", "body");
        try {
            JsonNode json = Json.MAPPER.readTree(bytes);
            if (json == null || !json.isObject()) throw Fault.invalid("body", "Enter a JSON object.");
            return json;
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) { throw Fault.invalid("body", "The request must contain valid JSON."); }
    }

    private static void send(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] bytes = Json.MAPPER.writeValueAsBytes(value);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
