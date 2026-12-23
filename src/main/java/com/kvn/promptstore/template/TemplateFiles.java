package com.kvn.promptstore.template;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import com.kvn.promptstore.web.BadRequestException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Prompt files (PBACKUP-28): CSV (RFC 4180; columns name, prompt, description, tags) for spreadsheets and other tools,
 * and JSON for an exact copy. Both are UTF-8, a byte order mark allowed. The prompt's text is kept exactly as the file
 * has it. Stars and use counts stay out of files.
 */
final class TemplateFiles {

    /** The largest file read. */
    static final int MAX_BYTES = 5 * 1024 * 1024;
    /** Far more than the library holds; a preview of more would freeze the page. */
    static final int MAX_ROWS = 2_000;
    static final String JSON_FORMAT = "promptbackup-prompts";

    private TemplateFiles() {
    }

    /** One prompt of a file: what it says, and what is wrong with how the file says it (else null). */
    record Row(TemplateRequest request, String problem) {
    }

    /** The prompts of a file, in its order, as written: checked later, one by one. */
    static List<Row> read(byte[] file, JsonMapper json) {
        if (file.length > MAX_BYTES) {
            throw new BadRequestException("The file is larger than 5 MB: split it and import the parts");
        }
        String text = decode(file);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        if (text.isBlank()) {
            throw new BadRequestException("The file is empty");
        }
        String start = text.stripLeading();
        List<Row> prompts = start.startsWith("{") || start.startsWith("[")
                ? readJson(text, json) : readCsv(text);
        if (prompts.isEmpty()) {
            throw new BadRequestException("The file has no prompts in it");
        }
        return prompts;
    }

