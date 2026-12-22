package com.kvn.promptstore.tagging;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Works out topic tags from a text pair, on this PC: a prompt and its answer, or a note's title and content.
 *
 * <ol>
 *   <li><b>Dictionary</b> ({@code tagging/terms.txt}): technologies, tools and topics with their usual spellings.
 *       The text is split into words; at each word the longest matching alias (up to three words) counts for its tag.
 *       A tag qualifies when the primary text (prompt, title) names it, or the secondary text (answer, content) names
 *       it at least twice. Primary mentions weigh three times as much.</li>
 *   <li><b>Fallback keywords</b>, only when the dictionary finds fewer than three: words from the primary text that
 *       are not everyday words ({@code tagging/stopwords.txt}), not numbers, and recur, ranked the same way.</li>
 * </ol>
 * Pure and thread-safe: no I/O after construction. Long texts are read up to {@link #MAX_CHARS} each.
 */
public final class TagExtractor {

    public static final int MAX_CHARS = 60_000;
    private static final int MAX_ALIAS_WORDS = 3;
    private static final int PRIMARY_WEIGHT = 3;
    private static final int MAX_COUNTED = 10;
    /** Letters and digits, plus "+" and "#" inside a word (c++, c#). Everything else separates words. */
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N}+#]*");
    private static final Pattern NUMBERISH = Pattern.compile("[\\p{N}+#]+|\\p{N}+[a-z]{0,2}");
    /**
     * A picture, video or sound stored here as markdown.js shows it ({@code ![words](/api/attachments/<sha256>/name)},
     * in angle brackets or not, with a title or not), or its bare address: a file name and an address, not a topic.
     * Only character classes repeat, each at most {@value #MOST_WORDS} times: no repeated group, whose matching
     * recurses once a character and runs out of stack on a long line after "![". Each run is possessive, and "<" or
     * ">" takes the spaces next to it with it, so no two runs can share the same spaces: one try costs time in
     * proportion to its length, not its square or cube (a chat of "![a](", spaces, "<", spaces, an address and spaces
     * took minutes to tag).
     */
    private static final Pattern STORED_FILE = Pattern.compile("!\\[[^\\[\\]\\n]{0,1000}+\\]\\([ \\t]{0,1000}+"
            + "(?:<[ \\t]{0,1000}+)?/api/attachments/[0-9a-fA-F]{64}(?:/[\\w.-]{0,1000}+)?(?:[ \\t]{0,1000}+>)?"
            + "(?:[ \\t]{1,1000}+(?:\"[^\"\\n]{0,1000}+\"|'[^'\\n]{0,1000}+'))?[ \\t]{0,1000}+\\)"
            + "|/api/attachments/[0-9a-fA-F]{64}(?:/[\\w.-]{0,1000}+)?");
    /**
     * What a chat import writes for a file it couldn't keep ({@code [image not imported]}, {@code [file not imported]},
     * {@code [file not imported: report.pdf]}): not a topic, though the file's name may tell one.
     */
    private static final Pattern NOT_IMPORTED = Pattern.compile(
            "\\[(?:image|file) not imported(?:: ([^\\[\\]\\n]{0,1000}))?\\]");
    /** The most characters a stored file's words, name or title may have and still be recognised. */
    private static final int MOST_WORDS = 1000;
    private static final String STORED_MARK = "/api/attachments/";

    private final Map<String, String> aliases = new HashMap<>();          // lower-case words joined by " " -> tag
    private final Map<String, String> exactAliases = new HashMap<>();     // case-sensitive words joined by " " -> tag
    private final Map<String, Integer> order = new LinkedHashMap<>();     // tag -> position in the file (ties)
    private final Set<String> stopwords = new HashSet<>();

    public TagExtractor() {
        this(resource("tagging/terms.txt"), resource("tagging/stopwords.txt"));
    }

    TagExtractor(String terms, String stopwordText) {
        for (String raw : terms.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("terms.txt: no \"tag:\" in line: " + line);
            }
            String tag = line.substring(0, colon).strip();
            order.putIfAbsent(tag, order.size());
            for (String alias : line.substring(colon + 1).split(",")) {
                String a = alias.strip();
                if (a.isEmpty()) {
                    continue;
                }
                boolean exact = a.startsWith("=");
                List<String> words = words(exact ? a.substring(1) : a);
                if (words.isEmpty() || words.size() > MAX_ALIAS_WORDS) {
                    throw new IllegalArgumentException("terms.txt: alias must be 1-" + MAX_ALIAS_WORDS + " words: " + a);
                }
                if (exact) {
                    exactAliases.put(String.join(" ", words), tag);
                } else {
                    aliases.put(String.join(" ", words).toLowerCase(Locale.ROOT), tag);
                }
            }
        }
        for (String line : stopwordText.split("\\R")) {
            if (!line.strip().startsWith("#")) {
                for (String w : line.strip().split("\\s+")) {
                    if (!w.isEmpty()) {
                        stopwords.add(w.toLowerCase(Locale.ROOT));
                    }
                }
            }
        }
    }

    /**
     * Up to {@code max} tags, best first.
     *
     * @param primary   the prompt or note title (weighs more); may be null
     * @param secondary the answer or note content; may be null
     */
    public List<String> extract(String primary, String secondary, int max) {
        if (max <= 0) {
            return List.of();
        }
        List<String> p = words(clip(primary));
        List<String> s = words(clip(secondary));
        Map<String, Integer> pHits = new HashMap<>();
        Map<String, Integer> sHits = new HashMap<>();
        Map<String, Integer> firstSeen = new HashMap<>(); // ties go to the tag mentioned first
        boolean[] pUsed = match(p, pHits, firstSeen, 0);
        match(s, sHits, firstSeen, p.size());

        Map<String, Integer> scores = new HashMap<>();
        for (String tag : union(pHits.keySet(), sHits.keySet())) {
            int inPrimary = Math.min(pHits.getOrDefault(tag, 0), MAX_COUNTED);
            int inSecondary = Math.min(sHits.getOrDefault(tag, 0), MAX_COUNTED);
            if (inPrimary > 0 || inSecondary >= 2) {
                scores.put(tag, PRIMARY_WEIGHT * inPrimary + inSecondary);
            }
        }
        List<String> tags = new ArrayList<>(ranked(scores,
                Comparator.<String, Integer>comparing(firstSeen::get).thenComparing(order::get)));
        if (tags.size() > max) {
            return List.copyOf(tags.subList(0, max));
        }
        if (tags.size() < 3) {
            for (String keyword : keywords(p, pUsed, s, tags)) {
                if (tags.size() == max || tags.size() == 3) {
                    break;
                }
                tags.add(keyword);
            }
        }
        return List.copyOf(tags);
    }

    /** Counts dictionary tags in the words, longest alias first; returns which words an alias used up. */
    private boolean[] match(List<String> words, Map<String, Integer> hits, Map<String, Integer> firstSeen, int offset) {
        boolean[] used = new boolean[words.size()];
        int i = 0;
        while (i < words.size()) {
            int matched = 0;
            for (int n = Math.min(MAX_ALIAS_WORDS, words.size() - i); n >= 1 && matched == 0; n--) {
                String exact = String.join(" ", words.subList(i, i + n));
                String tag = exactAliases.get(exact);
                if (tag == null) {
                    tag = aliases.get(exact.toLowerCase(Locale.ROOT));
                }
                if (tag != null) {
                    hits.merge(tag, 1, Integer::sum);
                    firstSeen.putIfAbsent(tag, offset + i);
                    matched = n;
                }
            }
            if (matched == 0) {
                i++;
            } else {
                for (int k = i; k < i + matched; k++) {
                    used[k] = true;
                }
                i += matched;
            }
        }
        return used;
    }

    /** Recurring, meaningful words of the primary text that no alias already used up. */
    private List<String> keywords(List<String> primary, boolean[] used, List<String> secondary, List<String> taken) {
        Map<String, Integer> inPrimary = new HashMap<>();
        for (int i = 0; i < primary.size(); i++) {
            String w = primary.get(i).toLowerCase(Locale.ROOT);
            if (!used[i] && candidate(w)) {
                inPrimary.merge(w, 1, Integer::sum);
            }
        }
        if (inPrimary.isEmpty()) {
            return List.of();
        }
        // plurals count for their singular when both appear (before the answer is counted, so its hits land there too)
        for (String w : List.copyOf(inPrimary.keySet())) {
            String one = singular(w);
            if (!one.equals(w) && inPrimary.containsKey(one)) {
                inPrimary.merge(one, inPrimary.remove(w), Integer::sum);
            }
        }
        Map<String, Integer> inSecondary = new HashMap<>();
        for (String word : secondary) {
            String w = word.toLowerCase(Locale.ROOT);
            String key = inPrimary.containsKey(w) ? w : inPrimary.containsKey(singular(w)) ? singular(w) : null;
            if (key != null) {
                inSecondary.merge(key, 1, Integer::sum);
            }
        }
        Map<String, Integer> scores = new HashMap<>();
        inPrimary.forEach((w, n) -> {
            int score = PRIMARY_WEIGHT * Math.min(n, MAX_COUNTED) + Math.min(inSecondary.getOrDefault(w, 0), MAX_COUNTED);
            // a keyword must recur: twice in the prompt, or once there and twice in the answer
            if ((n >= 2 || inSecondary.getOrDefault(w, 0) >= 2) && !taken.contains(w)) {
                scores.put(w, score);
            }
        });
        return ranked(scores, Comparator.naturalOrder());
    }

    private boolean candidate(String w) {
        return w.length() >= 3 && w.length() <= 30 && !stopwords.contains(w) && !NUMBERISH.matcher(w).matches()
                && !stopwords.contains(singular(w));
    }

    private static String singular(String w) {
        return w.length() > 4 && w.endsWith("s") && !w.endsWith("ss") ? w.substring(0, w.length() - 1) : w;
    }

    private static List<String> ranked(Map<String, Integer> scores, Comparator<String> ties) {
        return scores.keySet().stream()
                .sorted(Comparator.<String, Integer>comparing(scores::get).reversed().thenComparing(ties))
                .toList();
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> all = new HashSet<>(a);
        all.addAll(b);
        return all;
    }

    /**
     * The text up to {@link #MAX_CHARS}, without the pictures, video and sound stored here (their Markdown) and without
     * the words an import writes for a file it left out (the file's name stays).
     */
    private static String clip(String text) {
        if (text == null) {
            return "";
        }
        String clipped = text.length() <= MAX_CHARS ? text : text.substring(0, MAX_CHARS);
        String found = clipped.contains(STORED_MARK) ? STORED_FILE.matcher(clipped).replaceAll(" ") : clipped;
        return found.contains(" not imported") ? NOT_IMPORTED.matcher(found).replaceAll(m -> m.group(1) == null ? " "
                : Matcher.quoteReplacement(" " + m.group(1) + " ")) : found;
    }

    static List<String> words(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = WORD.matcher(text);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    private static String resource(String name) {
        try (InputStream in = TagExtractor.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("Missing resource " + name);
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                r.lines().forEach(line -> sb.append(line).append('\n'));
            }
            return sb.toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
