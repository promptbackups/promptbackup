package com.kvn.promptstore.checklist;

import java.time.Instant;
import java.util.List;

/** What the checklists API gives. */
public final class ChecklistView {

    private ChecklistView() {
    }

    /**
     * An item as its answer shows it: done by its tick, else as the answer wrote it. A ticked item has
     * {@code tickedAt}; {@code tickedBy} is the AI tool that ticked it, by its name (null: its user did, or nobody).
     */
    public record Item(int position, String text, boolean done, String key, String tickedBy, Instant tickedAt) {
    }

    /** The checklist of one answer: how many items, how many not done, and the items in the answer's order. */
    public record Answer(long id, int total, int open, List<Item> items) {
    }

    /** An answer of the Checklists list, with where it is and what it answered. */
    public record Listed(long id, long workspaceId, String workspace, String question, String questionName,
            String conversationTitle, String model, Instant createdAt, int total, int open, List<Item> items) {
    }

    /** A page of the list: {@code total} answers in all. */
    public record Page(List<Listed> items, long total, int page, int size, long tookMs) {
    }

    /**
     * The sidebar's counts: items not done, the answers that have some, every answer with a checklist, and the answers
     * still to be read (saved before checklists were counted, or restored from a backup).
     */
    public record Summary(long open, long answers, long total, long pending) {
    }

    /**
     * An item ticked or unticked: its words, what it is now and how many of the answer's items are left;
     * {@code tickedBy} as for {@link Item}.
     */
    public record Ticked(long id, int position, String text, boolean done, int open, int total, String tickedBy) {
    }

    /** A tick: the item's key (from the checklist) and whether it is done. */
    public record TickRequest(String key, Boolean done) {
    }
}
