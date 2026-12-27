package edu.registration;

import static edu.registration.Domain.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Same-origin browser application and opt-in sign-in for selected synthetic accounts. */
final class BrowserPortal {
    private record Asset(String file, String mime) {}
    private record Profile(String id, String name, String role, String detail) {}
    private static final List<Profile> DEMO_PROFILES = List.of(
        new Profile("S001", "Graduate student", "STUDENT", "Standard registration profile"),
        new Profile("S003", "Graduate student", "STUDENT", "Distributed Systems seat-race participant"),
        new Profile("S004", "Graduate student", "STUDENT", "Distributed Systems seat-race participant"),
        new Profile("S014", "Student with a hold", "STUDENT", "Eligibility and prerequisite blockers"),
        new Profile("A001", "Faculty advisor", "ADVISOR", "Computing advisees and consent tasks"),
        new Profile("A002", "Faculty advisor", "ADVISOR", "Data Science advisees and consent tasks"),
        new Profile("B001", "Branch officer", "BRANCH_OFFICER", "Registration exceptions and approvals"),
        new Profile("D001", "Department admin", "DEPT_ADMIN", "Computing policies and capacity"),
        new Profile("X001", "System admin", "SYS_ADMIN", "Cross-department policies and capacity"));
    private static final Map<String, Asset> FILES = Map.of(
        "/", new Asset("index.html", "text/html; charset=utf-8"),
        "/assets/workspace.css", new Asset("workspace.css", "text/css; charset=utf-8"),
        "/assets/workspace.js", new Asset("workspace.js", "text/javascript; charset=utf-8"),
        "/assets/views.js", new Asset("views.js", "text/javascript; charset=utf-8"),
        "/assets/icons.js", new Asset("icons.js", "text/javascript; charset=utf-8"),
        "/assets/campus.webp", new Asset("campus.webp", "image/webp"),
        "/assets/meridian.svg", new Asset("meridian.svg", "image/svg+xml"),
        "/assets/manrope.woff2", new Asset("manrope.woff2", "font/woff2"),
        "/assets/inter.woff2", new Asset("inter.woff2", "font/woff2"));
    private final Map<String, String> demoTokens;
    private final boolean hosted;

    /** @param hosted true to accept demo sign-in from the site's own HTTPS origin, not only from this machine */
    BrowserPortal(Path demoTokenFile, boolean hosted) throws IOException {
        this.hosted = hosted;
        if (demoTokenFile == null) {
            demoTokens = Map.of();
            return;
        }
        JsonNode source = Json.MAPPER.readTree(Files.readAllBytes(demoTokenFile));
        Map<String, String> tokens = new LinkedHashMap<>();
        for (Profile profile : DEMO_PROFILES) {
            String token = source.path(profile.id()).asText();
            if (token.matches("[A-Za-z0-9_-]{43}")) tokens.put(profile.id(), token);
        }
        if (tokens.isEmpty()) throw new IllegalStateException("No synthetic accounts are available for demo sign-in.");
        demoTokens = Map.copyOf(tokens);
    }

    boolean serveAsset(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        if (!(method.equals("GET") || method.equals("HEAD"))) return false;
        Asset asset = FILES.get(exchange.getRequestURI().getPath());
        if (asset == null) return false;
        try (InputStream stream = BrowserPortal.class.getResourceAsStream("/web/" + asset.file())) {
            if (stream == null) throw Fault.missing("asset");
            byte[] content = stream.readAllBytes();
            var headers = exchange.getResponseHeaders();
            headers.set("Content-Type", asset.mime());
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("Cache-Control", asset.file().equals("index.html") ? "no-store" : "public, max-age=300");
            headers.set("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self'; "
                + "object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'");
            headers.set("Content-Length", Integer.toString(content.length));
            exchange.sendResponseHeaders(200, method.equals("HEAD") ? -1 : content.length);
            if (!method.equals("HEAD")) exchange.getResponseBody().write(content);
            return true;
        }
    }

    Object config() {
        return Map.of("profiles", DEMO_PROFILES.stream().filter(profile -> demoTokens.containsKey(profile.id())).toList());
    }

    Map<String, String> signIn(HttpExchange exchange, String id, RegistrationService service) {
        if (demoTokens.isEmpty()) throw Fault.missing("route");
        String host = exchange.getRequestHeaders().getFirst("Host");
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        boolean local = host != null && host.matches("(?:127\\.0\\.0\\.1|localhost)(?::[0-9]{1,5})?") && ("http://" + host).equals(origin);
        if (!local && !(hosted && host != null && ("https://" + host).equals(origin))) {
            throw Fault.forbidden("LOCAL_DEMO_SIGN_IN");
        }
        String token = id == null ? null : demoTokens.get(id);
        if (token == null) throw Fault.missing("demo profile");
        service.authenticate(token);
        return Map.of("token", token);
    }
}
