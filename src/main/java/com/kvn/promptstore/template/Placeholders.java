package com.kvn.promptstore.template;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The {@code {{field}}} placeholders of a prompt template: the parts that change each time it is used. A field name is
 * 1-40 letters, digits, spaces, hyphens or underscores; its spellings ({@code {{Target language}}},
 * {@code {{target-language}}}) are one field. Braces that belong to code are left alone: {@code ${{ x }}} (GitHub
 * Actions), {@code {{{x}}}}, {@code {{user.name}}} and anything spanning lines. app.js has the same rules
 * (templateFields, fillTemplate).
 */
public final class Placeholders {

    public static final int MAX_LABEL = 40;

    private static final Pattern PLACEHOLDER = Pattern.compile(
            "(?<![${])\\{\\{[ \\t]*([\\p{L}\\p{M}\\p{N}_ -]{1," + MAX_LABEL + "}?)[ \\t]*}}(?!})");
    private static final Pattern NOT_NAME = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");

    /** A field: {@code id} names it (the MCP argument name, the key of a value); {@code label} is its first spelling. */
    public record Field(String id, String label) {
    }

    private Placeholders() {
    }

    /** The fields in the order they are first used. */
    public static List<Field> fields(String body) {
        if (body == null) {
            return List.of();
        }
        Map<String, Field> fields = new LinkedHashMap<>();
        Matcher m = PLACEHOLDER.matcher(body);
        while (m.find()) {
            String label = m.group(1).strip();
            String id = id(label);
            if (!id.isEmpty()) {
                fields.putIfAbsent(id, new Field(id, label));
            }
        }
        return new ArrayList<>(fields.values());
    }

    /**
     * The template with each field replaced by its value (keyed by field id), exactly as typed. A field without a value,
     * or with an empty one, keeps its placeholder; the text around the fields is untouched.
     */
    public static String fill(String body, Map<String, String> values) {
        Matcher m = PLACEHOLDER.matcher(body);
        StringBuilder out = new StringBuilder(body.length());
        int last = 0;
        while (m.find()) {
            String value = values.get(id(m.group(1).strip()));
            if (value != null && !value.isEmpty()) {
                out.append(body, last, m.start()).append(value);
                last = m.end();
            }
        }
        return out.append(body, last, body.length()).toString();
    }

    /** "Target language" -> "target_language": lowercase, anything but letters and digits becomes one underscore. */
    static String id(String label) {
        String id = NOT_NAME.matcher(label.toLowerCase(Locale.ROOT)).replaceAll("_");
        int start = 0;
        int end = id.length();
        while (start < end && id.charAt(start) == '_') {
            start++;
        }
        while (end > start && id.charAt(end - 1) == '_') {
            end--;
        }
        return id.substring(start, end);
    }
}
