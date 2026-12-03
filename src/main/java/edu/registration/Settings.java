package edu.registration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

final class Settings {
    final List<Double> weights;
    final double strong;
    final double good;
    final double fair;
    final double boostCap;
    final double lowSeats;
    final Map<String, Object> policy;

    Settings(Properties values) {
        weights = java.util.Arrays.stream(values.getProperty("score.weights").split(","))
            .map(String::trim).map(Double::parseDouble).toList();
        if (weights.size() != 6 || weights.stream().anyMatch(weight -> !Double.isFinite(weight) || weight < 0)
                || Math.abs(weights.stream().mapToDouble(Double::doubleValue).sum() - 1) > 1e-9) {
            throw new IllegalArgumentException("score.weights must contain six nonnegative weights totaling 1");
        }
        strong = unit(number(values, "score.strong"));
        good = unit(number(values, "score.good"));
        fair = unit(number(values, "score.fair"));
        if (!(fair > 0 && fair < good && good < strong)) throw new IllegalArgumentException("Invalid score bands");
        boostCap = unit(number(values, "score.boostCap"));
        lowSeats = unit(number(values, "score.lowSeats"));
        Map<String, Object> thresholds = new LinkedHashMap<>();
        for (String key : List.of("maxCredits", "minCredits", "lowCgpa", "lowCgpaMaxCredits", "thesisCredits", "thesisCgpa")) {
            double value = number(values, "policy." + key);
            if (value < 0) throw new IllegalArgumentException("Negative policy threshold: " + key);
            thresholds.put("policy." + key, value);
        }
        if ((double) thresholds.get("policy.maxCredits") <= 0
                || (double) thresholds.get("policy.minCredits") > (double) thresholds.get("policy.maxCredits")) {
            throw new IllegalArgumentException("Invalid credit thresholds");
        }
        String repeatGrade = values.getProperty("policy.repeatGrade");
        if (!Prerequisites.GRADES.containsKey(repeatGrade)) throw new IllegalArgumentException("Unknown repeat grade");
        thresholds.put("policy.repeatGrade", repeatGrade);
        policy = Map.copyOf(thresholds);
    }

    static Settings load() { return new Settings(properties("settings.properties", "REGISTRATION_SETTINGS")); }

    static Properties properties(String resource, String environment) {
        Properties values = new Properties();
        try (InputStream source = Settings.class.getResourceAsStream("/" + resource)) {
            if (source == null) throw new IllegalStateException("Missing resource " + resource);
            values.load(source);
            String override = System.getenv(environment);
            if (override != null && !override.isBlank()) {
                try (InputStream custom = Files.newInputStream(Path.of(override))) { values.load(custom); }
            }
            return values;
        } catch (IOException error) {
            throw new IllegalStateException("Could not read " + resource, error);
        }
    }

    static double unit(double value) {
        if (!Double.isFinite(value) || value < 0 || value > 1) throw new IllegalArgumentException("Expected a value from 0 to 1");
        return value;
    }

    private static double number(Properties values, String key) {
        double value = Double.parseDouble(values.getProperty(key));
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Invalid value for " + key);
        return value;
    }
}
