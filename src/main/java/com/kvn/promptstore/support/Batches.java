package com.kvn.promptstore.support;

/**
 * How much of the chats the background jobs (the code library, the keys and passwords check, the checklists) read at
 * a time. A chat can hold a hundred million characters (one restored from a backup, say): read 200 at a time, a few such
 * chats ran the service out of memory on every start, and it restarted for ever (PBACKUP-30). So a batch is at most
 * {@link #BYTES} of text as stored, a bigger chat is read on its own, and of each text the code library, the keys and
 * passwords check and the checklists read the first {@link #MAX_CHARS} characters ({@link #head}), wherever it comes
 * from: as it is saved, edited or read in the background.
 */
public final class Batches {

    /** The most text one batch reads, in bytes as stored; a chat bigger than that is a batch of its own. */
    public static final long BYTES = 16L << 20;

    /** The most characters of one text (a prompt, an answer) the code library, the keys check and checklists read. */
    public static final int MAX_CHARS = 8_000_000;

    private Batches() {
    }

    /** The first {@link #MAX_CHARS} characters of the text (one fewer rather than half a character); null stays null. */
    public static String head(String text) {
        if (text == null || text.length() <= MAX_CHARS) {
            return text;
        }
        int end = Character.isHighSurrogate(text.charAt(MAX_CHARS - 1)) ? MAX_CHARS - 1 : MAX_CHARS;
        return text.substring(0, end);
    }

    /**
     * SQL for the ids of the next batch: of up to a limit of rows of {@code table} where {@code pending} holds, by id,
     * as many as fit in {@link #BYTES} of the texts in the columns {@code texts}, and always the first. The sizes come
     * from the stored values' headers, so nothing is unpacked to choose. Its parameters: those of {@code pending}, then
     * the limit. The names are the callers' constants, never input.
     */
    public static String nextIds(String table, String pending, String... texts) {
        StringBuilder size = new StringBuilder();
        for (String text : texts) {
            size.append(size.isEmpty() ? "" : " + ").append("coalesce(octet_length(").append(text).append("), 0)");
        }
        return "select id from (select id, row_number() over (order by id) as n, sum(" + size
                + ") over (order by id rows between unbounded preceding and current row) as upto from (select id, "
                + String.join(", ", texts) + " from " + table + " where " + pending + " order by id limit ?) w) s "
                + "where n = 1 or upto <= " + BYTES;
    }
}
