package com.kvn.promptstore.prompt;

import com.kvn.promptstore.checklist.ChecklistService;
import com.kvn.promptstore.code.CodeService;
import com.kvn.promptstore.secret.SaveRules;
import com.kvn.promptstore.secret.SecretService;
import com.kvn.promptstore.tagging.Tagging;
import com.kvn.promptstore.trash.TrashService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import com.kvn.promptstore.search.PageDto;
import com.kvn.promptstore.search.PageResult;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.search.SearchMode;
import com.kvn.promptstore.search.SearchScope;
import com.kvn.promptstore.search.SearchTarget;
import com.kvn.promptstore.search.Snippets;
import com.kvn.promptstore.search.SortOrder;
import com.kvn.promptstore.search.TextSearchSql;
import com.kvn.promptstore.support.AdvisoryLocks;
import com.kvn.promptstore.support.SearchTerms;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.ConflictException;
import com.kvn.promptstore.web.NotFoundException;
import com.kvn.promptstore.workspace.Workspace;
import com.kvn.promptstore.workspace.WorkspaceService;

/**
 * Stores exchanges verbatim (prompt/response are never trimmed or normalised) and deduplicates identical
 * prompt+response pairs per workspace. Metadata is trimmed and truncated (model 128, source 64, conversation 255).
 */
@Service
public class PromptService {

    private static final Logger log = LoggerFactory.getLogger(PromptService.class);

    public static final int PROMPT_PREVIEW = 300;
    /** The most exchanges "find in this conversation" lists (it counts them all). */
    public static final int FIND_LIMIT = 200;
    /** The longest name a conversation may have (an imported one is cut to it). */
    public static final int MAX_CONVERSATION_TITLE = 200;
    /** The longest name of a chapter, in characters as people count them. */
    public static final int MAX_CHAPTER = 200;
    /** The longest name of a question, in characters as people count them: as long as a chapter's. */
    public static final int MAX_QUESTION_NAME = MAX_CHAPTER;
    /** How far ahead a reminder may be set, in years. */
    public static final int REMIND_YEARS = 10;
    /** The most chats the reminders list shows (it counts them all): people set reminders one at a time. */
    public static final int REMINDERS_MOST = 500;
    /**
     * How many characters of questions and answers one part of a conversation read in full holds, unless asked for
     * more or fewer within the bounds: about 8,000 tokens, below what AI tools take from a tool at once.
     */
    public static final int CONVERSATION_PART = 30_000;
    public static final int CONVERSATION_PART_MIN = 1_000;
    /** The most conversations pinned for AI tools that they list. */
    public static final int PINNED_MOST = 100;
    /** The most chats pinned for AI tools read to find those conversations. */
    static final int PINNED_CHATS_MOST = 5_000;
    /** The longest name of a pinned conversation, as AI tools list it. */
    public static final int PINNED_NAME = 80;
    public static final int CONVERSATION_PART_MAX = 60_000;
    /** The most questions one part holds, however short they are. */
    static final int CONVERSATION_PART_MOST = 50;
    /** Questions a conversation's outline lists at most (its total still counts them all). */
    public static final int CONVERSATION_OUTLINE_MOST = 5_000;
    /** Questions of a conversation read at most to split it into chapters: the first ones. */
    public static final int CHAPTER_SPLIT_MOST = 1_000;
    /** The width of a found answer's snippet, and the time all the snippets of one find may take together. */
    static final int FIND_SNIPPET = 200;
    private static final long FIND_SNIPPETS_NANOS = 1_000_000_000L;
    public static final int RESPONSE_PREVIEW = 700;
    public static final int MAX_MODEL = 128;
    public static final int MAX_SOURCE = 64;
    public static final int MAX_CONVERSATION = 255;
    public static final String DEFAULT_SOURCE = "manual";
    /** The most chats one "select all results" takes: a bigger search is acted on in rounds. */
    public static final int MAX_MATCHING = 10_000;
    /**
     * The fewest characters besides white space a question needs to be the same question as another ("Compare
     * answers", the recap's most asked question): "continue" has 8, and means something else in every chat.
     */
    public static final int SAME_QUESTION_MIN = 16;

    /** Total time allowed for building one page of window snippets. */
    static final long SNIPPET_BUDGET_NANOS = 300_000_000L;

    private final PromptRepository repository;
    private final WorkspaceService workspaces;
    private final AdvisoryLocks locks;
    private final Tagging tagging;
    private final CodeService code;
    private final SecretService secrets;
    private final SaveRules rules;
    private final ChecklistService checklists;
    private final TrashService trash;
    private final TransactionTemplate readOnly;
    private final TransactionTemplate writes;
    private final ApplicationEventPublisher events;

    PromptService(PromptRepository repository, WorkspaceService workspaces, AdvisoryLocks locks,
            PlatformTransactionManager transactionManager, Tagging tagging, CodeService code, SecretService secrets,
            ChecklistService checklists, TrashService trash, ApplicationEventPublisher events, SaveRules rules) {
        this.repository = repository;
        this.workspaces = workspaces;
        this.locks = locks;
        this.tagging = tagging;
        this.code = code;
        this.secrets = secrets;
        this.rules = rules;
        this.checklists = checklists;
        this.trash = trash;
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.writes = new TransactionTemplate(transactionManager);
        this.events = events;
    }

    @Transactional
    public BackupResult backup(PromptInput in) {
        return backup(in, DEFAULT_SOURCE);
    }

    /**
     * Saves the exchange; an identical prompt+response already in the workspace is reported as a duplicate.
     * Concurrent identical calls serialise on advisory locks (workspace name, then the workspace's chats shared and
     * the content identity, see {@link AdvisoryLocks}) and converge on one row; a restore into the workspace is waited
     * for; the unique constraint with {@code ON CONFLICT DO NOTHING} remains the final guard.
     */
    @Transactional
    public BackupResult backup(PromptInput in, String defaultSource) {
        BackupResult result = save(in, defaultSource);
        if (result.duplicate()) {
            trash.keepAsSavedHere(result.id()); // saved here by hand too, whoever made it first
        }
        return result;
    }

    /** Sync's own save: finding the chat there already leaves it whose it was. */
    @Transactional
    public BackupResult backupFromSync(PromptInput in) {
        return save(in, DEFAULT_SOURCE);
    }

