package com.kvn.promptstore.template;

import java.util.List;

/**
 * What a prompt file holds compared with the library: the preview, and after confirming, what was done (the same shape).
 * {@code overLimit}: those among {@code notImportable} left out only because the library is full.
 */
public record TemplateImport(List<Item> items, int added, int alreadyThere, int notImportable, int overLimit,
        int limit) {

    public enum Status {
        NEW,
        ALREADY_THERE,
        NOT_IMPORTABLE
    }

    /**
     * One prompt of the file: the name it has or gets, why it is not new or not imported (else null), and its text, to
     * be read before it becomes a slash command (null when it has none).
     */
    public record Item(String name, Status status, String reason, String text) {
    }
}
