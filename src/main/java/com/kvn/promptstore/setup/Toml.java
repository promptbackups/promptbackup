package com.kvn.promptstore.setup;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the structure of a TOML file (Codex's settings): each table header and each key with its value, and where in the
 * text they are, so that {@link CodexConfig} can change one table without touching anything else. It does not write
 * TOML. What it can't read, and what Codex would refuse (something defined twice, a date that is none), is rejected,
 * never with any of the text: these files hold keys. Inline tables may run over lines, as in TOML 1.1, which Codex
 * reads.
 */
final class Toml {

    /** The value of a number, boolean or date: the setup needs none of them. */
    static final Object OTHER = new Object();
    private static final int MAX_DEPTH = 100;
    private static final Pattern BARE_KEY = Pattern.compile("[A-Za-z0-9_-]+");
    /** An hour and minute, with seconds and their fraction or without. */
    private static final String TIME = "(?:[01]\\d|2[0-3]):[0-5]\\d(?::(?:[0-5]\\d|60)(?:\\.\\d+)?)?";
    /**
     * A number, boolean, date or time; group 1 is a date, which still has to be one the calendar has. No group in it
     * repeats: Java's engine goes a call deeper each time one does, and a long number would overflow the stack. So a
     * number's underscores are checked apart ({@link #underscoresBetweenDigits}).
     */
    private static final Pattern SCALAR = Pattern.compile("true|false|[+-]?(?:inf|nan)"
            + "|(\\d{4}-\\d\\d-\\d\\d)(?:[Tt ]" + TIME + "(?:[Zz]|[+-](?:[01]\\d|2[0-3]):[0-5]\\d)?)?"
            + "|" + TIME
            + "|0x[0-9A-Fa-f][0-9A-Fa-f_]*|0o[0-7][0-7_]*|0b[01][01_]*"
            + "|[+-]?(?:0|[1-9][\\d_]*)(?:\\.\\d[\\d_]*)?(?:[eE][+-]?\\d[\\d_]*)?");

    private enum Kind {
        /** Given with "=": nothing can be added to it. */
        VALUE,
        /** A table only named on the way to one below it. */
        ABOVE,
        /** A table with its own {@code [header]}. */
        HEADER,
        /** A table made by a dotted key: only keys of the table it was made in add to it. */
        DOTTED,
        /** A list of tables, {@code [[header]]}. */
        LIST
    }

    /** What a name stands for, so that a second definition of it is seen. */
    private static final class Name {
        private Kind kind;
        private final Map<String, Name> names = new HashMap<>();
        /** Of a list of tables: the one being written. */
        private Name last;

        private Name(Kind kind) {
            this.kind = kind;
        }
    }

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
        Name root = new Name(Kind.HEADER);
        Name current = root;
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
                current = declare(root, table, array);
                statements.add(new Statement(table, table, null, true, array, start, at, -1, -1));
            } else if (at < text.length() && !peek('#') && !peek('\n') && !peek('\r')) {
                List<String> key = key();
                List<String> path = Stream.concat(table.stream(), key.stream()).toList();
                expect("=");
                space();
                int valueStart = at;
                Object value = value();
                int valueEnd = at;
                endOfLine();
                define(current, key);
                statements.add(new Statement(table, path, value, false, false, start, at, valueStart, valueEnd));
            } else {
                endOfLine();
            }
        }
        return new Document(List.copyOf(statements), comments);
    }

    /** The table a header starts: each is declared once, a list's {@code [[header]]} again for its next table. */
    private static Name declare(Name root, List<String> path, boolean list) {
        Name table = root;
        for (String part : path.subList(0, path.size() - 1)) {
            Name next = table.names.computeIfAbsent(part, p -> new Name(Kind.ABOVE));
            if (next.kind == Kind.VALUE) {
                throw invalid();
            }
            table = next.kind == Kind.LIST ? next.last : next;
        }
        Name there = table.names.computeIfAbsent(path.getLast(), p -> new Name(list ? Kind.LIST : Kind.ABOVE));
        if (there.kind != (list ? Kind.LIST : Kind.ABOVE)) {
            throw invalid();
        }
        if (list) {
            there.last = new Name(Kind.HEADER);
            return there.last;
        }
        there.kind = Kind.HEADER;
        return there;
    }

    /** A key of {@code table}: the tables a dotted one names must be its own to add to, and its last part new. */
    private static void define(Name table, List<String> key) {
        for (String part : key.subList(0, key.size() - 1)) {
            Name next = table.names.computeIfAbsent(part, p -> new Name(Kind.DOTTED));
            if (next.kind == Kind.ABOVE) {
                next.kind = Kind.DOTTED;
            }
            if (next.kind != Kind.DOTTED) {
                throw invalid();
            }
            table = next;
        }
        if (table.names.putIfAbsent(key.getLast(), new Name(Kind.VALUE)) != null) {
            throw invalid();
        }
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
                parts.add(match(BARE_KEY).group());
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
        Matcher scalar = match(SCALAR);
        String date = scalar.group(1);
        if (!underscoresBetweenDigits(scalar.group())) {
            throw invalid();
        }
        if (date != null) {
            try {
                LocalDate.parse(date);
            } catch (DateTimeParseException e) {
                throw invalid();
            }
        }
        return OTHER;
    }

    /** Whether every underscore of a number stands between two of its digits. */
    private static boolean underscoresBetweenDigits(String number) {
        int radix = number.startsWith("0x") ? 16 : 10;
        for (int i = number.indexOf('_'); i >= 0; i = number.indexOf('_', i + 1)) {
            // no scalar starts with one
            if (i + 1 == number.length() || Character.digit(number.charAt(i - 1), radix) < 0
                    || Character.digit(number.charAt(i + 1), radix) < 0) {
                return false;
            }
        }
        return true;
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
        if (at + digits > text.length() || !text.substring(at, at + digits).chars().allMatch(HexFormat::isHexDigit)) {
            throw invalid();
        }
        long code = Long.parseLong(text, at, at + digits, 16);
        if (code > Character.MAX_CODE_POINT || code >= Character.MIN_SURROGATE && code <= Character.MAX_SURROGATE) {
            throw invalid();
        }
        out.appendCodePoint((int) code);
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
        Name names = new Name(Kind.HEADER);
        deeper();
        at++;
        blank();
        while (!peek('}')) {
            List<String> path = key();
            expect("=");
            space();
            Object value = value();
            define(names, path);
            put(table, path, value);
            blank();
            if (!peek(',')) {
                break;
            }
            at++;
            blank();
        }
        expect("}");
        depth--;
        return table;
    }

    /** {@code path} has passed {@link #define}, so each part before its last is a table of dotted keys. */
    @SuppressWarnings("unchecked")
    private static void put(Map<String, Object> table, List<String> path, Object value) {
        for (String part : path.subList(0, path.size() - 1)) {
            table = (Map<String, Object>) table.computeIfAbsent(part, p -> new LinkedHashMap<String, Object>());
        }
        table.put(path.getLast(), value);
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

    private Matcher match(Pattern pattern) {
        Matcher matcher = pattern.matcher(text).region(at, text.length());
        if (!matcher.lookingAt()) {
            throw invalid();
        }
        at = matcher.end();
        return matcher;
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