    private BackupResult save(PromptInput in, String defaultSource) {
        validate(in, "");
        rules.requireRoom();
        in = cleaned(in); // before the hash, so the same chat again is still the same chat
        Workspace found = workspaces.resolve(in.workspaceId(), in.workspace(), null);
        String response = in.response() == null ? "" : in.response();
        String hash = Text.sha256(in.prompt(), response);
        locks.chat(found.id(), hash);
        Workspace ws = workspaces.fillPath(found, in.workspacePath()); // written only once its chats are held
        String source = Optional.ofNullable(Text.meta(in.source(), MAX_SOURCE)).orElse(defaultSource);

        // the given tags plus tags worked out from the prompt and answer (on this PC)
        Tagging.Tags tags = tagging.forNew(in.tags(), in.prompt(), response);
        String conversation = Text.meta(in.conversationId(), MAX_CONVERSATION);
        String title = conversation == null ? null : name(in.conversationTitle());
        // a conversation has one name: a chat that comes without one takes its conversation's
        String named = title != null || conversation == null ? title
                : repository.conversationTitle(ws.id(), conversation).orElse(null);
        Optional<Long> inserted = repository.insertIfAbsent(ws.id(), in.prompt(), response,
                Text.meta(in.model(), MAX_MODEL), source, conversation, named, tags, hash, in.capturedAt());
        if (title != null) {
            // and a name that comes with one reaches the chats of the conversation that have none (saved before
            // titles were kept, or by a tool that sends the name with one message only); a name someone chose stays
            repository.fillConversationTitles(ws.id(), conversation, title);
        }
        if (inserted.isPresent()) {
            rules.requireChatRoom(); // only a new chat: the same one again is still reported as a duplicate
            if (ws.archivedAt() != null) {
                workspaces.bringBack(ws.id()); // the work goes on there: back in the sidebar's list
            }
            code.index(inserted.get(), response); // the code library, in the same transaction
            secrets.index(inserted.get(), in.prompt(), response); // keys and passwords pasted into it
            checklists.index(inserted.get(), response); // its to-do lists, to tick off
            return BackupResult.created(inserted.get(), ws.id(), ws.name());
        }
        long existing = repository.findIdByHash(ws.id(), hash).orElseThrow();
        return BackupResult.duplicate(existing, ws.id(), ws.name());
    }

    private PromptInput cleaned(PromptInput in) {
        return new PromptInput(in.workspace(), in.workspaceId(), rules.clean(in.prompt()), rules.clean(in.response()),
                in.model(), in.source(), in.tags(), in.conversationId(), in.capturedAt(), in.workspacePath(),
                rules.clean(in.conversationTitle()));
    }

    /** Validates every item first (errors name the index), then stores all of them in one transaction. */
    @Transactional
    public BulkImportResult bulkImport(List<PromptInput> items) {
        if (items == null || items.isEmpty()) {
            throw new BadRequestException("Nothing to import: the list of prompts (items) is empty");
        }
        for (int i = 0; i < items.size(); i++) {
            PromptInput item = items.get(i);
            validate(item, "items[" + i + "].");
            if (item.workspaceId() != null && workspaces.findById(item.workspaceId()).isEmpty()) {
                throw new BadRequestException("items[" + i + "]: workspace #" + item.workspaceId() + " doesn't exist");
            }
        }
        // Lock every workspace, then their chats, in one global order before touching rows: two batches naming the
        // same workspaces in a different order would otherwise deadlock on the advisory locks. One lock per workspace,
        // not per chat: PostgreSQL's lock table holds a few thousand (see AdvisoryLocks)
        items.stream().map(in -> workspaces.lockKey(in.workspaceId(), in.workspace())).distinct().sorted()
                .forEach(locks::lock);
        locks.chatsOf(items.stream().map(in -> workspaces.resolve(in.workspaceId(), in.workspace(), null).id())
                .toList());
        List<BackupResult> results = new ArrayList<>();
        for (PromptInput item : items) {
            results.add(backup(item, DEFAULT_SOURCE));
        }
        long duplicates = results.stream().filter(BackupResult::duplicate).count();
        return new BulkImportResult(items.size(), (int) (items.size() - duplicates), (int) duplicates, results);
    }

    /**
     * A chat that may be the exchange an import is saving; {@code ours}: this import's conversation's already (saved
     * by it, or an AI tool's chat it took before), else an AI tool's chat to {@link #claim} first; {@code sameAnswer}:
     * it holds the exchange's answer word for word.
     */
    public record SavedChat(long id, boolean ours, boolean sameAnswer) {
    }

    /**
     * The chats of the workspace asking this question, saved from {@code from} up to (not including) {@code until}: an
     * import's way to see an exchange it is saving already there. That is a chat the importing AI tool saved itself
     * while the exchange ran, its source starting with {@code tools} or being {@code unnamed} (see
     * {@link com.kvn.promptstore.chatimport.ChatService#tools}; never one of the {@code imports}), that no other
     * imported request took; or one this import ({@code source}) saved or took before for the same
     * {@code conversation}; whatever the question's length. Another AI tool's answer to the same question, a chat added
     * by hand and a chat another import or export saved are never one: a second copy is better than an answer lost.
     * Best first: the conversation's own, then the one with the same {@code response}, then the one saved nearest the
     * exchange's {@code end}.
     */
    public List<SavedChat> savedDuring(String workspace, String prompt, String response, java.time.Instant from,
            java.time.Instant until, java.time.Instant end, java.util.Collection<String> imports, String source,
            String conversation, String tools, String unnamed) {
        if (workspace == null || prompt == null || !until.isAfter(from)) {
            return List.of();
        }
        String name = workspace.strip(); // as resolve() names it
        return readOnly.execute(status -> repository.savedDuring(name, prompt, response, from, until, end, imports,
                source, conversation, tools, unnamed));
    }

    /**
     * Makes a chat stand for a request of this import's {@code conversation}, so no request of another session takes it
     * too, in a later part or import: whether it does now (false when another request's already, or the chat is one
     * an import saved, one of the {@code imports}, or another AI tool's own, its source matching {@code others} in
     * lower case (see {@link com.kvn.promptstore.chatimport.ChatService#otherTools}), which that tool's import must
     * still find). The chat itself doesn't change.
     */
    public boolean claim(long id, java.util.Collection<String> imports, String others, String source,
            String conversation) {
        return conversation != null && repository.claim(id, imports, others, source, conversation);
    }

    /** The workspace an import ({@code source}) put this conversation's chats in, if it did. */
    public Optional<String> conversationWorkspace(String source, String conversation) {
        if (source == null || conversation == null) {
            return Optional.empty();
        }
        return readOnly.execute(status -> repository.conversationWorkspace(source, conversation));
    }

    /** The tags someone chose for a prompt, without the ones added automatically. */
    public List<String> chosenTags(long id) {
        return repository.tagState(id).chosen();
    }

    public PromptEntry get(long id) {
        return repository.findById(id).orElseThrow(() -> notFound(id));
    }

