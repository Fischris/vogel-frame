package dev.fischmann.vogelframe.service;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class RemoteConfigParser {
    private static final Set<String> ALLOWED_KEYS = Set.of(
            "refresh-interval-minutes",
            "speed-queue.enabled",
            "speed-queue.interval-minutes",
            "quiet-hours.enabled",
            "quiet-hours.start",
            "quiet-hours.end",
            "selection.new-images-first",
            "selection.recency.enabled",
            "selection.recency.recent-pool-size",
            "selection.recency.recent-weight-percent",
            "processing.s-curve-strength",
            "processing.color-boost",
            "processing.autocontrast-cutoff",
            "processing.sharpness",
            "processing.dither-strength"
    );

    public record Entry(int line, String key, String value, String originalLine) {
    }

    public record Warning(int line, String key, String originalLine, String inputValue, String reason) {
    }

    public record Result(List<Entry> entries, List<Warning> warnings) {
    }

    public Result parse(String text) {
        Map<String, Entry> entries = new LinkedHashMap<>();
        List<Warning> warnings = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();
        String normalized = text.startsWith("\uFEFF") ? text.substring(1) : text;
        String[] lines = normalized.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            String originalLine = lines[i];
            String line = originalLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int comment = line.indexOf('#');
            if (comment >= 0) {
                line = line.substring(0, comment).trim();
            }
            if (line.isEmpty()) {
                continue;
            }
            int equals = line.indexOf('=');
            if (equals < 1) {
                String key = firstToken(line);
                String value = equals < 0 ? "" : unquote(line.substring(equals + 1).trim());
                warnings.add(new Warning(i + 1, key, originalLine, value,
                        "Das Format muss „schlüssel = wert“ sein."));
                continue;
            }
            String key = line.substring(0, equals).trim();
            String value = unquote(line.substring(equals + 1).trim());
            if (!ALLOWED_KEYS.contains(key)) {
                warnings.add(new Warning(i + 1, key, originalLine, value,
                        "Dieser Schlüssel ist unbekannt oder darf nicht über die Remote-Datei geändert werden."));
                continue;
            }
            if (!seenKeys.add(key)) {
                entries.remove(key);
                warnings.add(new Warning(i + 1, key, originalLine, value,
                        "Diese Einstellung ist mehrfach angegeben. Jede Einstellung darf nur einmal vorkommen; "
                                + "der Anwendungsstandard wird verwendet."));
                continue;
            }
            if (value.isEmpty()) {
                warnings.add(new Warning(i + 1, key, originalLine, value,
                        "Für diese Einstellung fehlt ein Wert."));
                continue;
            }
            entries.put(key, new Entry(i + 1, key, value, originalLine));
        }
        return new Result(List.copyOf(entries.values()), List.copyOf(warnings));
    }

    private static String firstToken(String line) {
        String[] parts = line.split("\\s+", 2);
        return parts[0];
    }

    private static String unquote(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1).trim();
            }
        }
        return value;
    }
}
