package com.kvn.promptstore.code;

import static java.util.Map.entry;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.kvn.promptstore.support.Batches;

/**
 * Reads the fenced code blocks out of an answer (Markdown) the way the answer view draws them (markdown.js): a line of
 * 3+ backticks or tildes opens a block and its first word names the language; a line of the same character, at least
 * as long, closes it; an unclosed block runs to the end. A fence inside a list item loses the item's indent. The code
 * is kept exactly, tabs and trailing spaces included (line endings become LF).
 */
public final class CodeBlocks {

    /** Bump after changing what {@link #extract} finds: the background job then reads every answer again. */
    public static final short VERSION = 1;
    /** More code blocks than an answer has; keeps a pasted dump from filling the table. */
    public static final int MAX_BLOCKS = 500;
    public static final int MAX_LANGUAGE = 40;
    /** The language of a block without a label. */
    public static final String PLAIN = "text";

    private static final Pattern LINE_BREAK = Pattern.compile("\r\n?|\n");
    private static final Pattern FENCE = Pattern.compile("^([ \\t]*)(`{3,}|~{3,})(.*)$");
    private static final Pattern CLOSE = Pattern.compile("^[ \\t]*(`{3,}|~{3,})[ \\t]*$");
    private static final Pattern NOT_IN_LABEL = Pattern.compile("[^\\w+#.-]");

    /** Labels that name the same language as another, more common one. */
    private static final Map<String, String> ALIASES = Map.ofEntries(
            entry("py", "python"), entry("py3", "python"), entry("python3", "python"),
            entry("sh", "shell"), entry("bash", "shell"), entry("zsh", "shell"), entry("console", "shell"),
            entry("shellscript", "shell"), entry("shell-session", "shell"), entry("shellsession", "shell"),
            entry("terminal", "shell"),
            entry("ps1", "powershell"), entry("pwsh", "powershell"),
            entry("js", "javascript"), entry("jsx", "javascript"), entry("mjs", "javascript"), entry("cjs", "javascript"),
            entry("node", "javascript"), entry("nodejs", "javascript"),
            entry("ts", "typescript"), entry("tsx", "typescript"),
            entry("yml", "yaml"),
            entry("c++", "cpp"), entry("cxx", "cpp"), entry("cc", "cpp"), entry("hpp", "cpp"),
            entry("c#", "csharp"), entry("cs", "csharp"),
            entry("golang", "go"), entry("rs", "rust"), entry("kt", "kotlin"), entry("kts", "kotlin"),
            entry("rb", "ruby"), entry("md", "markdown"), entry("patch", "diff"), entry("docker", "dockerfile"),
            entry("psql", "sql"), entry("postgresql", "sql"), entry("postgres", "sql"), entry("pgsql", "sql"),
            entry("plpgsql", "sql"), entry("mysql", "sql"), entry("sqlite", "sql"), entry("tsql", "sql"),
            entry("plsql", "sql"),
            entry("jsonc", "json"), entry("json5", "json"), entry("htm", "html"), entry("xhtml", "html"),
            entry("bat", "batch"), entry("cmd", "batch"), entry("make", "makefile"), entry("mk", "makefile"),
            entry("tf", "terraform"),
            entry("txt", PLAIN), entry("plaintext", PLAIN), entry("plain", PLAIN), entry("none", PLAIN),
            entry("nohighlight", PLAIN), entry("output", PLAIN), entry("log", PLAIN));

    /**
     * One code block: {@code position} is its place among the answer's fenced blocks as the answer view draws them
     * (blank ones count but aren't kept), {@code lines} how many lines the code has.
     */
    public record Block(int position, String language, String code, int lines) {
    }

    private CodeBlocks() {
    }

    /** The fenced code blocks of the first {@link Batches#MAX_CHARS} characters of the answer. */
    public static List<Block> extract(String markdown) {
        List<Block> blocks = new ArrayList<>();
        if (markdown == null || markdown.isEmpty()) {
            return blocks;
        }
        String[] lines = LINE_BREAK.split(Batches.head(markdown), -1);
        int position = 0;
        int i = 0;
        while (i < lines.length && blocks.size() < MAX_BLOCKS && position < Short.MAX_VALUE) {
            Matcher open = FENCE.matcher(lines[i]);
            i++;
            if (!open.matches()) {
                continue;
            }
            String fence = open.group(2);
            String info = open.group(3);
            if (fence.charAt(0) == '`' && info.indexOf('`') >= 0) {
                continue; // ```inline``` code, not a block
            }
            int indent = columns(open.group(1));
            List<String> code = new ArrayList<>();
            boolean closed = false;
            while (i < lines.length) {
                String line = lines[i++];
                Matcher close = CLOSE.matcher(line);
                if (close.matches() && close.group(1).charAt(0) == fence.charAt(0)
                        && close.group(1).length() >= fence.length()) {
                    closed = true;
                    break;
                }
                code.add(unindent(line, indent));
            }
            if (!closed) {
                while (!code.isEmpty() && code.getLast().isEmpty()) {
                    code.removeLast(); // the answer's own last line break
                }
            }
            position++;
            String text = String.join("\n", code);
            if (!text.isBlank()) {
                blocks.add(new Block(position, language(info), text, code.size()));
            }
        }
        return blocks;
    }

    /** One name per language: the first word of a fence label, in lower case, with common aliases merged. */
    public static String language(String info) {
        if (info == null || info.isBlank()) {
            return PLAIN;
        }
        String word = NOT_IN_LABEL.matcher(info.strip().split("\\s+")[0]).replaceAll("")
                .replaceFirst("^\\.+", "") // {.python} labels
                .toLowerCase(Locale.ROOT);
        if (word.length() > MAX_LANGUAGE) {
            word = word.substring(0, MAX_LANGUAGE);
        }
        return word.isEmpty() ? PLAIN : ALIASES.getOrDefault(word, word);
    }

    /** Width of leading whitespace, a tab counting as 4 columns (as the answer view reads it). */
    private static int columns(String whitespace) {
        int width = 0;
        for (int k = 0; k < whitespace.length(); k++) {
            width += whitespace.charAt(k) == '\t' ? 4 : 1;
        }
        return width;
    }

    /** Removes up to {@code indent} columns of leading whitespace: the list's indent, never the code's own. */
    private static String unindent(String line, int indent) {
        int removed = 0;
        int k = 0;
        while (k < line.length() && removed < indent) {
            char c = line.charAt(k);
            int width = c == ' ' ? 1 : c == '\t' ? 4 : -1;
            if (width < 0 || removed + width > indent) {
                break;
            }
            removed += width;
            k++;
        }
        return line.substring(k);
    }
}