    public static final int RELATED_MAX = 20;

    /** Earlier answers to similar questions, most alike first ({@code limit} 1..20). */
    public List<PromptSummary> related(long id, int limit) {
        if (!repository.exists(id)) {
            throw notFound(id);
        }
        return readOnly.execute(status -> repository.related(id, Math.max(1, Math.min(limit, RELATED_MAX))));
    }

    /** Every saved answer to the same question as this chat, oldest first (see {@link SameQuestion}). */
    public SameQuestion sameQuestion(long id) {
        if (!repository.exists(id)) {
            throw notFound(id);
        }
        return readOnly.execute(status -> repository.sameQuestion(id));
    }

    /** The thread the exchange belongs to, in the order it was asked (see {@link ThreadView}). */
    public ThreadView thread(long id) {
        PromptRepository.ThreadSeed seed = repository.threadSeed(id).orElseThrow(() -> notFound(id));
        boolean conversation = seed.conversationId() != null;
        List<PromptRepository.ThreadRow> rows = readOnly.execute(status -> conversation
                ? repository.conversation(id, seed.workspaceId(), seed.conversationId())
                : repository.session(id, seed.workspaceId(), seed.source(), seed.createdAt()));
        int total = rows.isEmpty() ? 1 : rows.getFirst().total();
        int position = rows.stream().filter(r -> r.item().id() == id).findFirst()
                .map(PromptRepository.ThreadRow::position).orElse(1);
        String kind = total < 2 ? "single" : conversation ? "conversation" : "session";
        return new ThreadView(kind, seed.conversationId(), position, total,
                rows.stream().map(PromptRepository.ThreadRow::item).toList());
    }

    /**
     * "Find in this conversation": the exchanges of this one's thread, all of it, that have every word and "quoted
     * phrase" of {@code q} in the question or the answer, ignoring case (see {@link ThreadFind}).
     */
    public ThreadFind findInThread(long id, String q) {
        String text = q == null ? "" : q;
        if (text.length() > SearchCriteria.MAX_QUERY) {
            throw new BadRequestException("The search text is too long (" + text.length() + " characters): use at most "
                    + SearchCriteria.MAX_QUERY + ". A few words of the question or the answer are enough to find it.");
        }
        PromptRepository.ThreadSeed seed = repository.threadSeed(id).orElseThrow(() -> notFound(id));
        List<String> terms = SearchTerms.of(text);
        if (terms.isEmpty()) {
            return new ThreadFind(List.of(), 0, List.of());
        }
        List<PromptRepository.FoundRow> rows = readOnly.execute(status ->
                repository.findInThread(id, seed, terms, FIND_LIMIT));
        Pattern words = wordsPattern(terms);
        long deadline = System.nanoTime() + FIND_SNIPPETS_NANOS;
        List<ThreadFind.Item> items = rows.stream().map(row -> new ThreadFind.Item(row.id(), row.position(),
                row.createdAt(), Text.preview(row.head(), PromptRepository.THREAD_PREVIEW),
                row.inAnswer()
                        ? Snippets.window(Snippets.pictureWords(row.answer(), deadline), words, FIND_SNIPPET, deadline)
                        : null, row.starredAt()))
                .toList();
        return new ThreadFind(terms, rows.isEmpty() ? 0 : rows.getFirst().matches(), items);
    }

    /**
     * A conversation (or session) word for word, from any of its chats: the questions from the 1-based {@code from}
     * on (negative counts from the end: -5 = the last five; default the first) with their answers, as many as fit in
     * about {@code maxChars} characters (see {@link ConversationPart}). The first question of a part is always in
     * it, cut when it alone is longer, so reading part after part always moves on.
     */
    public ConversationPart readConversation(long id, Integer from, Integer maxChars) {
        return readConversation(id, from, null, maxChars);
    }

    /**
     * As {@link #readConversation(long, Integer, Integer)}, or, with {@code before} instead of {@code from}, the
     * questions just before that 1-based one (one past the last: the last ones) in their order, as many as fit, the
     * nearest always in: what reading a conversation on one page shows above the questions it holds.
     */
    public ConversationPart readConversation(long id, Integer from, Integer before, Integer maxChars) {
        if (from != null && before != null) {
            throw new BadRequestException("Give from or before, not both: from reads on from a question, before reads"
                    + " the questions before one");
        }
        PromptRepository.ThreadSeed seed = repository.threadSeed(id).orElseThrow(() -> notFound(id));
        int budget = maxChars == null ? CONVERSATION_PART
                : Math.clamp(maxChars, CONVERSATION_PART_MIN, CONVERSATION_PART_MAX);
        return readOnly.execute(status -> {
            PromptRepository.ThreadSummary summary = repository.threadSummary(id, seed);
            int total = summary.total();
            int start;
            List<ConversationPart.Turn> turns;
            if (before != null) {
                if (before < 2 || before > total + 1) {
                    throw new BadRequestException("This conversation has " + plural(total, "question")
                            + ": before can be 2" + (total > 1 ? " to " + (total + 1) : "")
                            + ", to read the questions before that one");
                }
                turns = List.copyOf(fill(repository.threadTurnsBefore(id, seed, before, CONVERSATION_PART_MOST, budget),
                        budget).reversed());
                start = turns.isEmpty() ? before : turns.getFirst().position();
            } else {
                int asked = from == null ? 1 : from;
                if (asked == 0 || asked > total) {
                    throw new BadRequestException("This conversation has " + plural(total, "question")
                            + ": from can be 1" + (total > 1 ? " to " + total : "") + ", or -1"
                            + (total > 1 ? " to -" + total : "") + " to count from the end");
                }
                start = asked > 0 ? asked : Math.max(1, total + asked + 1);
                turns = fill(repository.threadTurns(id, seed, start, CONVERSATION_PART_MOST, budget), budget);
            }
            int to = turns.isEmpty() ? start - 1 : turns.getLast().position(); // empty: deleted in the meantime
            boolean conversation = seed.conversationId() != null;
            String title = conversation
                    ? repository.conversationTitle(seed.workspaceId(), seed.conversationId()).orElse(null) : null;
            String kind = conversation ? "conversation" : total < 2 ? "single" : "session";
            return new ConversationPart(kind, seed.conversationId(), title, summary.workspace(), summary.source(),
                    total, summary.startedAt(), summary.lastAt(), start, to, to < total ? to + 1 : null, turns,
                    repository.aiHiddenAt(id).isPresent(), repository.aiPinnedAt(id).isPresent(),
                    repository.pinnedAt(id).isPresent());
        });
    }

