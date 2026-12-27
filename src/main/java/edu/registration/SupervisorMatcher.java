package edu.registration;

import static edu.registration.Domain.*;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Matches a master's thesis proposal with one available supervisor.
 *
 * <p>A language model does the comparison, but its answer is only a proposal: this class accepts it when it scores every
 * available supervisor exactly once and selects a top-scoring one. The model is called outside any database transaction.
 */
final class SupervisorMatcher {
    static final int MAX_TITLE = 200, MIN_DESCRIPTION = 40, MAX_DESCRIPTION = 4000;
    private static final int MAX_CONCURRENT = 8;
    private final RegistrationService service;
    private final Advisor advisor;
    private final Set<String> running = ConcurrentHashMap.newKeySet();

    record Thesis(String title, String description) {}
    record Assessment(String supervisorId, int score, String reason) {}
    record Advice(String model, String supervisorId, String reasoning, List<Assessment> assessments) {
        Advice { assessments = List.copyOf(assessments); }
    }

    /** Compares a thesis with the supplied supervisors. */
    @FunctionalInterface interface Advisor {
        /** @throws UnusableAdvice if the answer cannot be read, {@link Fault} if the service refuses the request */
        Advice compare(Thesis thesis, List<Supervisor> supervisors);
        /** @return true if providers may store the thesis or train on it, which students must be told */
        default boolean mayRetainThesis() { return false; }
    }

    /** The model replied, but not with a complete and consistent comparison. */
    static final class UnusableAdvice extends RuntimeException {
        private static final long serialVersionUID = 1L;
        UnusableAdvice(String message) { super(message); }
    }

    /** @param advisor comparison service, or {@code null} when no API key is configured */
    SupervisorMatcher(RegistrationService service, Advisor advisor) {
        this.service = service;
        this.advisor = advisor;
    }

    /** @return all supervisors, the caller's earlier matches, and whether matching is configured */
    Map<String, Object> desk(String token) {
        SupervisorDesk desk = service.supervisorDesk(token);
        return Map.of("configured", advisor != null, "mayRetainThesis", advisor != null && advisor.mayRetainThesis(), "supervisors", desk.supervisors(), "matches", desk.matches());
    }

    /**
     * Compares the thesis with every available supervisor and stores the verdict.
     *
     * @throws Fault for invalid input, a caller who is not a student, a missing API key, or an unavailable language service
     */
    SupervisorMatch match(String token, String title, String description) {
        Thesis thesis = new Thesis(bounded("title", title, 5, MAX_TITLE),
            bounded("description", description, MIN_DESCRIPTION, MAX_DESCRIPTION));
        List<Supervisor> available = service.supervisorDesk(token).supervisors().stream().filter(Supervisor::available).toList();
        if (advisor == null) {
            throw new Fault("MATCHING_NOT_CONFIGURED", 503, "Supervisor matching needs an OpenRouter API key. Ask the administrator to set OPENROUTER_API_KEY.", "");
        }
        if (available.isEmpty()) throw Fault.conflict("No supervisor is accepting thesis students right now.");
        if (running.size() >= MAX_CONCURRENT) throw new Fault("BUSY", 503, "Supervisor matching is busy. Try again in a minute.", "");
        if (!running.add(token)) throw Fault.conflict("Your previous match is still running. Wait for it to finish.");
        try {
            return service.saveSupervisorMatch(token, thesis, advise(thesis, available), available);
        } finally { running.remove(token); }
    }

    private Advice advise(Thesis thesis, List<Supervisor> available) {
        for (int attempt = 1; ; attempt++) {
            try { return verified(advisor.compare(thesis, available), available); }
            catch (UnusableAdvice bad) {
                System.getLogger(SupervisorMatcher.class.getName()).log(System.Logger.Level.WARNING,
                    "Supervisor match attempt " + attempt + " was unusable: " + bad.getMessage());
                if (attempt == 2) throw new Fault("MATCHING_UNAVAILABLE", 502, "The AI service returned an incomplete comparison. Try again.", "");
            }
        }
    }

    /** Ensures: assessments cover {@code available} exactly once, best first, starting with the selected supervisor. */
    static Advice verified(Advice advice, List<Supervisor> available) {
        Map<String, Assessment> byId = new HashMap<>();
        for (Assessment item : advice.assessments()) {
            if (item.score() < 0 || item.score() > 100) throw new UnusableAdvice("score out of range");
            if (item.reason().isBlank()) throw new UnusableAdvice("missing reason");
            if (byId.put(item.supervisorId(), item) != null) throw new UnusableAdvice("supervisor scored twice");
        }
        if (!byId.keySet().equals(available.stream().map(Supervisor::id).collect(java.util.stream.Collectors.toSet()))) {
            throw new UnusableAdvice("assessments do not match the available supervisors");
        }
        Assessment selected = byId.get(advice.supervisorId());
        if (selected == null) throw new UnusableAdvice("selected supervisor is not available");
        if (byId.values().stream().anyMatch(item -> item.score() > selected.score())) throw new UnusableAdvice("selected supervisor is not the best scored");
        if (advice.reasoning().isBlank()) throw new UnusableAdvice("missing reasoning");
        List<Assessment> ranking = byId.values().stream().sorted(Comparator.comparing((Assessment item) -> item != selected)
            .thenComparing(Comparator.comparingInt(Assessment::score).reversed()).thenComparing(Assessment::supervisorId)).toList();
        return new Advice(advice.model(), advice.supervisorId(), advice.reasoning().strip(), ranking);
    }

    private static String bounded(String field, String value, int min, int max) {
        String text = value == null ? "" : value.strip();
        if (text.length() < min || text.length() > max) {
            throw Fault.invalid(field, "Enter a thesis " + field + " of " + min + " to " + "%,d".formatted(max) + " characters.");
        }
        return text;
    }
}
