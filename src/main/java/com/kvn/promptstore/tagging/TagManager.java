package com.kvn.promptstore.tagging;

import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.NotFoundException;

/**
 * Manage tags: every tag in use, and a tag renamed (or merged into one in use) or deleted in every chat and note. A
 * chat or note whose tags change is tagged by hand from then on, as an edit of its tags makes it. Chats in Recently
 * deleted keep the tags they had.
 */
@Service
public class TagManager {

    private final TagRepository repository;

    TagManager(TagRepository repository) {
        this.repository = repository;
    }

    /** A tag and how many chats and notes have it. */
    public record TagUse(String tag, long chats, long notes) {
    }

    /** How many chats and notes changed, and whether the new name was in use already (the two became one). */
    public record TagChange(int chats, int notes, boolean merged) {
    }

    /** Every tag in use, the most used first, then A to Z. */
    @Transactional(readOnly = true)
    public List<TagUse> list() {
        return repository.uses();
    }

    /** Renames {@code from} to {@code to} everywhere, in its place; where {@code to} is there already, it goes. */
    @Transactional
    public TagChange rename(String from, String to) {
        String old = one(from, "Name the tag to rename");
        String name = one(to, "Give the tag its new name");
        if (old.equals(name)) {
            throw new BadRequestException("\"" + old + "\" is its name already");
        }
        boolean merged = repository.inUse(name);
        int chats = repository.rename("prompt_entry", old, name);
        int notes = repository.rename("note", old, name);
        if (chats + notes == 0) {
            throw notFound(old);
        }
        return new TagChange(chats, notes, merged);
    }

    /** Takes {@code tag} off every chat and note; they stay as they are otherwise. */
    @Transactional
    public TagChange delete(String tag) {
        String old = one(tag, "Name the tag to delete");
        int chats = repository.delete("prompt_entry", old);
        int notes = repository.delete("note", old);
        if (chats + notes == 0) {
            throw notFound(old);
        }
        return new TagChange(chats, notes, false);
    }

    /** One tag as tags are kept: trimmed, in lower case. */
    private static String one(String tag, String missing) {
        List<String> clean = Text.normalizeTags(tag == null ? List.of() : List.of(tag));
        if (clean.isEmpty()) {
            throw new BadRequestException(missing);
        }
        return clean.get(0);
    }

    private static NotFoundException notFound(String tag) {
        return new NotFoundException("No chat or note has the tag \"" + tag + "\"");
    }
}
