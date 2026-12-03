package edu.registration;

import static edu.registration.Domain.*;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** FR-REQ-02. Text resolution returns candidates; the caller must select exact section IDs for write previews. */
final class CourseLanguage {
    private static final Pattern SPLIT = Pattern.compile("(?i)\\s+(?:and|plus|as well as)\\s+|[,;\\n]");
    private static final Pattern PREFIX = Pattern.compile("(?i)^(?:hello[,.! ]+|please +|i (?:would like(?: to (?:take|register for|enroll in))?|want(?: to (?:take|register for|enroll in))?) +|(?:register for|enroll in|take|find|search for|show me|check) +)+");
    private static final Pattern SUFFIX = Pattern.compile("(?i)\\s+(?:(?:this|next|in the) +(?:fall|spring|summer|term|semester)|please)[.!? ]*$");

    static List<Resolution> resolve(String input, List<String> proposed, List<Listing> offerings) {
        List<String> phrases = proposed.isEmpty() ? Arrays.stream(SPLIT.split(input)).map(String::strip)
            .map(text -> PREFIX.matcher(text).replaceFirst("")).map(text -> SUFFIX.matcher(text).replaceFirst(""))
            .filter(text -> !text.isBlank()).limit(20).toList() : proposed;
        if (phrases.isEmpty()) return List.of(new Resolution(input, "NO_MATCH", List.of()));
        return phrases.stream().map(phrase -> resolveOne(phrase, offerings)).toList();
    }

    private static Resolution resolveOne(String phrase, List<Listing> offerings) {
        String query = normalized(phrase);
        if (query.isBlank()) return new Resolution(phrase, "NO_MATCH", List.of());
        List<Listing> exact = offerings.stream().filter(item -> query.equals(normalized(item.title()))
            || query.equals(normalized(item.offering().code())) || query.equals(normalized(item.offering().id()))).toList();
        if (!exact.isEmpty()) return new Resolution(phrase, exact.size() == 1 ? "MATCH" : "CONFIRM_SELECTION", exact);
        String topic = query.replaceFirst(" (?:courses|classes|electives)$", "");
        List<Listing> contains = offerings.stream().filter(item -> normalized(item.title()).contains(topic)
            || item.tags().stream().map(CourseLanguage::normalized).anyMatch(topic::equals)).limit(5).toList();
        if (!contains.isEmpty()) return new Resolution(phrase, "CONFIRM_SELECTION", contains);

        var similar = offerings.stream().map(item -> new Candidate(item,
                Math.min(distance(query, normalized(item.title())), distance(query, normalized(item.offering().code())))))
            .filter(item -> item.edits() <= Math.max(1, Math.min(3, query.length() / 5)))
            .sorted(Comparator.comparingInt(Candidate::edits).thenComparing(candidate -> candidate.item().offering().id()))
            .limit(4).map(Candidate::item).toList();
        return new Resolution(phrase, similar.isEmpty() ? "NO_MATCH" : "CONFIRM_SELECTION", similar);
    }

    static String normalized(String value) {
        String decomposed = Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFKD);
        return decomposed.replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").strip();
    }

    private static int distance(String left, String right) {
        int[] row = new int[right.length() + 1];
        for (int index = 0; index < row.length; index++) row[index] = index;
        for (int i = 1; i <= left.length(); i++) {
            int diagonal = row[0];
            row[0] = i;
            for (int j = 1; j <= right.length(); j++) {
                int up = row[j];
                row[j] = Math.min(Math.min(up + 1, row[j - 1] + 1), diagonal + (left.charAt(i - 1) == right.charAt(j - 1) ? 0 : 1));
                diagonal = up;
            }
        }
        return row[right.length()];
    }

    private record Candidate(Listing item, int edits) {}
}
