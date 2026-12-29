package com.kvn.promptstore.setup;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the structure of a TOML file (Codex's settings): each table header and each key with its value, and where in the
 * text they are, so that {@link CodexConfig} can change one table without touching anything else. It does not write
 * TOML. What it can't read is rejected, never with any of the text: these files hold keys.
 */
final class Toml {

    /** The value of a number, boolean or date: the setup needs none of them. */
    static final Object OTHER = new Object();
    private static final int MAX_DEPTH = 100;
    private static final Pattern BARE_KEY = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Pattern SCALAR = Pattern.compile("true|false|[+-]?(?:inf|nan)"
            + "|\\d{4}-\\d\\d-\\d\\d(?:[Tt ]\\d\\d:\\d\\d(?::\\d\\d(?:\\.\\d+)?)?(?:[Zz]|[+-]\\d\\d:\\d\\d)?)?"
            + "|\\d\\d:\\d\\d(?::\\d\\d(?:\\.\\d+)?)?|0x[0-9A-Fa-f_]+|0o[0-7_]+|0b[01_]+"
            + "|[+-]?\\d[\\d_]*(?:\\.\\d[\\d_]*)?(?:[eE][+-]?\\d[\\d_]*)?");

    /**
     * A table header ({@code path} = the table's keys) or a key with its value ({@code path} = its table's keys and its
     * own; {@code table} = the header it stands under). {@code start} to {@code end} are its whole lines; a key's value
     * stands from {@code valueStart} to {@code valueEnd}. A string is a String, an array a List, an inline table a Map.
     */
    record Statement(List<String> table, List<String> path, Object value, boolean header, boolean array, int start,
            int end, int valueStart, int valueEnd) {
    }

    record Document(List<Statement> statements, boolean comments) {
    }

    private final String text;
    private int at;
    private int depth;
    private boolean comments;

    private Toml(String text) {
        this.text = text;
    }

    /** @throws IllegalArgumentException "not valid TOML" */
    static Document read(String text) {
        return new Toml(text).document();
    }

    private Document document() {
        List<Statement> statements = new ArrayList<>();
        List<String> table = List.of();
        if (text.startsWith("\uFEFF")) {
            at = 1;
        }
        while (at < text.length()) {
            int start = at;
            space();
            if (peek('[')) {
                boolean array = text.startsWith("[[", at);
                at += array ? 2 : 1;
                space();
                table = key();
                expect(array ? "]]" : "]");
                endOfLine();
                statements.add(new Statement(table, table, null, true, array, start, at, -1, -1));
            } else if (at < text.length() && !peek('#') && !peek('\n') && !peek('\r')) {
                List<String> path = Stream.concat(table.stream(), key().stream()).toList();
                expect("=");
                space();
                int valueStart = at;
                Object value = value();
                int valueEnd = at;
                endOfLine();
                statements.add(new Statement(table, path, value, false, false, start, at, valueStart, valueEnd));
            } else {
                endOfLine();
            }
        }
        return new Document(List.copyOf(statements), comments);
    }

    /** A dotted key, with the space after it. */
    private List<String> key() {
        List<String> parts = new ArrayList<>();
        while (true) {
            if (peek('"')) {
                parts.add(string('"'));
            } else if (peek('\'')) {
                parts.add(string('\''));
            } else {
                parts.add(match(BARE_KEY));
            }
            space();
            if (!peek('.')) {
                return List.copyOf(parts);
            }
            at++;
            space();
        }
    }

    private Object value() {
        if (text.startsWith("\"\"\"", at)) {
            return multiLine('"');
        }
        if (text.startsWith("'''", at)) {
            return multiLine('\'');
        }
        if (peek('"')) {
            return string('"');
        }
        if (peek('\'')) {
            return string('\'');
        }
        if (peek('[')) {
            return array();
        }
        if (peek('{')) {
            return inlineTable();
        }
        match(SCALAR);
        return OTHER;
    }

    private String string(char quote) {
        StringBuilder out = new StringBuilder();
        at++;
        while (true) {
            char c = next();
            if (c == quote) {
                return out.toString();
            }
            if (c == '\\' && quote == '"') {
                escape(out);
            } else {
                out.append(allowed(c));
            }
        }
    }

    private String multiLine(char quote) {
        StringBuilder out = new StringBuilder();
        at += 3;
        lineBreak(); // one right after the opening quotes is not part of the string
        while (true) {
            char c = next();
            if (c == quote) {
                int quotes = 1;
                while (peek(quote)) {
                    at++;
                    quotes++;
                }
                if (quotes > 5) {
                    throw invalid();
                }
                // three close the string; one or two before them are part of it
                out.repeat(quote, quotes >= 3 ? quotes - 3 : quotes);
                if (quotes >= 3) {
                    return out.toString();
                }
            } else if (c == '\\' && quote == '"') {
                if (endsLine()) { // a backslash at the end of a line takes the break and the space after it away
                    do {
                        space();
                    } while (lineBreak());
                } else {
                    escape(out);
                }
            } else if (c == '\n' || c == '\r' && peek('\n')) {
                out.append(c);
            } else {
                out.append(allowed(c));
            }
        }
    }

    private boolean endsLine() {
        int from = at;
        space();
        boolean ends = peek('\n') || text.startsWith("\r\n", at);
        at = from;
        return ends;
    }

    private void escape(StringBuilder out) {
        char c = next();
        switch (c) {
            case 'b' -> out.append('\b');
            case 't' -> out.append('\t');
            case 'n' -> out.append('\n');
            case 'f' -> out.append('\f');
            case 'r' -> out.append('\r');
            case 'e' -> out.append('\u001B');
            case '"', '\\' -> out.append(c);
            case 'x' -> unicode(out, 2);
            case 'u' -> unicode(out, 4);
            case 'U' -> unicode(out, 8);
            default -> throw invalid();
        }
    }

    private void unicode(StringBuilder out, int digits) {
        try {
            out.appendCodePoint(Integer.parseInt(text, at, at + digits, 16));
        } catch (IllegalArgumentException | IndexOutOfBoundsException e) {
            throw invalid();
        }
        at += digits;
    }

    private List<Object> array() {
        List<Object> values = new ArrayList<>();
        deeper();
        at++;
        while (true) {
            blank();
            if (peek(']')) {
                break;
            }
            values.add(value());
            blank();
            if (!peek(',')) {
                break;
            }
            at++;
        }
        expect("]");
        depth--;
        return values;
    }

    private Map<String, Object> inlineTable() {
        Map<String, Object> table = new LinkedHashMap<>();
        deeper();
        at++;
        space();
        while (!peek('}')) {
            List<String> path = key();
            expect("=");
            space();
            put(table, path, value());
            space();
            if (!peek(',')) {
                break;
            }
            at++;
            space();
        }
        expect("}");
        depth--;
        return table;
    }

    @SuppressWarnings("unchecked")
    private void put(Map<String, Object> table, List<String> path, Object value) {
        for (String part : path.subList(0, path.size() - 1)) {
            if (!(table.computeIfAbsent(part, p -> new LinkedHashMap<String, Object>()) instanceof Map<?, ?> inner)) {
                throw invalid();
            }
            table = (Map<String, Object>) inner;
        }
        if (table.put(path.getLast(), value) != null) {
            throw invalid();
        }
    }

    private void deeper() {
        if (++depth > MAX_DEPTH) {
            throw invalid();
        }
    }

    private void space() {
        while (peek(' ') || peek('\t')) {
            at++;
        }
    }

    /** Space, line breaks and comments: what may stand between the values of an array. */
    private void blank() {
        do {
            space();
            comment();
        } while (lineBreak());
    }

    private void comment() {
        if (peek('#')) {
            comments = true;
            while (at < text.length() && !peek('\n') && !text.startsWith("\r\n", at)) {
                allowed(text.charAt(at++));
            }
        }
    }

    private boolean lineBreak() {
        if (peek('\n')) {
            at++;
            return true;
        }
        if (text.startsWith("\r\n", at)) {
            at += 2;
            return true;
        }
        return false;
    }

    private void endOfLine() {
        space();
        comment();
        if (at < text.length() && !lineBreak()) {
            throw invalid();
        }
    }

    private boolean peek(char c) {
        return at < text.length() && text.charAt(at) == c;
    }

    private char next() {
        if (at >= text.length()) {
            throw invalid();
        }
        return text.charAt(at++);
    }

    private void expect(String token) {
        if (!text.startsWith(token, at)) {
            throw invalid();
        }
        at += token.length();
    }

    private String match(Pattern pattern) {
        Matcher matcher = pattern.matcher(text).region(at, text.length());
        if (!matcher.lookingAt()) {
            throw invalid();
        }
        at = matcher.end();
        return matcher.group();
    }

    /** A character a string or a comment may hold: no control character but the tab. */
    private static char allowed(char c) {
        if (c < 0x20 && c != '\t' || c == 0x7F) {
            throw invalid();
        }
        return c;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("not valid TOML");
    }
}
