package com.kvn.promptstore.highlight;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.kvn.promptstore.prompt.PromptThreads;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.support.AdvisoryLocks;
import com.kvn.promptstore.support.SearchTerms;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.NotFoundException;

/**
 * Highlights: passages of a chat marked to come back to, each with an optional note. The chat itself never changes; a
 * highlight is kept beside it and goes away with it.
 */
@Service
public class HighlightService {

    /** The longest passage one highlight holds (UTF-16 units). */
    public static final int MAX_QUOTE = 20_000;
    /** How much of the text before and after the passage is kept to find it again; longer context is cut. */
    public static final int MAX_CONTEXT = 64;
    public static final int MAX_NOTE = 10_000;
    public static final int MAX_PER_CHAT = 500;
    /** The lock a restore takes for its highlights, and a highlight added takes shared (see {@link AdvisoryLocks}). */
    private static final String ALL = "highlights";
    public static final int DEFAULT_SIZE = 20;
    public static final int MAX_SIZE = 100;
    /** The most highlights gathered for one note; more are refused, with what to do instead. */
    public static final int MOST_GATHERED = 1_000;
    /**
     * What a passage can be to its project besides a plain highlight: a decision, an open question, or a dead end (what
     * was tried or considered and ruled out, not to be tried again). Together they are the project's record.
     */
    public static final List<String> KINDS = List.of("decision", "question", "dead_end");
    /**
     * Blanking out a key also blanks out the pieces of it a highlight holds at its edges (its passage, or the text kept
     * around it, may start or end inside the key), down to this many characters; shorter pieces give nothing away.
     */
    static final int MIN_PIECE = 5;

    private final HighlightRepository repository;
    private final AdvisoryLocks locks;
    private final PromptThreads threads;

    HighlightService(HighlightRepository repository, AdvisoryLocks locks, PromptThreads threads) {
        this.repository = repository;
        this.locks = locks;
        this.threads = threads;
    }

    public List<Highlight> ofChat(long promptId) {
        requireChat(promptId);
        return repository.ofChat(promptId);
    }

    /**
     * What goes with these chats to an AI tool that finds or reads them: their marks, by chat (a chat with none isn't
     * there), each chat's in the order of its text; at most {@code most} of one chat, its decisions, open questions and
     * dead ends before its plain highlights; each passage cut to {@code cut} characters.
     */
    public Map<Long, List<ChatMark>> marksOf(Collection<Long> promptIds, int most, int cut) {
        return promptIds.isEmpty() ? Map.of() : repository.marksOf(promptIds, most, cut);
    }

    @Transactional
    public Highlight add(long promptId, HighlightRequest request) {
        Checked h = check(request.field(), request.quote(), request.prefix(), request.suffix(), request.position(),
                request.note());
        String kind = checkKind(request.kind());
        locks.lockShared(ALL); // a restore of a backup is waited for
        locks.lock("highlights:" + promptId); // one at a time per chat, so the limit holds
        requireChat(promptId);
        if (repository.countOfChat(promptId) >= MAX_PER_CHAT) {
            throw new BadRequestException("This chat already has " + MAX_PER_CHAT
                    + " highlights, the most one chat can have. Remove some to add new ones.");
        }
        return repository.insert(promptId, h.field(), h.quote(), h.prefix(), h.suffix(), h.position(), h.note(),
                kind);
    }

    /** Changes the note; an empty one takes it away. */
    @Transactional
    public Highlight changeNote(long id, String note) {
        if (repository.updateNote(id, checkNote(note)) == 0) {
            throw notFound(id);
        }
        return repository.find(id).orElseThrow(() -> notFound(id));
    }

    /**
     * Makes it a decision, an open question or a dead end, or a plain highlight (null or empty); its note stays.
     * Another kind starts it afresh: one that no longer held holds again.
     */
    @Transactional
    public Highlight changeKind(long id, String kind) {
        if (repository.updateKind(id, checkKind(kind)) == 0) {
            throw notFound(id);
        }
        return repository.find(id).orElseThrow(() -> notFound(id));
    }

