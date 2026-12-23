package com.kvn.promptstore.chatimport;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The name of one part of a split ChatGPT download ({@code Conversations_…-chatgpt-0001-part-0002.zip}): what comes
 * before "-part-", and its number. A browser's " (1)" for a second copy is left out.
 */
record PartName(String download, int number, int digits) {

    private static final Pattern PART = Pattern.compile("(.*)-part-(\\d{1,6})(?: ?\\(\\d+\\))?\\.zip",
            Pattern.CASE_INSENSITIVE);

    /** Null for a name that is no part's. */
    static PartName of(String name) {
        if (name == null) {
            return null;
        }
        Matcher m = PART.matcher(name);
        return m.matches() ? new PartName(m.group(1), Integer.parseInt(m.group(2)), m.group(2).length()) : null;
    }

    boolean sameDownload(PartName other) {
        return other != null && download.equalsIgnoreCase(other.download);
    }

    /** The file name of part {@code n} of this download. */
    String part(int n) {
        return download + "-part-" + String.format(Locale.ROOT, "%0" + digits + "d", n) + ".zip";
    }
}
