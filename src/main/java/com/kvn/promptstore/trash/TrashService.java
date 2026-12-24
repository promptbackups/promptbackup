package com.kvn.promptstore.trash;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.code.CodeService;
import com.kvn.promptstore.highlight.HighlightService;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.secret.SecretService;
import com.kvn.promptstore.support.AdvisoryLocks;
import com.kvn.promptstore.support.SearchTerms;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.NotFoundException;
import com.kvn.promptstore.workspace.Workspace;
import com.kvn.promptstore.workspace.WorkspaceService;

/**
 * Recently deleted: a deleted chat waits {@value #KEEP_DAYS} days before it is gone for good, so a slip can be undone.
 * Restoring gives it back as it was, under its own id, with its star, tags, times and highlights; the notes made from
 * it point at it again, and its code blocks and keys-and-passwords findings are read again from its text. When the
 * same chat was saved again meanwhile, the two become one: the restored one's star and highlights join it.
 */
@Service
public class TrashService {

    public static final int KEEP_DAYS = 30;
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;
    /**
     * A restore of up to this many chats reads their code blocks and keys again at once; a bigger one leaves that to
     * the background jobs, as a restore from a backup does (each chat costs a few milliseconds).
     */
    static final int READ_AT_ONCE = 100;

    private final TrashRepository repository;
    private final WorkspaceService workspaces;
    private final AdvisoryLocks locks;
    private final CodeService code;
    private final SecretService secrets;

    TrashService(TrashRepository repository, WorkspaceService workspaces, AdvisoryLocks locks, CodeService code,
            SecretService secrets) {
        this.repository = repository;
        this.workspaces = workspaces;
        this.locks = locks;
        this.code = code;
        this.secrets = secrets;
    }

    /** How many chats are in the bin, and for how long a deleted chat is kept. */
    public record Summary(long count, int keepDays) {
    }

    /**
     * Moves the chats into the bin; null, repeated and unknown ids are skipped.
     *
     * @return how many chats were moved
     */
    @Transactional
    public int moveIn(List<Long> ids) {
        List<Long> clean = clean(ids);
        return clean.isEmpty() ? 0 : repository.moveIn(clean);
    }

    @Transactional(readOnly = true)
    public Summary summary() {
        return new Summary(repository.count(List.of()), KEEP_DAYS);
    }

    /** How many deleted chats the bin's search finds, and the ids of the first ones, last deleted first. */
    public record Ids(long total, List<Long> ids) {
    }

    /** The deleted chats that have every word or "quoted phrase" of {@code q} in the question or the answer. */
    @Transactional(readOnly = true)
    public TrashPage page(String q, Integer page, Integer size) {
        List<String> terms = terms(q);
        int pageNumber = page == null ? 0 : Math.max(0, page);
        int pageSize = size == null || size <= 0 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        long total = repository.count(terms);
        List<TrashPage.Item> items = total == 0 ? List.of()
                : repository.page(terms, pageSize, (long) pageNumber * pageSize, KEEP_DAYS);
        return new TrashPage(items, total, pageNumber, pageSize, KEEP_DAYS);
    }

    /**
     * Every deleted chat the same search finds, not only one page, to restore them all at once: how many, and the
     * first {@code limit} of them (none, zero or less, or more than {@value PromptService#MAX_MATCHING}:
     * {@value PromptService#MAX_MATCHING}), last deleted first.
     */
    @Transactional(readOnly = true)
    public Ids ids(String q, Integer limit) {
        List<String> terms = terms(q);
        int most = limit == null || limit <= 0 ? PromptService.MAX_MATCHING : Math.min(limit, PromptService.MAX_MATCHING);
        long total = repository.count(terms);
        return new Ids(total, total == 0 ? List.of() : repository.ids(terms, most));
    }

    private static List<String> terms(String q) {
        String text = q == null ? "" : q;
        if (text.length() > SearchCriteria.MAX_QUERY) {
            throw new BadRequestException("The search text is too long (" + text.length() + " characters): use at most "
                    + SearchCriteria.MAX_QUERY + ". A few words of the question or the answer are enough to find it.");
        }
        return SearchTerms.of(text);
    }