    /**
     * Says a decision, an open question or a dead end no longer holds ({@code outdated} true: replaced or reversed,
     * answered, worth trying again), keeping when it first stopped holding, or that it holds again (false). The mark
     * and its chat stay; a plain highlight has nothing to stop holding.
     */
    @Transactional
    public Highlight markOutdated(long id, Boolean outdated) {
        if (outdated == null) {
            throw new BadRequestException("Say whether the mark still holds: outdated must be true (it no longer "
                    + "holds) or false (it holds again)");
        }
        if (repository.updateOutdated(id, outdated) == 0) {
            repository.find(id).orElseThrow(() -> notFound(id));
            throw new BadRequestException("A plain highlight can't stop holding: only a decision, an open question or "
                    + "a dead end can. Mark it as one of those first.");
        }
        return repository.find(id).orElseThrow(() -> notFound(id));
    }

    /**
     * Says these marks no longer hold, those that still did: a plain highlight, one that no longer held and one that
     * isn't there are passed over. The ids it changed, the smallest first (to say they hold again, for an undo).
     */
    @Transactional
    public List<Long> noLongerHold(Collection<Long> ids) {
        return ids.isEmpty() ? List.of() : repository.outdate(ids);
    }

    @Transactional
    public void remove(long id) {
        if (repository.delete(id) == 0) {
            throw notFound(id);
        }
    }

    /**
     * Every highlight, what still holds first, newest first: those of one workspace when {@code workspaceId} is set,
     * only those of the {@code kinds} given (none: every kind, plain ones too), and only those with every word or
     * "quoted phrase" of {@code q} in their passage or their note.
     */
    @Transactional(readOnly = true)
    public HighlightPage search(String q, Long workspaceId, List<String> kinds, Integer page, Integer size) {
        return search(q, workspaceId, kinds, page, size, false, true);
    }

    /**
     * As {@link #search}; {@code aiTools}: a search an AI tool makes, the workspaces hidden from it left out;
     * {@code outdated}: also the marks that no longer hold, after those that do (false: only what still holds).
     */
    @Transactional(readOnly = true)
    public HighlightPage search(String q, Long workspaceId, List<String> kinds, Integer page, Integer size,
            boolean aiTools, boolean outdated) {
        List<String> terms = wordsOf(q);
        List<String> only = kindsOf(kinds);
        int pageNumber = page == null ? 0 : Math.max(0, page);
        int pageSize = size == null || size <= 0 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        long total = repository.count(workspaceId, only, terms, aiTools, outdated);
        List<HighlightPage.Item> items = total == 0 ? List.of()
                : repository.page(workspaceId, only, terms, pageSize, (long) pageNumber * pageSize, aiTools, outdated);
        return new HighlightPage(items, total, pageNumber, pageSize);
    }

    /**
     * Every highlight the list finds with these words and of these kinds (none: every kind) in this workspace (null:
     * every workspace), also those that no longer hold unless {@code outdated} is false, for one note of them: the chat
     * asked first first, and in a chat the question's before the answer's, each by its place. More than
     * {@value #MOST_GATHERED} are refused.
     */
    public HighlightGather gather(String q, Long workspaceId, List<String> kinds, boolean outdated) {
        List<String> terms = wordsOf(q);
        List<String> only = kindsOf(kinds);
        long total = repository.count(workspaceId, only, terms, false, outdated);
        if (total > MOST_GATHERED) {
            throw new BadRequestException(String.format(Locale.ENGLISH, "These are %,d highlights, more than can be "
                    + "gathered at once (%,d). Add words or pick a workspace to gather fewer.", total, MOST_GATHERED));
        }
        List<HighlightPage.Item> items = total == 0 ? List.of()
                : repository.inReadingOrder(workspaceId, only, terms, outdated, MOST_GATHERED);
        return new HighlightGather(items, items.stream().map(HighlightPage.Item::promptId).distinct().count());
    }

    /**
     * The highlights of these kinds (none: every kind) in this chat's whole conversation (or session), wherever in it
     * they were marked: the chat asked first first, and in a chat the question's before the answer's; at most
     * {@value #MOST_GATHERED}. For "Continue in a new chat", which carries them over also from the questions left out.
     */
    @Transactional(readOnly = true)
    public HighlightGather ofConversation(long promptId, List<String> kinds) {
        List<String> only = kindsOf(kinds);
        List<Long> chats = threads.ids(promptId);
        if (chats.isEmpty()) {
            throw new NotFoundException("Prompt #" + promptId + " doesn't exist; it may have been deleted");
        }
        List<HighlightPage.Item> items = repository.inChats(chats, only, MOST_GATHERED);
        return new HighlightGather(items, items.stream().map(HighlightPage.Item::promptId).distinct().count());
    }