    /** The outline of this chat's conversation (or session): its questions, numbered, to jump to (see the record). */
    public ConversationOutline outline(long id) {
        PromptRepository.ThreadSeed seed = repository.threadSeed(id).orElseThrow(() -> notFound(id));
        return readOnly.execute(status -> repository.threadOutline(id, seed, CONVERSATION_OUTLINE_MOST));
    }

    /** How long this chat's conversation (or session) has grown, for the meter on the page it is read on. */
    public ConversationSize size(long id) {
        PromptRepository.ThreadSeed seed = repository.threadSeed(id).orElseThrow(() -> notFound(id));
        return readOnly.execute(status -> repository.threadSize(id, seed));
    }

    /**
     * Where this chat's conversation (or session) turns to a new topic: a chapter at each, named after what it is
     * about ({@link ChapterSplit}), none where a chapter already starts or is about to. Changes nothing.
     */
    public SuggestedChapters suggestChapters(long id) {
        return suggestChapters(id, CHAPTER_SPLIT_MOST);
    }

    /** {@link #suggestChapters(long)} from the first {@code most} questions (all of them still counted). */
    SuggestedChapters suggestChapters(long id, int most) {
        PromptRepository.ThreadSeed seed = repository.threadSeed(id).orElseThrow(() -> notFound(id));
        List<PromptRepository.TextRow> rows = readOnly.execute(status -> repository.threadTexts(id, seed,
                most, ChapterSplit.QUESTION_CHARS, ChapterSplit.ANSWER_CHARS));
        List<ChapterSplit.Chapter> found = ChapterSplit.split(rows.stream()
                .map(row -> new ChapterSplit.Turn(row.prompt(), row.response())).toList());
        List<Integer> started = rows.stream().filter(row -> row.chapter() != null)
                .map(PromptRepository.TextRow::position).toList();
        List<SuggestedChapters.Chapter> chapters = found.stream()
                .filter(c -> started.stream().noneMatch(at -> Math.abs(at - c.position()) < ChapterSplit.MIN_CHAPTER))
                .map(c -> new SuggestedChapters.Chapter(c.position(), rows.get(c.position() - 1).id(), c.name()))
                .toList();
        return new SuggestedChapters(rows.isEmpty() ? 0 : rows.getFirst().total(), found.size(), chapters);
    }

    /**
     * The questions, in order, that fit whole in {@code budget} characters; when the first alone is longer, it is
     * cut: its question keeps at least half the budget when it needs it, the answer the rest.
     */
    private static List<ConversationPart.Turn> fill(List<PromptRepository.TurnRow> rows, int budget) {
        List<ConversationPart.Turn> turns = new ArrayList<>();
        int left = budget;
        for (PromptRepository.TurnRow row : rows) {
            int size = row.promptLength() + row.responseLength();
            if (size <= left) {
                turns.add(turn(row, row.promptLength(), row.responseLength()));
                left -= size;
                continue;
            }
            if (turns.isEmpty()) {
                int promptKeep = Math.min(row.promptLength(), Math.max(budget - row.responseLength(), budget / 2));
                turns.add(turn(row, promptKeep, Math.min(row.responseLength(), budget - promptKeep)));
            }
            break;
        }
        return turns;
    }

    private static ConversationPart.Turn turn(PromptRepository.TurnRow row, int promptKeep, int responseKeep) {
        return new ConversationPart.Turn(row.position(), row.id(), row.createdAt(), row.model(), row.starredAt(),
                firstCharacters(row.prompt(), promptKeep), firstCharacters(row.response(), responseKeep),
                row.promptLength() - promptKeep, row.responseLength() - responseKeep, row.chapter(),
                row.setAsideAt(), row.questionName());
    }

    /** The first {@code count} characters as people count them (an emoji is one, never cut in two). */
    private static String firstCharacters(String text, int count) {
        int length = text.codePointCount(0, text.length());
        return count >= length ? text : text.substring(0, text.offsetByCodePoints(0, count));
    }

    private static String plural(int count, String noun) {
        return count + " " + noun + (count == 1 ? "" : "s");
    }

