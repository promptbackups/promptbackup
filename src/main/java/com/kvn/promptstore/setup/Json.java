package com.kvn.promptstore.setup;

import java.io.Serial;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Settings files of other tools as plain maps and lists, written back the way Node's {@code JSON.stringify(value,
 * null, 2)} does (so a file the Node installer wrote before does not change), numbers kept as written.
 */
final class Json {

    private static final JsonMapper STRICT = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private static final JsonMapper LENIENT = STRICT.rebuild()
            .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS, JsonReadFeature.ALLOW_TRAILING_COMMA).build();

    private Json() {
    }

    /**
     * The parsed value; {@link Unwritable} when only a comment-tolerant parser can read it (JSONC). Never with the
     * parser's own words: they quote the text, which can hold keys, and this goes into the setup's log.
     */
    static Object parse(String text) {
        try {
            return read(STRICT, text);
        } catch (IllegalArgumentException strict) {
            read(LENIENT, text); // says why when this can't read it either
            throw new Unwritable();
        }
    }

    /** The parsed value of a file that is only read, so comments and trailing commas are fine. */
    static Object parseWithComments(String text) {
        return read(LENIENT, text.startsWith("\uFEFF") ? text.substring(1) : text);
    }

    private static Object read(JsonMapper mapper, String text) {
        try {
            return mapper.readValue(text, Object.class);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("not valid JSON");
        } catch (NumberFormatException e) { // a number no BigDecimal can hold: the message quotes it
            throw new IllegalArgumentException("not JSON the setup can read");
        }
    }

    /** The file has comments or trailing commas: it can be read but rewriting it would drop them. */
    static final class Unwritable extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        Unwritable() {
            super("the file has comments or trailing commas", null, false, false);
        }
    }

    static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out, "");
        return out.append('\n').toString();
    }

    private static void write(Object value, StringBuilder out, String indent) {
        String inner = indent + "  ";
        if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                out.append("{}");
                return;
            }
            out.append("{\n");
            int i = 0;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.append(inner).append(string(String.valueOf(e.getKey()))).append(": ");
                write(e.getValue(), out, inner);
                out.append(++i < map.size() ? ",\n" : "\n");
            }
            out.append(indent).append('}');
        } else if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                out.append("[]");
                return;
            }
            out.append("[\n");
            for (int i = 0; i < list.size(); i++) {
                out.append(inner);
                write(list.get(i), out, inner);
                out.append(i + 1 < list.size() ? ",\n" : "\n");
            }
            out.append(indent).append(']');
        } else if (value instanceof String s) {
            out.append(string(s));
        } else if (value instanceof BigDecimal d) {
            out.append(d.toString());
        } else {
            out.append(value); // null, Boolean, Integer, Long, BigInteger
        }
    }

    private static String string(String s) {
        return STRICT.writeValueAsString(s);
    }
}