    /** The words looked for in the passages and their notes; a text longer than a search takes is refused. */
    private static List<String> wordsOf(String q) {
        String text = q == null ? "" : q;
        if (text.length() > SearchCriteria.MAX_QUERY) {
            throw new BadRequestException("The search text is too long (" + text.length() + " characters): use at most "
                    + SearchCriteria.MAX_QUERY + ". A few words of the passage or the note are enough to find it.");
        }
        return terms(text);
    }

    /**
     * Restores a highlight from a backup into the chat it was restored to, still holding or not as it was
     * ({@code outdatedAt}); false when that chat already has it (or has as many highlights as one chat can have).
     */
    @Transactional
    public boolean restore(long promptId, String field, String quote, String prefix, String suffix, Integer position,
            String note, String kind, Instant outdatedAt, Instant createdAt, Instant updatedAt) {
        Checked h = check(field, quote, prefix, suffix, position, note);
        // one lock for all of a restore's highlights (taken again, it is the same one), not one per chat: PostgreSQL's
        // lock table holds a few thousand (see AdvisoryLocks); a highlight added meanwhile waits for it
        locks.lock(ALL);
        if (repository.exists(promptId, h.field(), h.position(), h.quote())
                || repository.countOfChat(promptId) >= MAX_PER_CHAT) {
            return false;
        }
        Instant created = createdAt == null ? Instant.now() : createdAt;
        // a kind this version doesn't know (a backup from a newer one) keeps the highlight, as a plain one: holding
        String known = kind != null && KINDS.contains(kind) ? kind : null;
        repository.insert(promptId, h.field(), h.quote(), h.prefix(), h.suffix(), h.position(), h.note(), known,
                known == null ? null : outdatedAt, created,
                updatedAt == null || updatedAt.isBefore(created) ? created : updatedAt);
        return true;
    }

    /**
     * After keys were blanked out of a chat: each key ({@code values}' keys) becomes the same note in the chat's
     * highlights ({@code values}' values), in their passages, the text kept around them and their notes.
     */
    @Transactional
    public void blankOut(long promptId, Map<String, String> values) {
        for (Highlight h : repository.ofChat(promptId)) {
            String quote = h.quote();
            String prefix = h.prefix();
            String suffix = h.suffix();
            String note = h.note();
            for (Map.Entry<String, String> v : values.entrySet()) {
                quote = scrub(quote, v.getKey(), v.getValue());
                prefix = scrub(prefix, v.getKey(), v.getValue());
                suffix = scrub(suffix, v.getKey(), v.getValue());
                note = note == null || v.getKey().isEmpty() ? note : note.replace(v.getKey(), v.getValue());
            }
            if (!quote.equals(h.quote()) || !prefix.equals(h.prefix()) || !suffix.equals(h.suffix())
                    || (note != null && !note.equals(h.note()))) {
                repository.updateText(h.id(), quote, prefix, suffix, note);
            }
        }
    }

    /**
     * {@code text} with {@code value} replaced wherever it is, also where only a piece of it is: at the start of the text
     * (the value's end), at its end (the value's start), or the whole text when it lies inside the value. Pieces shorter
     * than {@value #MIN_PIECE} characters stay.
     */
    static String scrub(String text, String value, String replacement) {
        if (text == null || text.isEmpty() || value == null || value.isEmpty()) {
            return text;
        }
        String out = text.replace(value, replacement);
        if (out.equals(text) && out.length() >= MIN_PIECE && value.contains(out)) {
            return replacement;
        }
        for (int n = Math.min(value.length() - 1, out.length()); n >= MIN_PIECE; n--) {
            if (out.startsWith(value.substring(value.length() - n))) {
                out = replacement + out.substring(n);
                break;
            }
        }
        for (int n = Math.min(value.length() - 1, out.length()); n >= MIN_PIECE; n--) {
            if (out.endsWith(value.substring(0, n))) {
                out = out.substring(0, out.length() - n) + replacement;
                break;
            }
        }
        return out;
    }