    private static String decode(byte[] file) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file)).toString();
        } catch (CharacterCodingException e) {
            throw new BadRequestException("The file is not UTF-8 text. In a spreadsheet, save it as \"CSV UTF-8\"");
        }
    }

    private static List<Row> readJson(String text, JsonMapper json) {
        JsonNode root;
        try {
            root = json.readTree(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        } catch (JacksonException e) {
            throw new BadRequestException("The file is not valid JSON");
        }
        JsonNode prompts = root.isArray() ? root : root.get("prompts");
        if (prompts == null || !prompts.isArray()) {
            throw new BadRequestException("This JSON has no list of prompts: export one from the prompt library to "
                    + "see the shape");
        }
        tooMany(prompts.size());
        List<Row> read = new ArrayList<>();
        for (JsonNode p : prompts) {
            JsonNode body = p.get("prompt") != null ? p.get("prompt") : p.get("body");
            JsonNode description = p.get("description");
            JsonNode tags = p.get("tags");
            String problem = given(description) && !description.isString() ? "The description is not text"
                    : given(tags) && !(tags.isArray() && tags.valueStream().allMatch(JsonNode::isString))
                            ? "The tags are not a list of words" : null;
            read.add(new Row(new TemplateRequest(string(p.get("name")), string(body), string(description),
                    strings(tags)), problem));
        }
        return read;
    }

    private static boolean given(JsonNode node) {
        return node != null && !node.isNull();
    }

    private static String string(JsonNode node) {
        return node == null || !node.isString() ? null : node.stringValue();
    }

    private static List<String> strings(JsonNode node) {
        if (node == null || !node.isArray()) {
            return null;
        }
        List<String> list = new ArrayList<>();
        node.forEach(n -> list.add(string(n)));
        return list;
    }

    private static List<Row> readCsv(String text) {
        List<List<String>> rows = rows(text);
        Map<String, Integer> columns = new LinkedHashMap<>();
        List<String> header = rows.isEmpty() ? List.of() : rows.get(0);
        for (int i = 0; i < header.size(); i++) {
            columns.putIfAbsent(header.get(i).strip().toLowerCase(Locale.ROOT), i);
        }
        if (!columns.containsKey("name") || !columns.containsKey("prompt")) {
            throw new BadRequestException("The first line of a CSV file names its columns, separated by commas: name "
                    + "and prompt, and if you like description and tags");
        }
        int named = header.size(); // the columns the first line names: empty names at its end are none
        while (header.get(named - 1).isBlank()) {
            named--;
        }
        List<Row> read = new ArrayList<>();
        for (List<String> row : rows.subList(1, rows.size())) {
            String tags = cell(row, columns.get("tags"));
            // a comma in a cell without quotes splits it: what is past the last column would be lost unsaid
            String problem = row.stream().skip(named).allMatch(String::isEmpty) ? null
                    : "This line has more cells than the first line names: put a cell that holds a comma in double "
                            + "quotes";
            read.add(new Row(new TemplateRequest(cell(row, columns.get("name")), cell(row, columns.get("prompt")),
                    cell(row, columns.get("description")), tags == null ? null : List.of(tags.split(","))), problem));
        }
        return read;
    }

    private static String cell(List<String> row, Integer column) {
        return column == null ? null : column < row.size() ? row.get(column) : "";
    }

    /** RFC 4180 records; lines may end CRLF, LF or CR, and empty lines are skipped. */
    private static List<List<String>> rows(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false; // inside quotes
        boolean started = false; // this record has a comma or a quote or text
        int line = 1;
        int openedAt = 1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                line++;
            }
            if (quoted) {
                if (c != '"') {
                    cell.append(c);
                } else if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else {
                    quoted = false;
                    if (i + 1 < text.length() && ",\r\n".indexOf(text.charAt(i + 1)) < 0) {
                        throw new BadRequestException("Text follows a closing quote on line " + line + ": inside a "
                                + "quoted cell, write each quote twice (\"\")");
                    }
                }
            } else if (c == '"' && cell.isEmpty()) {
                quoted = true;
                started = true;
                openedAt = line;
            } else if (c == '"' && onlySpacesBefore(text, i)) {
                throw new BadRequestException("A quote follows spaces on line " + line + ": a quoted cell starts with "
                        + "the quote itself, so take out the spaces after the comma");
            } else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
                started = true;
            } else if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    continue; // the LF ends the record
                }
                if (started || !cell.isEmpty()) {
                    row.add(cell.toString());
                    rows.add(row);
                    tooMany(rows.size() - 1);
                    row = new ArrayList<>();
                    cell.setLength(0);
                    started = false;
                }
            } else {
                cell.append(c);
            }
        }
        if (quoted) {
            throw new BadRequestException("A quote opened on line " + openedAt + " is never closed");
        }
        if (started || !cell.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
            tooMany(rows.size() - 1);
        }
        return rows;
    }

    /** Whether the cell that reaches {@code at} holds nothing but spaces and tabs before it, at least one. */
    private static boolean onlySpacesBefore(String text, int at) {
        int i = at - 1;
        while (i >= 0 && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i--;
        }
        return i < at - 1 && (i < 0 || ",\r\n".indexOf(text.charAt(i)) >= 0);
    }

    private static void tooMany(int rows) {
        if (rows > MAX_ROWS) {
            throw new BadRequestException("The file has more than " + MAX_ROWS + " prompts; the library keeps "
                    + TemplateService.MAX_TEMPLATES + ". Keep the ones you want and import again");
        }
    }

    /** Every cell quoted; a byte order mark first, so spreadsheets read it as UTF-8. */
    static String csv(List<PromptTemplate> prompts) {
        StringBuilder out = new StringBuilder("\uFEFFname,prompt,description,tags\r\n");
        for (PromptTemplate t : prompts) {
            out.append(quote(t.name())).append(',').append(quote(t.body())).append(',')
                    .append(quote(t.description())).append(',').append(quote(String.join(", ", t.tags())))
                    .append("\r\n");
        }
        return out.toString();
    }

    private static String quote(String cell) {
        return '"' + cell.replace("\"", "\"\"") + '"';
    }

    /** Whether a spreadsheet opening the CSV would take one of this prompt's cells for a formula. */
    static boolean looksLikeFormula(PromptTemplate t) {
        return formula(t.name()) || formula(t.body()) || formula(t.description())
                || formula(String.join(", ", t.tags()));
    }

    private static boolean formula(String cell) {
        if (cell.isEmpty()) {
            return false;
        }
        if (cell.charAt(0) == '-') {
            return cell.length() == 1 || cell.charAt(1) != ' '; // "- " starts a list, not a formula
        }
        return "=+@\t\r".indexOf(cell.charAt(0)) >= 0;
    }

    private record Exported(String name, String prompt, String description, List<String> tags) {
    }

    private record Export(String format, int version, List<Exported> prompts) {
    }

    static String json(List<PromptTemplate> prompts, JsonMapper json) {
        return json.writerWithDefaultPrettyPrinter().writeValueAsString(new Export(JSON_FORMAT, 1, prompts.stream()
                .map(t -> new Exported(t.name(), t.body(), t.description(), t.tags())).toList()));
    }
}
