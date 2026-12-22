package com.kvn.promptstore.tagging;

import com.kvn.promptstore.support.Text;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Adds automatically extracted tags to the tags someone chose, and keeps track of which were added.
 * Chosen tags (from an AI tool, the Chrome extension or a person) always stay and come first; extracted tags fill up
 * to {@link #MAX_AUTO}, as long as the item has fewer than {@link #MAX_TOTAL} tags. Runs entirely on this PC.
 * Tagging is a convenience: if it fails, the item is still saved, with the chosen tags only.
 */
@Component
public class Tagging {

    private static final Logger log = LoggerFactory.getLogger(Tagging.class);

    /**
     * Bump when the extractor or its dictionary changes in a way that should re-tag saved items. 2: the link of a
     * picture stored here ("img", "jpg", "attachments") is no topic, nor "[image not imported]" ("imported").
     */
    public static final short VERSION = 2;
    /**
     * tagged_version of an item whose tags a person set by hand: never tagged automatically again (the backfill picks
     * rows below {@link #VERSION} only, and edits keep these tags as they are).
     */
    public static final short CHOSEN = Short.MAX_VALUE;
    static final int MAX_AUTO = 4;
    static final int MAX_TOTAL = 6;

    /** Where extracted tags come from: the dictionary extractor (tests swap it). */
    @FunctionalInterface
    interface Extractor {
        List<String> extract(String primary, String secondary, int max);
    }

    private final Extractor extractor;

    public Tagging() {
        this(new TagExtractor()::extract);
    }

    Tagging(Extractor extractor) {
        this.extractor = extractor;
    }

    /** The tags to store, which of them were added automatically, and the tagged_version to record. */
    public record Tags(List<String> all, List<String> auto, short version) {

        public Tags(List<String> all, List<String> auto) {
            this(all, auto, VERSION);
        }

        /** Tags a person set by hand. */
        public static Tags chosen(List<String> tags) {
            return new Tags(Text.normalizeTags(tags), List.of(), CHOSEN);
        }
    }

    /** What an item's row says about its tags today. */
    public record State(List<String> tags, List<String> auto, short version) {

        /** The tags someone chose: all of them for hand-set or never-tagged items, else those not added automatically. */
        public List<String> chosen() {
            return tags.stream().filter(t -> !auto.contains(t)).toList();
        }
    }

    /**
     * For an edit. Tags that differ from the current ones are the caller's own choice from now on. Tags left out, or
     * sent back unchanged (an edit form always sends them), leave the choice as it was: hand-set tags stay exactly as
     * they are; otherwise the automatic part is redone for the (possibly changed) text.
     */
    public Tags forEdit(List<String> given, State current, String primary, String secondary) {
        if (given != null && !Text.normalizeTags(given).equals(current.tags())) {
            return Tags.chosen(given);
        }
        if (current.version() == CHOSEN) {
            return new Tags(current.tags(), List.of(), CHOSEN);
        }
        return redo(current.tags(), current.auto(), primary, secondary);
    }

    /** For a new item: the given tags (normalised) plus extracted ones. */
    public Tags forNew(List<String> given, String primary, String secondary) {
        List<String> chosen = Text.normalizeTags(given);
        int room = Math.min(MAX_AUTO, MAX_TOTAL - chosen.size());
        if (room <= 0) {
            return new Tags(chosen, List.of());
        }
        return withAuto(chosen, room, extract(primary, secondary, room + chosen.size()));
    }

    /**
     * Redoes the automatic part of an item's tags, keeping every tag that wasn't added automatically. If the extractor
     * fails, the item keeps the tags it had, automatic ones included: a failure says nothing about them.
     */
    public Tags redo(List<String> tags, List<String> previousAuto, String primary, String secondary) {
        List<String> chosen = Text.normalizeTags(new State(tags, previousAuto, VERSION).chosen());
        int room = Math.min(MAX_AUTO, MAX_TOTAL - chosen.size());
        if (room <= 0) {
            return new Tags(chosen, List.of());
        }
        List<String> extracted;
        try {
            extracted = extractor.extract(primary, secondary, room + chosen.size());
        } catch (RuntimeException | StackOverflowError e) {
            log.warn("Automatic tagging failed; keeping the tags as they were", e);
            return new Tags(tags, previousAuto);
        }
        return withAuto(chosen, room, extracted);
    }

    /** The chosen tags and up to {@code room} of the extracted ones that aren't among them. */
    private static Tags withAuto(List<String> chosen, int room, List<String> extracted) {
        List<String> auto = new ArrayList<>();
        // ask for a few extra: some may already be among the chosen tags
        for (String tag : extracted) {
            if (auto.size() == room) {
                break;
            }
            if (!chosen.contains(tag)) {
                auto.add(tag);
            }
        }
        List<String> all = new ArrayList<>(chosen);
        all.addAll(auto);
        return new Tags(List.copyOf(all), List.copyOf(auto));
    }

    private List<String> extract(String primary, String secondary, int max) {
        try {
            return extractor.extract(primary, secondary, max);
        } catch (RuntimeException | StackOverflowError e) {
            // a backup must never be lost over its tags (a text the extractor can't read deeply enough included)
            log.warn("Automatic tagging failed; keeping the chosen tags only", e);
            return List.of();
        }
    }
}
