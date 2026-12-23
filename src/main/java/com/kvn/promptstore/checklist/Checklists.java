package com.kvn.promptstore.checklist;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.kvn.promptstore.support.Batches;

/**
 * Reads the checklist items of an answer ({@code - [ ] step}, {@code * [x] step}, {@code 1. [ ] step}, also nested
 * and in quotes) the way the answer view (markdown.js) draws their boxes, in the same order: the Nth box on the page
 * is item N here. Items in code blocks are examples, not steps. Works on this PC only.
 */
public final class Checklists {

    /** Bump after changing what the reader finds: the background job counts every answer again. */
    public static final short VERSION = 1;
    /** The most items read from one answer; the boxes of an answer with more stay as they are drawn. */
    public static final int MAX_ITEMS = 500;
    /** How much of an item's words the lists carry (code points). */
    public static final int TEXT_CHARS = 300;
    /** The most characters of the name of the AI tool that ticked an item. */
    public static final int BY_CHARS = 60;

    /** An item: its place among the answer's items (0 = first), its words, whether the AI wrote it as done. */
    public record Item(int position, String text, boolean written, String key) {
    }

    private static final Pattern QUOTE = Pattern.compile("^[ \\t]*> ?");
    private static final Pattern FENCE = Pattern.compile("^[ \\t]*(`{3,}|~{3,})(.*)$");
    private static final Pattern FENCE_CLOSE = Pattern.compile("^[ \\t]*(`{3,}|~{3,})[ \\t]*$");
    private static final Pattern TASK = Pattern.compile(
            "^[ \\t]*(?:[-*+]|\\d{1,9}[.)])[ \\t]+\\[([ xX])\\](?:[ \\t]+(.*))?$");
    /** A line that starts a block of its own, which ends a quote (and a code block in it) that has no "&gt;". */
    private static final Pattern STARTS_BLOCK = Pattern.compile(
            "^ {0,3}(?:`{3,}|~{3,}|#{1,6}(?:[ \\t]|$)|>|\\$\\$|\\\\\\[)|^ *(?:[-*+]|\\d{1,9}[.)])(?:[ \\t]|$)"
                    + "|^ {0,3}([-*_])(?:[ \\t]*\\1){2,}[ \\t]*$");

    private Checklists() {
    }

    /** An open code block: its fence (the character and how many), and how many quotes deep it started. */
    private record Fence(char mark, int length, int depth) {
    }

    /**
     * The checklist items of the first {@link Batches#MAX_CHARS} characters of the answer, in the order they are drawn;
     * none for no answer.
     */
    public static List<Item> read(String whole) {
        List<Item> items = new ArrayList<>();
        if (whole == null || whole.isEmpty()) {
            return items;
        }
        String response = Batches.head(whole);
        Fence fence = null;
        for (String raw : response.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            String line = expandLeadingTabs(raw);
            int depth = quoteDepth(line);
            if (fence != null) {
                String rest = unquote(line, depth);
                boolean leftQuote = fence.depth() > 0 && depth < fence.depth()
                        && (line.isBlank() || STARTS_BLOCK.matcher(rest).find());
                if (!leftQuote) {
                    if (closes(unquote(line, Math.min(depth, fence.depth())), fence)) {
                        fence = null;
                    }
                    continue;
                }
                fence = null; // the quote it was in ended: the line is read as any other
            }
            String rest = unquote(line, depth);
            Matcher open = FENCE.matcher(rest);
            if (open.matches() && !(open.group(1).charAt(0) == '`' && open.group(2).contains("`"))) {
                fence = new Fence(open.group(1).charAt(0), open.group(1).length(), depth);
                continue;
            }
            Matcher task = TASK.matcher(rest);
            if (task.matches()) {
                String words = task.group(2) == null ? "" : task.group(2).stripTrailing();
                items.add(new Item(items.size(), cut(words), !" ".equals(task.group(1)), key(words)));
                if (items.size() == MAX_ITEMS) {
                    break;
                }
            }
        }
        return items;
    }