    /** The terms as one pattern that ignores case, the longest first so a phrase is marked whole. */
    private static Pattern wordsPattern(List<String> terms) {
        List<String> quoted = new ArrayList<>();
        terms.stream().sorted(Comparator.comparingInt(String::length).reversed())
                .forEach(term -> quoted.add(Pattern.quote(term)));
        return Pattern.compile(String.join("|", quoted), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /**
     * Names the conversation of this chat: every chat of it in the workspace gets the name ({@code title} blank: no
     * name). Only a chat saved with a conversation id belongs to one. Not an edit: the chats' times stay.
     */
    @Transactional
    public ConversationTitle renameConversation(long id, String title) {
        String name = name(title);
        PromptRepository.ThreadSeed seed = repository.threadSeed(id).orElseThrow(() -> notFound(id));
        if (seed.conversationId() == null) {
            throw new BadRequestException("Prompt #" + id + " was saved without a conversation, so it has no "
                    + "conversation to name");
        }
        return new ConversationTitle(name, repository.renameConversation(seed.workspaceId(), seed.conversationId(),
                name));
    }

    /** A conversation's name and how many chats carry it. */
    public record ConversationTitle(String title, int chats) {
    }

    /**
     * A conversation's title as an import or a restore keeps it: stripped, cut to
     * {@value #MAX_CONVERSATION_TITLE} characters (nothing is left out for a long title); null when blank.
     */
    public static String cutConversationTitle(String title) {
        return cut(title, MAX_CONVERSATION_TITLE);
    }

    /** A chapter's name as a restore keeps it: stripped, cut to {@value #MAX_CHAPTER} characters; null when blank. */
    public static String cutChapter(String name) {
        return cut(name, MAX_CHAPTER);
    }

    /**
     * A question's name as a restore keeps it: stripped, cut to {@value #MAX_QUESTION_NAME} characters; null when
     * blank.
     */
    public static String cutQuestionName(String name) {
        return cut(name, MAX_QUESTION_NAME);
    }

    /**
     * Gives this question a short name of its own, listed in place of its first words wherever the questions of its
     * conversation are: the name stripped, at most {@value #MAX_QUESTION_NAME} characters; blank takes the name away
     * (null). Not an edit: the chat's times stay.
     */
    @Transactional
    public String nameQuestion(long id, String title) {
        String name = title == null || title.isBlank() ? null : title.strip();
        int length = name == null ? 0 : name.codePointCount(0, name.length());
        if (length > MAX_QUESTION_NAME) {
            throw new BadRequestException("The question's name is too long (" + length + " characters): use at most "
                    + MAX_QUESTION_NAME);
        }
        if (!repository.setQuestionName(id, name)) {
            throw notFound(id);
        }
        return name;
    }

    private static String cut(String text, int most) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String name = text.strip();
        return name.codePointCount(0, name.length()) <= most ? name
                : name.substring(0, name.offsetByCodePoints(0, most)).strip();
    }

    /**
     * Starts a chapter at this question, or renames the one that starts here: the name stripped, at most
     * {@value #MAX_CHAPTER} characters. Not an edit: the chat's times stay.
     */
    @Transactional
    public String nameChapter(long id, String title) {
        if (title == null || title.isBlank()) {
            throw new BadRequestException("Give the chapter a name");
        }
        String name = title.strip();
        int length = name.codePointCount(0, name.length());
        if (length > MAX_CHAPTER) {
            throw new BadRequestException("The chapter's name is too long (" + length + " characters): use at most "
                    + MAX_CHAPTER);
        }
        if (!repository.setChapter(id, name)) {
            throw notFound(id);
        }
        return name;
    }

    /** What hiding a conversation from AI tools did: the chat asked from, since when (null: shown), how many chats. */
    public record AiHiding(long id, Instant aiHiddenAt, int chats) {
    }

    /**
     * Hides this chat's conversation from AI tools: every chat of it (its session as it reads, or the chat alone)
     * takes the time the first was hidden, else now. The AI tools connected over MCP don't find or read them; a chat
     * saved into the conversation later is hidden too. Not an edit.
     */
    @Transactional
    public AiHiding hideFromAi(long id) {
        List<Long> ids = repository.threadIds(id);
        if (ids.isEmpty()) {
            throw notFound(id);
        }
        repository.hideFromAi(ids, true);
        events.publishEvent(new AiPinsChanged()); // no longer listed
        return new AiHiding(id, repository.aiHiddenAt(id).orElseThrow(), ids.size());
    }

    /** Shows this chat's conversation to AI tools again (all of it, as {@link #hideFromAi} took it); again is fine. */
    @Transactional
    public AiHiding showToAi(long id) {
        List<Long> ids = repository.threadIds(id);
        if (ids.isEmpty()) {
            throw notFound(id);
        }
        repository.hideFromAi(ids, false);
        events.publishEvent(new AiPinsChanged()); // listed again
        return new AiHiding(id, null, ids.size());
    }

    /** What pinning a conversation for AI tools did: the chat asked from, since when (null: unpinned), how many. */
    public record AiPinning(long id, Instant aiPinnedAt, int chats) {
    }

    /**
     * Pins this chat's conversation for AI tools: every chat of it (its session as it reads, or the chat alone)
     * takes the time the first was pinned, else now. The AI tools connected over MCP list it as a resource, to
     * bring it into a new session in one pick; a chat saved into the conversation later is pinned too. Not an
     * edit.
     */
    @Transactional
    public AiPinning pinForAi(long id) {
        List<Long> ids = repository.threadIds(id);
        if (ids.isEmpty()) {
            throw notFound(id);
        }
        repository.pinForAi(ids, true);
        events.publishEvent(new AiPinsChanged());
        return new AiPinning(id, repository.aiPinnedAt(id).orElseThrow(), ids.size());
    }

    /** Unpins this chat's conversation for AI tools (all of it, as {@link #pinForAi} took it); again is fine. */
    @Transactional
    public AiPinning unpinForAi(long id) {
        List<Long> ids = repository.threadIds(id);
        if (ids.isEmpty()) {
            throw notFound(id);
        }
        repository.pinForAi(ids, false);
        events.publishEvent(new AiPinsChanged());
        return new AiPinning(id, null, ids.size());
    }

    /** What pinning a conversation to the top did: the chat asked from, since when (null: unpinned), how many chats. */
    public record Pinning(long id, Instant pinnedAt, int chats) {
    }

    /**
     * Pins this chat's conversation to the top: every chat of it (its session as it reads, or the chat alone) takes
     * the time the first was pinned, else now. It is listed under Pinned in the sidebar and first among the
     * conversations; a chat saved into the conversation later is pinned too. Not an edit.
     */
    @Transactional
    public Pinning pinToTop(long id) {
        List<Long> ids = repository.threadIds(id);
        if (ids.isEmpty()) {
            throw notFound(id);
        }
        repository.pinToTop(ids, true);
        return new Pinning(id, repository.pinnedAt(id).orElseThrow(), ids.size());
    }

    /** Unpins this chat's conversation from the top (all of it, as {@link #pinToTop} took it); again is fine. */
    @Transactional
    public Pinning unpinFromTop(long id) {
        List<Long> ids = repository.threadIds(id);
        if (ids.isEmpty()) {
            throw notFound(id);
        }
        repository.pinToTop(ids, false);
        return new Pinning(id, null, ids.size());
    }

    /** Whether this chat is pinned for AI tools (with its conversation). */
    public boolean pinnedForAi(long id) {
        return repository.aiPinnedAt(id).isPresent();
    }

    /**
     * A conversation pinned for AI tools as they list it: its first chat, its name (the conversation's, else its
     * first question's first line, cut to {@value #PINNED_NAME} characters), how many questions, its workspace.
     */
    public record Pinned(long id, String name, int questions, String workspace) {
    }

    /**
     * The conversations pinned for AI tools that AI tools may read, oldest first, at most {@value #PINNED_MOST}
     * (of the first {@value #PINNED_CHATS_MOST} chats pinned): each once, by its first chat pinned.
     */
    public List<Pinned> pinnedConversations() {
        List<Pinned> pinned = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (long id : repository.pinnedForAi(PINNED_CHATS_MOST)) {
            if (pinned.size() == PINNED_MOST) {
                break;
            }
            if (seen.contains(id)) {
                continue;
            }
            seen.addAll(repository.threadIds(id));
            ConversationPart part;
            try {
                part = readConversation(id, 1, CONVERSATION_PART_MIN);
            } catch (NotFoundException | BadRequestException gone) { // deleted in the meantime
                continue;
            }
            String first = part.items().isEmpty() ? "" : part.items().getFirst().prompt();
            pinned.add(new Pinned(id, pinnedName(part.title(), first, id), part.questions(), part.workspace()));
        }
        return pinned;
    }

    /** The name AI tools list a pinned conversation by: its own, else its first question's first line. */
    static String pinnedName(String title, String firstQuestion, long id) {
        String name = title != null && !title.isBlank() ? title.strip()
                : firstQuestion.strip().lines().findFirst().orElse("").strip();
        if (name.isEmpty()) {
            return "Conversation " + id;
        }
        return name.length() <= PINNED_NAME ? name : name.substring(0, PINNED_NAME - 1).stripTrailing() + "\u2026";
    }

    /** Removes the chapter that starts at this question; removing it again is fine. Not an edit. */
    @Transactional
    public void removeChapter(long id) {
        if (!repository.setChapter(id, null)) {
            throw notFound(id);
        }
    }

    /** A conversation's name as kept: stripped, null when blank; longer than allowed is refused. */
    private static String name(String title) {
        if (title == null || title.isBlank()) {
            return null;
        }
        String name = title.strip();
        int length = name.codePointCount(0, name.length());
        if (length > MAX_CONVERSATION_TITLE) {
            throw new BadRequestException("The conversation's name is too long (" + length + " characters): use at most "
                    + MAX_CONVERSATION_TITLE);
        }
        return name;
    }

    /**
     * The day its user wants to come back to the chat (yyyy-MM-dd, at most {@value #REMIND_YEARS} years ahead): from
     * that day on it is due, first in the reminders. Setting it again moves it. Not an edit: the chat's times stay.
     */
    @Transactional
    public LocalDate remind(long id, String on) {
        LocalDate day = remindDay(on);
        if (!repository.setReminder(id, day)) {
            throw notFound(id);
        }
        return day;
    }

    /** The day {@link #remind} would set, checked the same way (a bad one is refused before the chat is looked up). */
    public static LocalDate remindDay(String on) {
        if (on == null || on.isBlank()) {
            throw new BadRequestException("Pick the day to be reminded on (yyyy-MM-dd, for example 2026-12-14)");
        }
        LocalDate day = day(on);
        // a day of slack: the page's today may be ahead of this PC's
        if (day.isAfter(LocalDate.now().plusYears(REMIND_YEARS).plusDays(1))) {
            throw new BadRequestException("Pick a day within the next " + REMIND_YEARS + " years");
        }
        return day;
    }

    private static LocalDate day(String text) {
        try {
            return LocalDate.parse(text.strip());
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadRequestException("Invalid day \"" + text + "\" (use yyyy-MM-dd, for example 2026-12-14)");
        }
    }

    /** Takes the reminder off the chat; taking it off again is fine. Not an edit. */
    @Transactional
    public void removeReminder(long id) {
        if (!repository.setReminder(id, null)) {
            throw notFound(id);
        }
    }

    /**
     * The chats with a reminder that have every word of {@code q} (in the question, the answer or the conversation's
     * name), the oldest day first, with what's inside each; {@code today}: the page's day (yyyy-MM-dd), else this
     * PC's, counts the due ones.
     */
    public Reminders reminders(String q, String today) {
        LocalDate day = today == null || today.isBlank() ? LocalDate.now() : day(today);
        List<String> terms = SearchTerms.of(q);
        PromptRepository.ReminderCounts counts = repository.reminderCounts(terms, day);
        List<PromptSummary> items = counts.total() == 0 ? List.of() : repository.reminders(terms, REMINDERS_MOST);
        Map<Long, PromptSummary.Contents> inside = repository.contents(items.stream().map(PromptSummary::id).toList());
        return new Reminders(items.stream()
                .map(p -> p.withContents(inside.getOrDefault(p.id(), PromptSummary.Contents.NONE))).toList(),
                counts.total(), counts.due(), day);
    }

    /** How many chats have a reminder, and how many are due by {@code today} (else this PC's day): the sidebar's. */
    public Reminders.Summary reminderSummary(String today) {
        LocalDate day = today == null || today.isBlank() ? LocalDate.now() : day(today);
        PromptRepository.ReminderCounts counts = repository.reminderCounts(List.of(), day);
        return new Reminders.Summary(counts.total(), counts.due());
    }

    /** Stars the exchange so it shows in the Starred view; starring again keeps the first time. Not an edit. */
    @Transactional
    public java.time.Instant star(long id) {
        return repository.star(id).orElseThrow(() -> notFound(id));
    }

    /** Removes the star; removing it again is fine. */
    @Transactional
    public void unstar(long id) {
        if (!repository.unstar(id)) {
            throw notFound(id);
        }
    }

    /**
     * Sets the question aside, a detour of its conversation: read on one page, it folds away with its answer. Setting
     * it aside again keeps the first time. Not an edit: the chat stays as it is, and search still finds it.
     */
    @Transactional
    public java.time.Instant setAside(long id) {
        return repository.setAside(id).orElseThrow(() -> notFound(id));
    }

    /** Brings the question back into its conversation's main line; bringing it back again is fine. */
    @Transactional
    public void bringBack(long id) {
        if (!repository.bringBack(id)) {
            throw notFound(id);
        }
    }

    /** What a chat that isn't there gets: also one an AI tool may not read (its workspace is hidden from them). */
    public static NotFoundException notFound(long id) {
        return new NotFoundException("Prompt #" + id + " doesn't exist; it may have been deleted");
    }

    /**
     * Partial update: null fields keep their current value; provided prompt must not be blank. Moving workspace or
     * editing text recomputes the identity; a clash with another row is a 409.
     */
    @Transactional
    public PromptEntry update(long id, PromptInput in) {
        PromptEntry current = get(id);
        if (in.prompt() != null && in.prompt().isBlank()) {
            throw new BadRequestException("prompt must not be blank");
        }
        Text.requireNoNul(in.prompt(), "prompt");
        Text.requireNoNul(in.response(), "response");
        in = cleaned(in);
        Workspace ws = in.workspaceId() != null || (in.workspace() != null && !in.workspace().isBlank())
                ? workspaces.resolve(in.workspaceId(), in.workspace(), null)
                : workspaces.get(current.workspaceId());
        String prompt = in.prompt() != null ? in.prompt() : current.prompt();
        String response = in.response() != null ? in.response() : current.response();
        String model = in.model() != null ? Text.meta(in.model(), MAX_MODEL) : current.model();
        String source = in.source() != null
                ? Optional.ofNullable(Text.meta(in.source(), MAX_SOURCE)).orElse(current.source()) : current.source();
        String conversationId = in.conversationId() != null
                ? Text.meta(in.conversationId(), MAX_CONVERSATION) : current.conversationId();
        // changed tags are the caller's own from now on; otherwise redo the automatic part for the new text
        Tagging.Tags tags = tagging.forEdit(in.tags(), repository.tagState(id), prompt, response);
        String hash = Text.sha256(prompt, response);
        locks.chat(ws.id(), hash);
        if (in.workspaceId() != null || (in.workspace() != null && !in.workspace().isBlank())) {
            ws = workspaces.fillPath(ws, in.workspacePath()); // written only once its chats are held
        }
        if (repository.findIdByHash(ws.id(), hash).filter(other -> other != id).isPresent()) {
            throw duplicateIn(ws);
        }
        try {
            repository.update(id, ws.id(), prompt, response, model, source, conversationId, tags, hash);
        } catch (DuplicateKeyException e) {
            throw duplicateIn(ws);
        }
        code.index(id, response);
        secrets.index(id, prompt, response);
        checklists.index(id, response); // the ticks of the items still in it stay
        return get(id);
    }

    /** A chat as an import saved it: from {@code source}, of conversation {@code conversationId}, with this text. */
    public record Imported(String source, String conversationId, String prompt, String response) {

        String hash() {
            return Text.sha256(prompt, response == null ? "" : response);
        }

        /** The source as {@link #backup} stores it (stripped, cut), null when there is none. */
        String storedSource() {
            return Text.meta(source, MAX_SOURCE);
        }

        /** The conversation id as {@link #backup} stores it (stripped, cut), null when there is none. */
        String storedConversation() {
            return Text.meta(conversationId, MAX_CONVERSATION);
        }
    }

    /**
     * The chat of the workspace (by name) that an import from the same source saved for the same conversation, with
     * exactly this question and answer; never one another tool saved or one of another conversation.
     */
    public Optional<Long> findImported(String workspace, Imported chat) {
        String source = chat.storedSource();
        String conversation = chat.storedConversation();
        if (source == null || conversation == null) {
            return Optional.empty();
        }
        return workspaces.findByName(workspace).flatMap(ws -> repository.findImported(ws.id(), chat.hash(), source,
                conversation));
    }

    /**
     * A chat as stored: what {@link #importedOf} gives. {@code edited}: changed since it was saved; {@code parts}: what
     * {@link #rememberImportedParts} kept with it, null for none.
     */
    public record StoredChat(long id, String prompt, String response, Instant createdAt, boolean edited, String parts) {
    }

    /** Keeps with a chat an import saved from parts of a download what it shows and waits for, as JSON of its own. */
    public void rememberImportedParts(long id, String json) {
        repository.setImportParts(id, json);
    }

    /**
     * The chats of the workspace (by name) that imports from this source saved for this conversation, oldest first; none
     * when the source or the conversation isn't said.
     */
    public List<StoredChat> importedOf(String workspace, String source, String conversationId) {
        String storedSource = Text.meta(source, MAX_SOURCE);
        String conversation = Text.meta(conversationId, MAX_CONVERSATION);
        if (storedSource == null || conversation == null) {
            return List.of();
        }
        return workspaces.findByName(workspace).map(ws -> repository.importedOf(ws.id(), storedSource, conversation))
                .orElse(List.of());
    }

    /**
     * Puts what an import found into a chat it saved before (the pictures where its marker lines were): the question
     * and answer become this text, and what is read from the text (code, keys and passwords, checklists) is read
     * again; tags, dates, the star and the rest stay as they are. Only while chat {@code id} is still {@code before}
     * (same source, conversation and text) and was never edited, so {@code updated_at} is still {@code created_at}:
     * saving it in the editor (its text or its tags) and blanking out a key set {@code updated_at}; Tag selected, the
     * star and a move don't. False, changing nothing, when it was edited, moved to the bin or isn't one, or when
     * another chat of the workspace already holds this text.
     */
    public boolean fillInImported(long id, Imported before, String prompt, String response) {
        Text.requireNoNul(prompt, "prompt");
        Text.requireNoNul(response, "response");
        String source = before.storedSource();
        String conversation = before.storedConversation();
        if (source == null || conversation == null) {
            return false;
        }
        String answer = response == null ? "" : response;
        String hash = Text.sha256(prompt, answer);
        try {
            return Boolean.TRUE.equals(writes.execute(status -> {
                Optional<Long> workspace = repository.workspaceOf(id);
                if (workspace.isEmpty()) {
                    return false;
                }
                locks.chat(workspace.get(), hash); // as a save: waits for a restore into the workspace
                // read again once held, as PromptMover does: a chat another writer took elsewhere meanwhile is held
                // where it is now (once its workspace is held, it stays there)
                for (Optional<Long> now = repository.workspaceOf(id); !now.equals(workspace);
                        now = repository.workspaceOf(id)) {
                    if (now.isEmpty()) {
                        return false;
                    }
                    workspace = now;
                    locks.chat(workspace.get(), hash);
                }
                if (repository.findIdByHash(workspace.get(), hash).filter(other -> other != id).isPresent()
                        || repository.replaceImportedText(id, before.hash(), source, conversation, prompt, answer,
                                hash) == 0) {
                    return false;
                }
                code.index(id, answer);
                secrets.index(id, prompt, answer);
                checklists.index(id, answer);
                return true;
            }));
        } catch (DuplicateKeyException e) { // rolled back: another chat took this text meanwhile
            return false;
        }
    }

    /** Moves the chat to Recently deleted, where it waits {@value TrashService#KEEP_DAYS} days to be brought back. */
    @Transactional
    public void delete(long id) {
        if (trash.moveIn(List.of(id)) == 0) {
            throw notFound(id);
        }
    }

    /**
     * Tags up to {@code limit} prompts that the current tag extractor hasn't seen (saved before it existed, restored
     * from a backup, or saved by an older version). Keeps their chosen tags; leaves updated_at alone.
     *
     * @return how many prompts were looked at
     */
    @Transactional
    public int tagUntagged(int limit) {
        List<PromptRepository.Untagged> rows = repository.untagged(Tagging.VERSION, limit);
        for (PromptRepository.Untagged row : rows) {
            Tagging.Tags tags;
            try {
                tags = tagging.redo(row.tags(), row.autoTags(), row.prompt(), row.response());
            } catch (RuntimeException | StackOverflowError e) {
                // one chat the tagger can't read never stops the others: it keeps its tags and isn't tried again
                log.warn("Could not add automatic tags to prompt #{}; keeping its tags", row.id(), e);
                tags = new Tagging.Tags(row.tags(), row.autoTags());
            }
            repository.retag(row.id(), tags, Tagging.VERSION);
        }
        return rows.size();
    }

    /** Moves the chats to Recently deleted; ignores null, duplicate and unknown ids. Returns how many were moved. */
    @Transactional
    public int bulkDelete(List<Long> ids) {
        return trash.moveIn(ids);
    }

    /** Plain listing, newest first. */
    public PageDto<PromptSummary> list(Long workspaceId, int page, int size) {
        return PageDto.of(search(new SearchCriteria(null, SearchMode.FULLTEXT, SearchScope.ALL, SortOrder.NEWEST,
                workspaceId, null, null, null, null, page, size)));
    }

    /**
     * Counts and fetches the page in one read-only transaction, then — after the connection is back in the pool —
     * builds window snippets under a shared time budget (user regexes can backtrack catastrophically; a slow snippet
     * falls back to the plain head instead of pinning a connection that backups need).
     */
    public PageResult<PromptSummary> search(SearchCriteria criteria) {
        long start = System.nanoTime();
        TextSearchSql.Parts parts = TextSearchSql.build(SearchTarget.PROMPTS, criteria, repository::tsQueryIsEmpty);
        Page page = readOnly.execute(status -> {
            if (criteria.mode() == SearchMode.FUZZY) {
                repository.useFuzzyThreshold();
            }
            long total = repository.count(parts);
            if (total == 0 || criteria.offset() >= total) {
                return new Page(total, List.of());
            }
            List<PromptSummary> rows = repository.search(parts, criteria.sort(), criteria.size(), criteria.offset());
            Map<Long, PromptSummary.Contents> inside = repository.contents(rows.stream().map(PromptSummary::id).toList());
            return new Page(total, rows.stream()
                    .map(p -> p.withContents(inside.getOrDefault(p.id(), PromptSummary.Contents.NONE))).toList());
        });
        List<PromptSummary> items = page.rows();
        if (parts.snippets() == TextSearchSql.SnippetKind.WINDOW) {
            long deadline = System.nanoTime() + SNIPPET_BUDGET_NANOS;
            items = items.stream().map(p -> p.withSnippets(
                    p.promptSnippet() == null ? null
                            : Snippets.window(Snippets.pictureWords(p.promptSnippet(), deadline), parts.pattern(),
                                    Snippets.PROMPT_WIDTH, deadline),
                    p.responseSnippet() == null ? null
                            : Snippets.window(Snippets.pictureWords(p.responseSnippet(), deadline), parts.pattern(),
                                    Snippets.RESPONSE_WIDTH, deadline)))
                    .toList();
        } else if (parts.snippets() == TextSearchSql.SnippetKind.HEADLINE) {
            long deadline = System.nanoTime() + SNIPPET_BUDGET_NANOS;
            items = items.stream().map(p -> p.withSnippets(Snippets.headlinePictures(p.promptSnippet(), deadline),
                    Snippets.headlinePictures(p.responseSnippet(), deadline))).toList();
        }
        long tookMs = (System.nanoTime() - start) / 1_000_000;
        return new PageResult<>(items, page.total(), criteria.page(), criteria.size(), tookMs);
    }

    private record Page(long total, List<PromptSummary> rows) {
    }

    /**
     * Every chat the search finds (its page and page size are ignored): how many, and the first {@code limit} of them
     * in the list's order (none, zero or less, or more than {@value #MAX_MATCHING}: {@value #MAX_MATCHING}).
     */
    public MatchingChats matching(SearchCriteria criteria, Integer limit) {
        int most = limit == null || limit <= 0 ? MAX_MATCHING : Math.min(limit, MAX_MATCHING);
        TextSearchSql.Parts parts = TextSearchSql.build(SearchTarget.PROMPTS, criteria, repository::tsQueryIsEmpty);
        return readOnly.execute(status -> {
            if (criteria.mode() == SearchMode.FUZZY) {
                repository.useFuzzyThreshold();
            }
            long total = repository.count(parts);
            return new MatchingChats(total, total == 0 ? List.of() : repository.matching(parts, criteria.sort(), most));
        });
    }

    /**
     * Chats per local day of {@code month} that match the criteria (their dates, page and sort are ignored), plus the
     * nearest days with matches before and after the month. A day starts at local midnight, as in the date filter.
     */
    public PromptCalendar calendar(SearchCriteria criteria, YearMonth month) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate first = month.atDay(1);
        List<Instant> bounds = IntStream.rangeClosed(0, month.lengthOfMonth())
                .mapToObj(d -> first.plusDays(d).atStartOfDay(zone).toInstant()).toList();
        TextSearchSql.Parts parts = TextSearchSql.build(SearchTarget.PROMPTS, criteria, repository::tsQueryIsEmpty);
        return readOnly.execute(status -> {
            if (criteria.mode() == SearchMode.FUZZY) {
                repository.useFuzzyThreshold();
            }
            Map<Integer, Long> counts = repository.countsBetween(parts, bounds);
            List<PromptCalendar.Day> days = counts.entrySet().stream()
                    .filter(e -> e.getKey() >= 1 && e.getKey() <= month.lengthOfMonth())
                    .sorted(Map.Entry.comparingByKey())
                    .map(e -> new PromptCalendar.Day(month.atDay(e.getKey()), e.getValue())).toList();
            long total = days.stream().mapToLong(PromptCalendar.Day::count).sum();
            LocalDate previous = repository.latestBefore(parts, bounds.getFirst())
                    .map(at -> LocalDate.ofInstant(at, zone)).orElse(null);
            LocalDate next = repository.earliestFrom(parts, bounds.getLast())
                    .map(at -> LocalDate.ofInstant(at, zone)).orElse(null);
            return new PromptCalendar(month.toString(), days, total, previous, next);
        });
    }

