package com.kvn.promptstore.prompt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.web.BadRequestException;

/**
 * Tag selected: adds tags to many chats at once and takes others off. A chat whose tags change is then tagged by hand,
 * as an edit of its tags makes it: the tags it had stay, all of them chosen, and none is worked out for it again.
 */
@Service
public class PromptTagger {

    /** The most chats one call changes; a bigger selection goes in rounds. */
    public static final int MAX_CHATS = 1000;

    private final PromptRepository repository;

    PromptTagger(PromptRepository repository) {
        this.repository = repository;
    }

    /**
     * What changed: how many chats, and which chats each tag went on ({@code added}) or came off ({@code removed}),
     * so the same call the other way round undoes it.
     */
    public record TagResult(int changed, Map<String, List<Long>> added, Map<String, List<Long>> removed) {
    }

    /** A tag and how many of the chats given have it. */
    public record TagCount(String tag, long count) {
    }

    /**
     * The tags of exactly these chats (at most {@value PromptService#MAX_MATCHING}), the most used first; with
     * {@code wholeThread}, of each one's whole conversation (or session).
     */
    @Transactional(readOnly = true)
    public List<TagCount> summary(List<Long> ids, boolean wholeThread) {
        List<Long> wanted = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        if (wanted.isEmpty()) {
            throw new BadRequestException("Pick at least one chat");
        }
        if (wholeThread) {
            wanted = withThreads(wanted);
        }
        if (wanted.size() > PromptService.MAX_MATCHING) {
            throw new BadRequestException(String.format(Locale.ROOT, "At most %,d chats at a time",
                    PromptService.MAX_MATCHING));
        }
        return repository.tagCounts(wanted);
    }

    /**
     * Adds {@code add} to the chats that lack them and takes {@code remove} off; chats that are gone are left out. With
     * {@code wholeThread}, each chat with the rest of its conversation (or session), however long (at most
     * {@value PromptMover#MAX_WITH_THREADS} in all).
     */
    @Transactional
    public TagResult tag(List<Long> ids, List<String> add, List<String> remove, boolean wholeThread) {
        List<Long> wanted = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        if (wanted.isEmpty()) {
            throw new BadRequestException("Pick at least one chat to tag");
        }
        if (wholeThread) {
            wanted = withThreads(wanted);
        } else if (wanted.size() > MAX_CHATS) {
            throw new BadRequestException(String.format(Locale.ROOT,
                    "Tags change on at most %,d chats at a time; do the rest in a second go", MAX_CHATS));
        }
        List<String> adding = Text.normalizeTags(add);
        List<String> removing = Text.normalizeTags(remove);
        if (adding.isEmpty() && removing.isEmpty()) {
            throw new BadRequestException("Name a tag to add or to take off");
        }
        for (String tag : adding) {
            if (removing.contains(tag)) {
                throw new BadRequestException("\"" + tag + "\" can't be added and taken off at once");
            }
        }
        Map<String, List<Long>> added = new LinkedHashMap<>();
        Map<String, List<Long>> removed = new LinkedHashMap<>();
        adding.forEach(tag -> added.put(tag, new ArrayList<>()));
        removing.forEach(tag -> removed.put(tag, new ArrayList<>()));
        int changed = 0;
        for (PromptRepository.TagRow row : repository.tagsForUpdate(wanted)) {
            List<String> next = new ArrayList<>(row.tags());
            next.removeAll(removing);
            adding.stream().filter(tag -> !next.contains(tag)).forEach(next::add);
            List<String> kept = Text.normalizeTags(next); // no more than a chat may have
            if (kept.equals(row.tags())) {
                continue;
            }
            repository.setChosenTags(row.id(), kept);
            changed++;
            adding.stream().filter(tag -> !row.tags().contains(tag) && kept.contains(tag))
                    .forEach(tag -> added.get(tag).add(row.id()));
            removing.stream().filter(tag -> row.tags().contains(tag)).forEach(tag -> removed.get(tag).add(row.id()));
        }
        return new TagResult(changed, added, removed);
    }

    /** Each chat with the rest of its conversation (or session); a chat on its own stays itself. */
    private List<Long> withThreads(List<Long> ids) {
        java.util.Set<Long> all = new java.util.LinkedHashSet<>();
        for (long id : ids) {
            List<Long> thread = repository.threadIds(id);
            all.addAll(thread.isEmpty() ? List.of(id) : thread);
            if (all.size() > PromptMover.MAX_WITH_THREADS) {
                throw new BadRequestException(String.format(Locale.ROOT,
                        "That is more than %,d chats with their conversations: pick fewer",
                        PromptMover.MAX_WITH_THREADS));
            }
        }
        return List.copyOf(all);
    }
}