    /**
     * Brings the chats back; an id that isn't in the bin (restored or deleted for good a moment ago) is listed as
     * missing. Null and repeated ids are skipped.
     */
    @Transactional
    public RestoreResult restore(List<Long> ids) {
        List<Long> clean = clean(ids);
        if (clean.isEmpty()) {
            return new RestoreResult(List.of(), List.of());
        }
        Map<Long, TrashRepository.Deleted> taken = repository.takeOut(clean).stream()
                .collect(Collectors.toMap(TrashRepository.Deleted::id, Function.identity()));
        boolean readNow = taken.size() <= READ_AT_ONCE;
        // workspaces looked up once per restore, made in the chats' order
        Map<String, Workspace> places = places(clean.stream().map(taken::get).filter(Objects::nonNull).toList());
        // their chats held before any comes back: a save of the same chat waits, and so does a restore of a backup
        // (one lock per workspace, not per chat: PostgreSQL's lock table holds a few thousand, see AdvisoryLocks)
        locks.chatsOf(places.values().stream().map(Workspace::id).toList());
        List<RestoreResult.Restored> restored = new ArrayList<>();
        List<Long> readLater = new ArrayList<>();
        List<Long> missing = new ArrayList<>();
        for (Long id : clean) {
            TrashRepository.Deleted chat = taken.get(id);
            if (chat == null) {
                missing.add(id);
                continue;
            }
            RestoreResult.Restored back = putBack(chat, places.get(place(chat)), readNow);
            if (!readNow && !back.merged()) {
                readLater.add(back.id());
            }
            restored.add(back);
        }
        repository.readAgainLater(readLater);
        return new RestoreResult(restored, missing);
    }

    @Transactional
    public void deleteForever(long id) {
        if (repository.deleteForever(id) == 0) {
            throw new NotFoundException("Chat #" + id + " isn't in Recently deleted: it was restored or deleted for good");
        }
    }

    /** Deletes every chat in the bin for good; returns how many. */
    @Transactional
    public int empty() {
        return repository.empty();
    }

    /** Deletes for good the chats deleted more than {@value #KEEP_DAYS} days ago; returns how many. */
    @Transactional
    public int purge() {
        return repository.deleteOlderThan(KEEP_DAYS);
    }

    /**
     * Where the chats go back to: each its own workspace, else one of its workspace's name (made on first use, the
     * names locked in one order, so two restores never wait for each other in a circle).
     */
    private Map<String, Workspace> places(Collection<TrashRepository.Deleted> chats) {
        Map<String, Workspace> places = new HashMap<>();
        Map<String, String> byName = new LinkedHashMap<>();
        for (TrashRepository.Deleted chat : chats) {
            String key = place(chat);
            if (!places.containsKey(key) && !byName.containsKey(key)) {
                Optional.ofNullable(chat.workspaceId()).flatMap(workspaces::findById).ifPresentOrElse(
                        ws -> places.put(key, ws), () -> byName.put(key, chat.workspace()));
            }
        }
        byName.values().stream().map(name -> workspaces.lockKey(null, name)).distinct().sorted().forEach(locks::lock);
        byName.forEach((key, name) -> places.put(key, workspaces.findOrCreate(name)));
        return places;
    }

    private static String place(TrashRepository.Deleted chat) {
        return chat.workspaceId() + "/" + chat.workspace();
    }

    /**
     * A chat sync created in the cloud that was then saved there by hand too, or that a restored one of the person's
     * joins, is theirs: "Remove the cloud copy" leaves it, and with a sync id of its own now, so does whatever the
     * computer that sent it edits or deletes later.
     */
    public void keepAsSavedHere(long promptId) {
        repository.keepAsSavedHere(promptId);
    }

    /** Puts one chat back; {@code readNow}: read its code blocks and keys now, not in the background. */
    private RestoreResult.Restored putBack(TrashRepository.Deleted chat, Workspace ws, boolean readNow) {
        locks.chat(ws.id(), chat.contentHash()); // held already (restore): the locks a save of this chat takes
        if (repository.putBack(chat, ws.id())) {
            if (readNow) {
                code.index(chat.id(), chat.response());
                secrets.index(chat.id(), chat.prompt(), chat.response());
            }
            putBackExtras(chat, chat.id());
            return new RestoreResult.Restored(chat.id(), chat.id(), ws.id(), ws.name(), false);
        }
        // the same question and answer were saved again after the delete: keep that chat, add what this one had
        long same = repository.sameChat(ws.id(), chat.contentHash())
                .orElseThrow(() -> new IllegalStateException("Chat #" + chat.id() + " could not be put back"));
        if (!chat.syncMade()) {
            repository.keepAsSavedHere(same);
        }
        if (chat.starredAt() != null) {
            repository.star(same, chat.starredAt(), chat.starRank());
        }
        putBackExtras(chat, same);
        return new RestoreResult.Restored(chat.id(), same, ws.id(), ws.name(), true);
    }

    /** The chat's highlights and the notes made from it, on the chat it came back as. */
    private void putBackExtras(TrashRepository.Deleted chat, long promptId) {
        if (!"[]".equals(chat.highlights())) {
            repository.putBackHighlights(promptId, chat.highlights(), HighlightService.MAX_PER_CHAT);
        }
        repository.linkNotes(promptId, chat.noteIds());
    }

    private static List<Long> clean(List<Long> ids) {
        return ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
    }
}