    public Facets facets(Long workspaceId) {
        return readOnly.execute(status -> new Facets(repository.models(workspaceId), repository.tagCounts(workspaceId),
                repository.contentCounts(workspaceId), repository.sourceCounts(workspaceId)));
    }

    private static void validate(PromptInput in, String prefix) {
        if (in == null) {
            throw new BadRequestException(prefix.isEmpty() ? "The request has no content: send the prompt as JSON"
                    : where(prefix) + "the entry is empty");
        }
        if (in.prompt() == null || in.prompt().isBlank()) {
            throw new BadRequestException(where(prefix) + (prefix.isEmpty() ? "The" : "the")
                    + " prompt text is empty, so there is nothing to back up (prompt is required)");
        }
        Text.requireNoNul(in.prompt(), prefix + "prompt");
        Text.requireNoNul(in.response(), prefix + "response");
        if (in.workspace() != null && !in.workspace().isBlank()
                && in.workspace().strip().length() > WorkspaceService.MAX_NAME) {
            throw new BadRequestException(where(prefix) + (prefix.isEmpty() ? "The" : "the")
                    + " workspace name is too long: use at most " + WorkspaceService.MAX_NAME + " characters");
        }
    }

    /** "items[1]: " for an item of a bulk import, "" for a single prompt. */
    private static String where(String prefix) {
        return prefix.isEmpty() ? "" : prefix.replaceAll("\\.$", "") + ": ";
    }

    private static ConflictException duplicateIn(Workspace ws) {
        return new ConflictException("An identical prompt and response already exists in workspace \"" + ws.name() + "\"");
    }

    /** Result of {@code POST /api/prompts/bulk}. */
    public record BulkImportResult(int received, int created, int duplicates, List<BackupResult> results) {
    }
}
