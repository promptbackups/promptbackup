package com.kvn.promptstore.chatimport;

import java.util.List;

/**
 * Whether a chat saved by an earlier import of some parts of a download is the one this import has, and which of the two
 * holds more of its pictures and voice clips. It is the same chat only when every line of words is the same, in order,
 * and every picture both hold is the same one; a marker line stands where either lacked the picture, and a voice clip
 * that one lacked is simply not there.
 */
final class SplitChat {

    enum Holds {
        /** Not the same chat, or each holds a picture the other lacks. */
        DIFFERENT,
        /** Nothing this import has is missing from the saved chat. */
        AS_MUCH,
        /** This import has pictures or voice clips the saved chat lacks. */
        LESS
    }

    private static final String PICTURE = "![";
    private static final String STORED = "](/api/attachments/";

    private SplitChat() {
    }

    /** What the saved chat holds, compared with this import's version of it. */
    static Holds compare(String savedPrompt, String savedResponse, ChatExchange now) {
        boolean[] more = new boolean[2]; // [0] the saved chat lacks something, [1] this import does
        if (!same(savedPrompt, now.prompt(), more) || !same(savedResponse, now.response(), more)
                || more[0] && more[1]) {
            return Holds.DIFFERENT;
        }
        return more[0] ? Holds.LESS : Holds.AS_MUCH;
    }

    private static boolean same(String saved, String now, boolean[] more) {
        List<String> a = lines(saved);
        List<String> b = lines(now);
        int i = 0;
        int j = 0;
        while (i < a.size() || j < b.size()) {
            String x = i < a.size() ? a.get(i) : null;
            String y = j < b.size() ? b.get(j) : null;
            if (x != null && x.equals(y)) {
                i++;
                j++;
            } else if (ChatExchange.IMAGE.equals(x) && isPicture(y)) {
                more[0] = true;
                i++;
                j++;
            } else if (ChatExchange.IMAGE.equals(y) && isPicture(x)) {
                more[1] = true;
                i++;
                j++;
            } else if (isVoice(y)) {
                more[0] = true;
                j++;
            } else if (isVoice(x)) {
                more[1] = true;
                i++;
            } else {
                return false;
            }
        }
        return true;
    }

    private static List<String> lines(String text) {
        return text == null ? List.of() : text.lines().filter(line -> !line.isBlank()).toList();
    }

    private static boolean isStored(String line) {
        return line != null && line.startsWith(PICTURE) && line.contains(STORED) && line.endsWith(")");
    }

    private static boolean isVoice(String line) {
        return isStored(line) && (line.startsWith(PICTURE + ChatGptExport.SAID + STORED)
                || line.startsWith(PICTURE + ChatGptExport.SPOKEN + STORED));
    }

    private static boolean isPicture(String line) {
        return isStored(line) && !isVoice(line);
    }
}
