package edu.registration;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

final class Json {
    static final ObjectMapper MAPPER = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    static String write(Object value) {
        try { return MAPPER.writeValueAsString(value); }
        catch (JsonProcessingException error) { throw new IllegalStateException("JSON encoding failed", error); }
    }

    static <T> T read(String value, Class<T> type) {
        try { return MAPPER.readValue(value, type); }
        catch (JsonProcessingException error) { throw new IllegalArgumentException("Invalid JSON", error); }
    }

    static JsonNode node(Object value) { return MAPPER.valueToTree(value); }
}