    private record Checked(String field, String quote, String prefix, String suffix, int position, String note) {
    }

    private static Checked check(String field, String quote, String prefix, String suffix, Integer position,
            String note) {
        if (!"prompt".equals(field) && !"response".equals(field)) {
            throw new BadRequestException("Say where the passage is: field must be \"prompt\" or \"response\", not "
                    + (field == null ? "missing" : "\"" + Text.truncate(field, 40) + "\""));
        }
        if (quote == null || quote.isBlank()) {
            throw new BadRequestException("Choose the text to highlight: the passage (quote) is empty");
        }
        if (quote.length() > MAX_QUOTE) {
            throw new BadRequestException("A highlight can hold at most 20,000 characters (this passage has "
                    + String.format("%,d", quote.length()) + "): highlight a shorter passage");
        }
        if (position == null || position < 0) {
            throw new BadRequestException("Say where the passage starts: its position must be 0 or more");
        }
        Text.requireNoNul(quote, "The passage");
        String before = tail(prefix == null ? "" : prefix);
        String after = head(suffix == null ? "" : suffix);
        Text.requireNoNul(before, "The text before the passage");
        Text.requireNoNul(after, "The text after the passage");
        return new Checked(field, quote, before, after, position, checkNote(note));
    }

    /** "decision", "question", "dead_end", or null for a plain highlight (null or empty); anything else is refused. */
    static String checkKind(String kind) {
        if (kind == null || kind.isEmpty()) {
            return null;
        }
        if (!KINDS.contains(kind)) {
            throw new BadRequestException("A highlight is a \"decision\", an open \"question\", a \"dead_end\" or "
                    + "plain (no kind), not \"" + Text.truncate(kind, 40) + "\"");
        }
        return kind;
    }

    /**
     * The kinds a list keeps to, each given once or comma-separated ("decision,question,dead_end": the project's
     * record); none: every highlight. An unknown one is refused.
     */
    static List<String> kindsOf(List<String> kinds) {
        if (kinds == null) {
            return List.of();
        }
        List<String> named = kinds.stream().filter(k -> k != null).flatMap(k -> Arrays.stream(k.split(",")))
                .map(String::strip).filter(k -> !k.isEmpty()).distinct().toList();
        for (String kind : named) {
            if (!KINDS.contains(kind)) {
                throw new BadRequestException("Show the highlights that are a \"decision\", an open \"question\", a "
                        + "\"dead_end\" or several of them (\"decision,question,dead_end\"), not \""
                        + Text.truncate(kind, 40) + "\"");
            }
        }
        return named;
    }

    /** The note as written, or null for none (empty or only spaces); too long or with NUL is refused. */
    private static String checkNote(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        if (note.length() > MAX_NOTE) {
            throw new BadRequestException("A note can hold at most 10,000 characters (this one has "
                    + String.format("%,d", note.length()) + ")");
        }
        Text.requireNoNul(note, "The note");
        return note;
    }

    /** The last {@value #MAX_CONTEXT} UTF-16 units, one less when that would start inside a surrogate pair. */
    private static String tail(String s) {
        if (s.length() <= MAX_CONTEXT) {
            return s;
        }
        int from = s.length() - MAX_CONTEXT;
        return s.substring(Character.isLowSurrogate(s.charAt(from)) ? from + 1 : from);
    }

    /** The first {@value #MAX_CONTEXT} UTF-16 units, one less when that would end inside a surrogate pair. */
    private static String head(String s) {
        if (s.length() <= MAX_CONTEXT) {
            return s;
        }
        return s.substring(0, Character.isHighSurrogate(s.charAt(MAX_CONTEXT - 1)) ? MAX_CONTEXT - 1 : MAX_CONTEXT);
    }

    static List<String> terms(String q) {
        return SearchTerms.of(q);
    }

    private void requireChat(long promptId) {
        if (!repository.chatExists(promptId)) {
            throw new NotFoundException("Prompt #" + promptId + " doesn't exist; it may have been deleted");
        }
    }

    private static NotFoundException notFound(long id) {
        return new NotFoundException("Highlight #" + id + " doesn't exist; it may have been removed");
    }
}
