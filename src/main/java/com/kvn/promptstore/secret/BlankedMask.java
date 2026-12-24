package com.kvn.promptstore.secret;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.DigestException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Finds, in a text, the values that were blanked out on this PC, of which only a SHA-256 and a length are kept: each
 * stretch of one of those lengths that starts and ends where a word does is hashed and looked up. A value is found
 * where it stands as it was, also inside quotes, brackets or a longer line, but not inside a longer word, in other
 * capitals or in part.
 */
public final class BlankedMask {

    /** A shorter value is neither kept nor looked for: a few characters are soon guessed from their hash. */
    public static final int SHORTEST = 8;

    /** The longest a value can be: a private key block, the longest the detector takes. */
    static final int LONGEST = 20_300;

    /** A value blanked out: its SHA-256 in hex and its length in UTF-16 code units. */
    public record Kept(String sha256, int length) {
    }

    /** What stands where one of them was found: of which kind it was is not kept. */
    private static final String NOTE = Secrets.replacement("secret");

    private final int count;
    private final Map<Integer, Set<ByteBuffer>> byLength = new TreeMap<>(); // the shortest first

    public BlankedMask(List<Kept> kept) {
        count = kept.size();
        for (Kept k : kept) {
            byLength.computeIfAbsent(k.length(), n -> new HashSet<>())
                    .add(ByteBuffer.wrap(HexFormat.of().parseHex(k.sha256())));
        }
    }

    /** How many values this looks for. Values are only ever added, so more of them means something new. */
    public int count() {
        return count;
    }

    /**
     * What is kept of a value blanked out, each at least {@value #SHORTEST} long: the value itself; the value without
     * the punctuation, and without the brackets too, that a sentence or a line of code put after it; and each of those
     * as a title holds it, without *, _ and backticks. Nothing that reads like a word or a name in code
     * ({@link Secrets#wordOrName}): masked wherever it stands, it would be taken out of chats that merely say it, and
     * nothing takes a value back.
     */
    static Set<String> forms(String value) {
        String whole = value.strip();
        Set<String> forms = new LinkedHashSet<>();
        if (Secrets.wordOrName(whole)) {
            return forms;
        }
        for (String form : new String[] {whole, whole.replaceFirst("[.,;:]++$", ""), bare(whole)}) {
            forms.add(form);
            forms.add(Secrets.unmarked(form).strip());
        }
        forms.removeIf(form -> form.length() < SHORTEST || form.length() > LONGEST || Secrets.wordOrName(form));
        return forms;
    }

    /**
     * Whether the value itself, without what was put after it, is among what is kept of it: what the question before
     * blanking out says of its other copies.
     */
    static boolean keeps(String value) {
        return forms(value).contains(bare(value.strip()));
    }

    /** A value without the brackets and punctuation that close what it stands in. */
    private static String bare(String value) {
        return value.replaceFirst("[)\\]}>.,;:]++$", "");
    }

    /** Where those values stand in the text: {start, end} pairs, which may overlap. */
    public List<int[]> in(String text) {
        List<int[]> found = new ArrayList<>();
        if (text == null || count == 0 || text.length() < SHORTEST) {
            return found;
        }
        int length = text.length();
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int[] at = byteOffsets(text); // where each character's bytes begin
        boolean[] edge = new boolean[length + 1]; // where a word may begin or end
        for (int i = 0; i <= length; i++) {
            edge[i] = !Secrets.midWord(text, i) && !(i > 0 && i < length && Character.isLowSurrogate(text.charAt(i))
                    && Character.isHighSurrogate(text.charAt(i - 1)));
        }
        MessageDigest digest = sha256();
        byte[] hash = new byte[32];
        ByteBuffer looked = ByteBuffer.wrap(hash);
        int newline = -1;
        for (int start = 0; start <= length - SHORTEST; start++) {
            if (!edge[start] || Character.isWhitespace(text.charAt(start))) {
                continue;
            }
            if (newline < start) {
                int next = text.indexOf('\n', start);
                newline = next < 0 ? length : next;
            }
            // only a private key goes over more than one line
            int limit = text.startsWith("-----BEGIN", start) ? length : newline;
            for (var values : byLength.entrySet()) {
                int end = start + values.getKey();
                if (end > limit) {
                    break;
                }
                if (!edge[end] || Character.isWhitespace(text.charAt(end - 1))) {
                    continue;
                }
                digest.update(bytes, at[start], at[end] - at[start]);
                try {
                    digest.digest(hash, 0, hash.length);
                } catch (DigestException e) {
                    throw new IllegalStateException(e);
                }
                if (values.getValue().contains(looked)) {
                    found.add(new int[] {start, end});
                }
            }
        }
        return found;
    }

    /** The text with each of those values replaced by a note, and nothing else changed. */
    public String mask(String text) {
        List<int[]> found = in(text);
        return found.isEmpty() ? text : Secrets.replaced(text, List.of(), found, NOTE);
    }

    /** For each character of the text, and its end, the offset of its bytes in the text as UTF-8. */
    private static int[] byteOffsets(String text) {
        int[] at = new int[text.length() + 1];
        int bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            at[i] = bytes;
            char c = text.charAt(i);
            if (c < 0x80) {
                bytes++;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < text.length()
                    && Character.isLowSurrogate(text.charAt(i + 1))) {
                at[++i] = bytes; // never looked at: no word begins or ends inside a pair
                bytes += 4;
            } else {
                bytes += Character.isSurrogate(c) ? 1 : 3; // a lone half is written "?"
            }
        }
        at[text.length()] = bytes;
        return at;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