    /** Names an item's words: the first 8 hex digits of their SHA-256. */
    public static String key(String words) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(words.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java", e);
        }
    }

    /** Whether each item is done: its tick while it still names the item, else as the answer wrote it. */
    public static boolean[] done(List<Item> items, List<ChecklistTick> ticks) {
        boolean[] done = new boolean[items.size()];
        ChecklistTick[] applied = applied(items, ticks);
        for (Item item : items) {
            ChecklistTick tick = applied[item.position()];
            done[item.position()] = tick == null ? item.written() : tick.done();
        }
        return done;
    }

    /** The tick that counts for each item (the last one that still names it), or null where it is as written. */
    public static ChecklistTick[] applied(List<Item> items, List<ChecklistTick> ticks) {
        ChecklistTick[] applied = new ChecklistTick[items.size()];
        for (ChecklistTick tick : ticks == null ? List.<ChecklistTick>of() : ticks) {
            if (names(items, tick.position(), tick.key())) {
                applied[tick.position()] = tick;
            }
        }
        return applied;
    }

    /** How many items are not done. */
    public static int open(List<Item> items, List<ChecklistTick> ticks) {
        int open = 0;
        for (boolean d : done(items, ticks)) {
            open += d ? 0 : 1;
        }
        return open;
    }

    /**
     * The ticks that still name an item of the answer as it reads now: a tick stays at its place while the words there
     * are still its item's, else goes to the first other item with those words that has no tick yet; a tick whose
     * item is gone is dropped.
     */
    /**
     * Whether only the start of this answer is read ({@link Batches#head}): the items after it aren't, and their ticks
     * must stay ({@link #carry(List, List, boolean)}).
     */
    public static boolean readInPart(String response) {
        return response != null && response.length() > Batches.MAX_CHARS;
    }

    /**
     * As {@link #carry(List, List)}; of an answer read only in part ({@code cut}), the ticks of items from the last one
     * read on (it may be cut short) are kept as they are when they name nothing read: nothing tells their items are
     * gone, and no tick may be lost.
     */
    public static List<ChecklistTick> carry(List<Item> items, List<ChecklistTick> ticks, boolean cut) {
        if (!cut || ticks == null) {
            return carry(items, ticks);
        }
        List<ChecklistTick> past = ticks.stream()
                .filter(t -> t.position() >= items.size() - 1 && !names(items, t.position(), t.key())).toList();
        List<ChecklistTick> all = new ArrayList<>(carry(items, ticks.stream().filter(t -> !past.contains(t)).toList()));
        Set<Integer> taken = new HashSet<>();
        all.forEach(t -> taken.add(t.position()));
        past.stream().filter(t -> taken.add(t.position())).forEach(all::add);
        all.sort(Comparator.comparingInt(ChecklistTick::position));
        return all;
    }

    public static List<ChecklistTick> carry(List<Item> items, List<ChecklistTick> ticks) {
        List<ChecklistTick> kept = new ArrayList<>();
        if (ticks == null) {
            return kept;
        }
        Set<Integer> taken = new HashSet<>();
        List<ChecklistTick> moving = new ArrayList<>();
        for (ChecklistTick tick : ticks) {
            if (names(items, tick.position(), tick.key()) && taken.add(tick.position())) {
                kept.add(tick);
            } else {
                moving.add(tick);
            }
        }
        for (ChecklistTick tick : moving) {
            items.stream().filter(i -> i.key().equals(tick.key()) && !taken.contains(i.position())).findFirst()
                    .ifPresent(i -> {
                        taken.add(i.position());
                        kept.add(new ChecklistTick(i.position(), tick.key(), tick.done(), tick.at(), tick.by()));
                    });
        }
        return kept;
    }

    /**
     * The ticks once the item at {@code position} is set to {@code done}: a tick of its own while that differs from
     * what the answer wrote, none while it is as written (so the answer's own state needs nothing kept).
     */
    static List<ChecklistTick> set(List<Item> items, List<ChecklistTick> ticks, int position, boolean done,
            java.time.Instant at) {
        return set(items, ticks, position, done, at, null);
    }

    /** The same, ticked by the AI tool {@code by} (null: by its user). */
    static List<ChecklistTick> set(List<Item> items, List<ChecklistTick> ticks, int position, boolean done,
            java.time.Instant at, String by) {
        return set(items, ticks, position, done, at, by, false);
    }

    /** The same, of an answer read only in part ({@code cut}): the ticks of items after what was read stay. */
    static List<ChecklistTick> set(List<Item> items, List<ChecklistTick> ticks, int position, boolean done,
            java.time.Instant at, String by, boolean cut) {
        List<ChecklistTick> next = new ArrayList<>(carry(items, ticks, cut));
        next.removeIf(t -> t.position() == position);
        Item item = items.get(position);
        if (done != item.written()) {
            next.add(new ChecklistTick(position, item.key(), done, at, by(by)));
        }
        next.sort(Comparator.comparingInt(ChecklistTick::position));
        return next;
    }

    /** The ticks of a backup file worth keeping: well-formed ones only, the first for each place. */
    public static List<ChecklistTick> clean(List<ChecklistTick> ticks) {
        if (ticks == null) {
            return List.of();
        }
        Set<Integer> places = new HashSet<>();
        return ticks.stream().filter(t -> t != null && t.key() != null && t.key().matches("[0-9a-f]{8}")
                && t.position() >= 0 && t.position() < MAX_ITEMS && places.add(t.position()))
                .map(t -> new ChecklistTick(t.position(), t.key(), t.done(), t.at(), by(t.by()))).toList();
    }

    /** The name of the AI tool that ticked an item, on one line, cut at {@value #BY_CHARS} characters; null: none. */
    static String by(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String line = name.strip().replaceAll("\\s+", " ");
        return line.length() <= BY_CHARS ? line : line.substring(0, line.offsetByCodePoints(0,
                line.codePointCount(0, BY_CHARS)));
    }

    private static boolean names(List<Item> items, int position, String key) {
        return position >= 0 && position < items.size() && items.get(position).key().equals(key);
    }

    private static boolean closes(String line, Fence fence) {
        Matcher close = FENCE_CLOSE.matcher(line);
        return close.matches() && close.group(1).charAt(0) == fence.mark() && close.group(1).length() >= fence.length();
    }

    /** How many quote marks ("&gt;") the line starts with. */
    private static int quoteDepth(String line) {
        int depth = 0;
        String rest = line;
        Matcher quote = QUOTE.matcher(rest);
        while (quote.find()) {
            depth++;
            rest = rest.substring(quote.end());
            quote = QUOTE.matcher(rest);
        }
        return depth;
    }

    private static String unquote(String line, int depth) {
        String rest = line;
        for (int i = 0; i < depth; i++) {
            Matcher quote = QUOTE.matcher(rest);
            if (!quote.find()) {
                break;
            }
            rest = rest.substring(quote.end());
        }
        return rest;
    }

    /** Tabs at the start of a line count as 4 spaces each, as the answer view reads them. */
    private static String expandLeadingTabs(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
            i++;
        }
        return line.indexOf('\t', 0) < 0 || line.indexOf('\t') >= i ? line
                : line.substring(0, i).replace("\t", "    ") + line.substring(i);
    }

    private static String cut(String words) {
        return words.codePointCount(0, words.length()) <= TEXT_CHARS ? words
                : words.substring(0, words.offsetByCodePoints(0, TEXT_CHARS));
    }
}
