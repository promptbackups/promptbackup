package com.kvn.promptstore.prompt;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where a conversation turns to a new topic, worked out on this PC from its words alone (no AI, nothing sent
 * anywhere), the way TextTiling (Hearst, 1997) splits a text: by how much the words on either side of a gap share.
 *
 * <ol>
 *   <li>Each chat's words: starting with a letter, at least 3 long, not everyday words ({@code tagging/stopwords.txt},
 *       as the tags leave them out), plurals made singular, without a possessive's ({@link #bare(String)}). A
 *       question's words count {@value #QUESTION_WEIGHT} times, an answer's once, each at most {@value #MAX_COUNTED}
 *       times a chat. A word weighs less the more chats use it (log of chats over the chats using it); a word only
 *       one chat uses links nothing and is left out.</li>
 *   <li>At each gap between two questions the {@value #BLOCK} questions before it are compared with the
 *       {@value #BLOCK} after it (the cosine of their words). A chapter may start at the bottom of a dip (never on its
 *       slope) at least {@value #DIP_SHARE} as deep as the deepest (how far it falls below the nearest peak on each
 *       side), the deepest first, at least {@value #MIN_CHAPTER} questions from another and from either end
 *       ({@link #gaps(double[])}).</li>
 *   <li>Two chapters side by side must share less than {@value #APART} of how well their questions hang together
 *       (each question against the rest of its chapter, on average): while one pair doesn't, the break between the
 *       pair that shares most goes. A conversation that keeps to one topic gets no chapter.</li>
 *   <li>Each chapter is named after the word it uses most that the rest of the conversation hardly uses (its count in
 *       the chapter, times the share of all its uses that are there, squared, times the log of one more than the
 *       chapter's questions using it, at least two), as it is written most there, its first letter made a capital
 *       when written all in small letters.</li>
 * </ol>
 * When chapters are found, the first starts at the first question. Pure and thread-safe: no I/O after loading.
 */
final class ChapterSplit {

    /** A chapter has at least this many questions. */
    static final int MIN_CHAPTER = 3;
    /** Fewer questions than this can't make two chapters. */
    static final int MIN_QUESTIONS = 2 * MIN_CHAPTER;
    /** How much of each question and answer is read: their start says what they are about. */
    static final int QUESTION_CHARS = 4_000;
    static final int ANSWER_CHARS = 8_000;
    /** A chapter's name is at most this long. */
    static final int NAME_MOST = 60;
    private static final int BLOCK = 3;
    /** A dip that may start a chapter is at least this share as deep as the deepest of the conversation. */
    private static final double DIP_SHARE = 0.25;
    private static final double APART = 0.7;
    private static final int QUESTION_WEIGHT = 3;
    private static final int MAX_COUNTED = 10;
    /** A word: a letter, then letters with their marks, digits, "_" and apostrophes. */
    private static final Pattern WORD = Pattern.compile("\\p{L}[\\p{L}\\p{M}\\p{N}_'’]*");
    private static final Set<String> STOPWORDS = stopwords();

    /** A question and its answer, in the conversation's order. */
    record Turn(String question, String answer) {
    }

    /** A chapter: the 1-based place of its first question, and its name. */
    record Chapter(int position, String name) {
    }

    private ChapterSplit() {
    }

    /** The chapters of a conversation, in order; none when it keeps to one topic or is too short to split. */
    static List<Chapter> split(List<Turn> turns) {
        int t = turns.size();
        if (t < MIN_QUESTIONS) {
            return List.of();
        }
        List<Map<String, Integer>> counts = new ArrayList<>();
        List<Map<String, Map<String, Integer>>> written = new ArrayList<>();
        for (Turn turn : turns) {
            Map<String, Integer> count = new LinkedHashMap<>();
            Map<String, Map<String, Integer>> forms = new LinkedHashMap<>();
            read(turn.question(), QUESTION_CHARS, QUESTION_WEIGHT, count, forms);
            read(turn.answer(), ANSWER_CHARS, 1, count, forms);
            counts.add(count);
            written.add(forms);
        }
        List<Map<String, Double>> weighted = weigh(counts);
        List<Integer> starts = keepApart(weighted, breaks(weighted));
        if (starts.isEmpty()) {
            return List.of();
        }
        Map<String, Integer> total = new LinkedHashMap<>();
        counts.forEach(count -> count.forEach((word, n) -> total.merge(word, n, Integer::sum)));
        List<Chapter> chapters = new ArrayList<>();
        for (int i = 0; i < starts.size(); i++) {
            int from = starts.get(i);
            int to = i + 1 < starts.size() ? starts.get(i + 1) - 1 : t;
            chapters.add(new Chapter(from, name(counts, written, total, from, to)));
        }
        return List.copyOf(chapters);
    }

    /** Counts the words of a text ({@code weight} each, a word at most {@value #MAX_COUNTED} times) and how written. */
    static void read(String text, int most, int weight, Map<String, Integer> count,
            Map<String, Map<String, Integer>> forms) {
        if (text == null) {
            return;
        }
        Map<String, Integer> here = new LinkedHashMap<>();
        Matcher m = WORD.matcher(text.length() > most ? text.substring(0, most) : text);
        while (m.find()) {
            String word = bare(m.group());
            String lower = word.toLowerCase(Locale.ROOT);
            if (lower.length() < 3 || STOPWORDS.contains(lower)) {
                continue;
            }
            String stem = singular(lower);
            here.merge(stem, 1, Integer::sum);
            forms.computeIfAbsent(stem, s -> new LinkedHashMap<>()).merge(word, weight, Integer::sum);
        }
        here.forEach((stem, n) -> count.merge(stem, weight * Math.min(n, MAX_COUNTED), Integer::sum));
    }

    /** A word without the apostrophes it ends with, nor a possessive's: users' and Kafka's read as users and Kafka. */
    static String bare(String word) {
        int end = word.length();
        while (end > 1 && isApostrophe(word.charAt(end - 1))) {
            end--;
        }
        if (end > 2 && (word.charAt(end - 1) == 's' || word.charAt(end - 1) == 'S')
                && isApostrophe(word.charAt(end - 2))) {
            end -= 2;
        }
        return word.substring(0, end);
    }

    private static boolean isApostrophe(char c) {
        return c == '\'' || c == '’';
    }

    /** A plural made singular: queries, classes, offsets; never status, analysis or class. */
    static String singular(String word) {
        if (word.length() > 4 && word.endsWith("ies")) {
            return word.substring(0, word.length() - 3) + "y";
        }
        if (word.endsWith("sses")) {
            return word.substring(0, word.length() - 2);
        }
        if (word.length() > 3 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us")
                && !word.endsWith("is")) {
            return word.substring(0, word.length() - 1);
        }
        return word;
    }

    /** Each chat's words weighed by how few chats use them; words of one chat, or of all, left out. */
    private static List<Map<String, Double>> weigh(List<Map<String, Integer>> counts) {
        int t = counts.size();
        Map<String, Integer> chats = new LinkedHashMap<>();
        counts.forEach(count -> count.keySet().forEach(word -> chats.merge(word, 1, Integer::sum)));
        List<Map<String, Double>> weighted = new ArrayList<>();
        for (Map<String, Integer> count : counts) {
            Map<String, Double> w = new LinkedHashMap<>();
            count.forEach((word, n) -> {
                int using = chats.get(word);
                double idf = Math.log((double) t / using);
                if (using >= 2 && idf > 0) {
                    w.put(word, n * idf);
                }
            });
            weighted.add(w);
        }
        return weighted;
    }

    /** Where chapters may start (1-based, the first question first), by the dips between blocks of questions. */
    private static List<Integer> breaks(List<Map<String, Double>> weighted) {
        int t = weighted.size();
        double[] sims = new double[t - 1]; // sims[g - 1]: the gap after question g
        for (int g = 1; g < t; g++) {
            sims[g - 1] = cosine(sum(weighted, Math.max(0, g - BLOCK), g), sum(weighted, g, Math.min(t, g + BLOCK)));
        }
        List<Integer> gaps = gaps(sims);
        if (gaps.isEmpty()) {
            return List.of();
        }
        List<Integer> starts = new ArrayList<>(List.of(1));
        gaps.forEach(g -> starts.add(g + 1));
        return starts;
    }

    /**
     * The gaps a chapter may start after (1-based: after that question), in order, from how much the questions on
     * each side of each gap share ({@code sims[g - 1]}: after question {@code g}): the bottom of each dip (never its
     * slope), by how far it falls below the nearest peak on each side, at least {@value #DIP_SHARE} as deep as the
     * deepest, the deepest first, at least {@value #MIN_CHAPTER} questions from another and from either end.
     */
    static List<Integer> gaps(double[] sims) {
        int t = sims.length + 1;
        double[] depths = new double[sims.length];
        List<Integer> dips = new ArrayList<>();
        for (int i = 0; i < sims.length; i++) {
            int left = i;
            while (left > 0 && sims[left - 1] >= sims[left]) {
                left--;
            }
            int right = i;
            while (right < sims.length - 1 && sims[right + 1] >= sims[right]) {
                right++;
            }
            depths[i] = (sims[left] - sims[i]) + (sims[right] - sims[i]);
            boolean bottom = (i == 0 || sims[i] <= sims[i - 1]) && (i == sims.length - 1 || sims[i] <= sims[i + 1]);
            if (bottom && depths[i] > 0) { // on a slope a chapter would start a question or two off the change
                dips.add(i);
            }
        }
        double deepest = dips.stream().mapToDouble(i -> depths[i]).max().orElse(0);
        List<Integer> gaps = new ArrayList<>();
        dips.stream().sorted(Comparator.comparingDouble((Integer i) -> -depths[i]).thenComparing(i -> i))
                .forEach(i -> {
                    int g = i + 1;
                    if (depths[i] >= DIP_SHARE * deepest && g >= MIN_CHAPTER && t - g >= MIN_CHAPTER
                            && gaps.stream().noneMatch(other -> Math.abs(g - other) < MIN_CHAPTER)) {
                        gaps.add(g);
                    }
                });
        return gaps.stream().sorted().toList();
    }

    /**
     * The starts whose chapters stand apart: while two chapters side by side share more than {@value #APART} of how
     * well their questions hang together, the break between the pair that shares most goes.
     */
    static List<Integer> keepApart(List<Map<String, Double>> weighted, List<Integer> starts) {
        int t = weighted.size();
        List<Integer> kept = new ArrayList<>(starts.isEmpty() ? List.of() : starts.subList(1, starts.size()));
        while (!kept.isEmpty()) {
            List<Integer> bounds = new ArrayList<>(List.of(1));
            bounds.addAll(kept);
            bounds.add(t + 1);
            Integer worst = null;
            double worstShare = 0;
            for (int i = 1; i < bounds.size() - 1; i++) {
                int a0 = bounds.get(i - 1) - 1;
                int b0 = bounds.get(i) - 1;
                int b1 = bounds.get(i + 1) - 1; // exclusive
                double within = (cohesion(weighted, a0, b0) + cohesion(weighted, b0, b1)) / 2;
                double share = within == 0 ? Double.MAX_VALUE
                        : cosine(sum(weighted, a0, b0), sum(weighted, b0, b1)) / within;
                if (share > APART && (worst == null || share > worstShare)) {
                    worst = bounds.get(i);
                    worstShare = share;
                }
            }
            if (worst == null) {
                break;
            }
            kept.remove(worst);
        }
        if (kept.isEmpty()) {
            return List.of();
        }
        List<Integer> chapters = new ArrayList<>(List.of(1));
        chapters.addAll(kept);
        return chapters;
    }

    /** How well the questions {@code from} (included) to {@code to} (excluded) hang together: each against the rest. */
    private static double cohesion(List<Map<String, Double>> weighted, int from, int to) {
        if (to - from < 2) {
            return 0;
        }
        Map<String, Double> all = sum(weighted, from, to);
        double allSquared = squared(all);
        double sum = 0;
        for (int i = from; i < to; i++) {
            Map<String, Double> one = weighted.get(i);
            double dot = 0;
            for (Map.Entry<String, Double> e : one.entrySet()) {
                dot += e.getValue() * all.getOrDefault(e.getKey(), 0.0);
            }
            double oneSquared = squared(one);
            double restSquared = allSquared - 2 * dot + oneSquared; // |all - one|²
            double norm = Math.sqrt(oneSquared) * Math.sqrt(Math.max(0, restSquared));
            sum += norm > 0 ? (dot - oneSquared) / norm : 0;
        }
        return sum / (to - from);
    }

    private static Map<String, Double> sum(List<Map<String, Double>> weighted, int from, int to) {
        Map<String, Double> all = new LinkedHashMap<>();
        for (int i = from; i < to; i++) {
            weighted.get(i).forEach((word, w) -> all.merge(word, w, Double::sum));
        }
        return all;
    }

    private static double squared(Map<String, Double> v) {
        double s = 0;
        for (double x : v.values()) {
            s += x * x;
        }
        return s;
    }

    private static double cosine(Map<String, Double> a, Map<String, Double> b) {
        double dot = 0;
        for (Map.Entry<String, Double> e : a.entrySet()) {
            dot += e.getValue() * b.getOrDefault(e.getKey(), 0.0);
        }
        double norm = Math.sqrt(squared(a)) * Math.sqrt(squared(b));
        return norm > 0 ? dot / norm : 0;
    }

    /**
     * The name of the chapter of questions {@code from} to {@code to} (1-based, both included): its most telling word
     * that at least two of its questions use, else "Questions 5 to 8".
     */
    static String name(List<Map<String, Integer>> counts, List<Map<String, Map<String, Integer>>> written,
            Map<String, Integer> total, int from, int to) {
        Map<String, Integer> here = new LinkedHashMap<>();
        Map<String, Integer> spread = new LinkedHashMap<>();
        for (int i = from - 1; i < to; i++) {
            counts.get(i).forEach((word, n) -> {
                here.merge(word, n, Integer::sum);
                spread.merge(word, 1, Integer::sum);
            });
        }
        String best = null;
        double bestScore = 0;
        for (Map.Entry<String, Integer> e : here.entrySet()) {
            int questions = spread.get(e.getKey());
            if (questions < 2) {
                continue;
            }
            double n = e.getValue();
            double share = n / total.get(e.getKey());
            double score = n * share * share * Math.log(1 + questions);
            if (best == null || score > bestScore) {
                best = e.getKey();
                bestScore = score;
            }
        }
        if (best == null) {
            return "Questions " + from + " to " + to;
        }
        Map<String, Integer> forms = new LinkedHashMap<>();
        for (int i = from - 1; i < to; i++) {
            written.get(i).getOrDefault(best, Map.of()).forEach((form, n) -> forms.merge(form, n, Integer::sum));
        }
        String form = forms.entrySet().stream()
                .max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .orElseThrow().getKey();
        String name = form.equals(form.toLowerCase(Locale.ROOT))
                ? form.substring(0, form.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT)
                        + form.substring(form.offsetByCodePoints(0, 1))
                : form;
        return name.codePointCount(0, name.length()) <= NAME_MOST ? name
                : name.substring(0, name.offsetByCodePoints(0, NAME_MOST));
    }

    private static Set<String> stopwords() {
        try (InputStream in = ChapterSplit.class.getClassLoader().getResourceAsStream("tagging/stopwords.txt")) {
            if (in == null) {
                throw new IllegalStateException("Missing resource tagging/stopwords.txt");
            }
            Set<String> words = new HashSet<>();
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                if (!line.strip().startsWith("#")) {
                    for (String w : line.strip().split("\\s+")) {
                        if (!w.isEmpty()) {
                            words.add(w.toLowerCase(Locale.ROOT));
                        }
                    }
                }
            }
            return Set.copyOf(words);
        } catch (IOException e) {
            throw new IllegalStateException("Can't read tagging/stopwords.txt", e);
        }
    }
}
