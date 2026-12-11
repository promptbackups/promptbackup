package com.kvn.promptstore.prompt;

import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import com.kvn.promptstore.search.ContentKind;
import com.kvn.promptstore.search.PageDto;
import com.kvn.promptstore.search.PageResult;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.web.BadRequestException;

@RestController
@RequestMapping("/api/prompts")
class PromptController {

    private final PromptService service;
    private final PromptMover mover;
    private final StarOrder stars;
    private final PromptTagger tagger;

    PromptController(PromptService service, PromptMover mover, StarOrder stars, PromptTagger tagger) {
        this.service = service;
        this.mover = mover;
        this.stars = stars;
        this.tagger = tagger;
    }

    /** Idempotent backup: 201 when stored, 200 when the identical exchange already exists in the workspace. */
    @PostMapping
    ResponseEntity<BackupResult> backup(@RequestBody PromptInput input) {
        BackupResult result = service.backup(input);
        return ResponseEntity.status(result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED).body(result);
    }

    /** Atomic bulk import: every item is validated first; reports received / created / duplicates. */
    @PostMapping("/bulk")
    PromptService.BulkImportResult bulkImport(@RequestBody BulkImportRequest request) {
        return service.bulkImport(request.items());
    }

    /** Plain listing, newest first (Spring-Page-shaped JSON; size 1..200). */
    @GetMapping
    PageDto<PromptSummary> list(@RequestParam(required = false) Long workspaceId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return service.list(workspaceId, page, size);
    }

    @GetMapping("/{id}")
    PromptEntry get(@PathVariable long id) {
        return service.get(id);
    }

    @PutMapping("/{id}")
    PromptEntry update(@PathVariable long id, @RequestBody PromptInput input) {
        return service.update(id, input);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long id) {
        service.delete(id);
    }

    /** The exchange's conversation (or session) in the order it was asked, so its follow-up questions are a click away. */
    @GetMapping("/{id}/thread")
    ThreadView thread(@PathVariable long id) {
        return service.thread(id);
    }

    /**
     * Find in this conversation: the exchanges of this one's conversation (or session), all of it, whose question or
     * answer has every word and "quoted phrase" of {@code q}, ignoring case, in the order they were asked.
     */
    @GetMapping("/{id}/thread/find")
    ThreadFind findInThread(@PathVariable long id, @RequestParam(required = false) String q) {
        return service.findInThread(id, q);
    }

    /**
     * A conversation (or session) on one page, from any of its chats: its questions and answers word for word, from
     * the 1-based {@code from} on (negative: from the end), or the ones just before {@code before}, as many as fit in
     * about {@code maxChars} characters; {@code next} says where the following part starts.
     */
    @GetMapping("/{id}/conversation")
    ConversationPart conversation(@PathVariable long id, @RequestParam(required = false) Integer from,
            @RequestParam(required = false) Integer before, @RequestParam(required = false) Integer maxChars) {
        return service.readConversation(id, from, before, maxChars);
    }

    /** The questions of this chat's conversation (or session), numbered, with where this chat sits among them. */
    @GetMapping("/{id}/conversation/outline")
    ConversationOutline conversationOutline(@PathVariable long id) {
        return service.outline(id);
    }

    /**
     * How long this chat's conversation (or session) has grown: its questions, characters and estimated tokens over
     * every question and answer, worked out on this PC.
     */
    @GetMapping("/{id}/conversation/size")
    ConversationSize conversationSize(@PathVariable long id) {
        return service.size(id);
    }

    /**
     * Split into chapters: where this chat's conversation (or session) turns to a new topic, a chapter suggested at
     * each, named after what it is about, worked out on this PC from its words alone; none where a chapter already
     * starts or is about to. Asking changes nothing: the page starts the chapters.
     */
    @GetMapping("/{id}/conversation/chapters/suggested")
    SuggestedChapters suggestedChapters(@PathVariable long id) {
        return service.suggestChapters(id);
    }

    /**
     * Names the conversation of this chat, for every chat of it in the workspace ({@code title} blank: no name); only
     * chats saved with a conversation have one.
     */
    @PutMapping("/{id}/conversation-title")
    PromptService.ConversationTitle renameConversation(@PathVariable long id, @RequestBody TitleRequest request) {
        return service.renameConversation(id, request == null ? null : request.title());
    }

    /** The body of a rename: of a conversation, a chapter or a question. */
    record TitleRequest(String title) {
    }

    /**
     * Starts a chapter at this question, named {@code title}, or renames the one that starts here: the questions from
     * here to the next chapter are that chapter's.
     */
    @PutMapping("/{id}/chapter")
    ChapterState nameChapter(@PathVariable long id, @RequestBody(required = false) TitleRequest request) {
        return new ChapterState(id, service.nameChapter(id, request == null ? null : request.title()));
    }

    /** Removes the chapter that starts at this question (its questions join the chapter before). */
    @DeleteMapping("/{id}/chapter")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeChapter(@PathVariable long id) {
        service.removeChapter(id);
    }

    /**
     * Gives this question a short name of its own ({@code title} blank: takes it away), listed in place of its first
     * words wherever the questions of its conversation are.
     */
    @PutMapping("/{id}/question-name")
    QuestionName nameQuestion(@PathVariable long id, @RequestBody(required = false) TitleRequest request) {
        return new QuestionName(id, service.nameQuestion(id, request == null ? null : request.title()));
    }

    /** A question's own name (null: none). */
    record QuestionName(long id, String questionName) {
    }

    /**
     * Hides this chat's conversation from AI tools (its session as it reads, or the chat alone): the AI tools
     * connected over MCP don't find or read its chats; the app shows them as always. Again keeps the first time.
     */
    @PutMapping("/{id}/ai-hidden")
    PromptService.AiHiding hideFromAi(@PathVariable long id) {
        return service.hideFromAi(id);
    }

    /** Shows this chat's conversation to AI tools again. */
    @DeleteMapping("/{id}/ai-hidden")
    PromptService.AiHiding showToAi(@PathVariable long id) {
        return service.showToAi(id);
    }

    /**
     * Pins this chat's conversation for AI tools (its session as it reads, or the chat alone): the AI tools
     * connected over MCP list it as a resource, to bring it into a new session in one pick. Again keeps the
     * first time.
     */
    @PutMapping("/{id}/ai-pinned")
    PromptService.AiPinning pinForAi(@PathVariable long id) {
        return service.pinForAi(id);
    }

    /** Unpins this chat's conversation for AI tools. */
    @DeleteMapping("/{id}/ai-pinned")
    PromptService.AiPinning unpinForAi(@PathVariable long id) {
        return service.unpinForAi(id);
    }

    /**
     * Pins this chat's conversation to the top (its session as it reads, or the chat alone): listed under Pinned in
     * the sidebar and first among the conversations. Again keeps the first time.
     */
    @PutMapping("/{id}/pinned")
    PromptService.Pinning pinToTop(@PathVariable long id) {
        return service.pinToTop(id);
    }

    /** Unpins this chat's conversation from the top. */
    @DeleteMapping("/{id}/pinned")
    PromptService.Pinning unpinFromTop(@PathVariable long id) {
        return service.unpinFromTop(id);
    }

    /** The chapter that starts at a question: its name. */
    record ChapterState(long id, String chapter) {
    }

    /**
     * The day to come back to the chat ({@code on}: yyyy-MM-dd, at most 10 years ahead): from then on it is due, first
     * in the reminders. Setting it again moves it; not an edit.
     */
    @PutMapping("/{id}/reminder")
    ReminderState remind(@PathVariable long id, @RequestBody(required = false) ReminderRequest request) {
        return new ReminderState(id, service.remind(id, request == null ? null : request.on()));
    }

    /** Takes the reminder off the chat; taking it off again is fine. */
    @DeleteMapping("/{id}/reminder")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeReminder(@PathVariable long id) {
        service.removeReminder(id);
    }

    /**
     * Every chat with a reminder (at most 500; {@code total} counts them all), the oldest day first, so the due ones
     * lead; {@code q}: words each must have (question, answer or conversation name). {@code today} (yyyy-MM-dd, the
     * page's day; else this PC's) counts the {@code due} ones: reminded for that day or before.
     */
    @GetMapping("/reminders")
    Reminders reminders(@RequestParam(required = false) String q, @RequestParam(required = false) String today) {
        return service.reminders(q, today);
    }

    /** How many chats have a reminder and how many of them are due by {@code today}: for the sidebar. */
    @GetMapping("/reminders/summary")
    Reminders.Summary reminderSummary(@RequestParam(required = false) String today) {
        return service.reminderSummary(today);
    }

    record ReminderRequest(String on) {
    }

    /** A chat's reminder: the day to come back to it. */
    record ReminderState(long id, java.time.LocalDate remindOn) {
    }

    /** Earlier answers to similar questions, most alike first ({@code limit} 1..20, default 5). */
    @GetMapping("/{id}/related")
    List<PromptSummary> related(@PathVariable long id, @RequestParam(defaultValue = "5") int limit) {
        return service.related(id, limit);
    }

    /**
     * Every saved answer to the same question as this chat, it too, oldest first: a retry, the same question in another
     * AI tool, or one asked again later. The same question has the same characters besides white space, whatever their
     * case; a short one ("continue") lists the chat alone.
     */
    @GetMapping("/{id}/answers")
    SameQuestion answers(@PathVariable long id) {
        return service.sameQuestion(id);
    }

    /** Stars the exchange (starring again keeps the first time); returns when it was starred. */
    @PutMapping("/{id}/star")
    StarState star(@PathVariable long id) {
        return new StarState(id, service.star(id));
    }

    @DeleteMapping("/{id}/star")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void unstar(@PathVariable long id) {
        service.unstar(id);
    }

    /**
     * Sets the question aside, a detour of its conversation: read on one page, it folds away with its answer (setting
     * it aside again keeps the first time); returns when it was set aside. Not an edit.
     */
    @PutMapping("/{id}/aside")
    AsideState setAside(@PathVariable long id) {
        return new AsideState(id, service.setAside(id));
    }

    /** Brings the question back into its conversation's main line; bringing it back again is fine. */
    @DeleteMapping("/{id}/aside")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void bringBack(@PathVariable long id) {
        service.bringBack(id);
    }

    /** A question set aside: when. */
    record AsideState(long id, java.time.Instant setAsideAt) {
    }

    /**
     * Moves a starred chat in the Starred list: {@code to} up, down, top or bottom, among the starred chats of
     * {@code workspaceId} (the list on screen) or, without it, of every workspace. Returns its place there.
     */
    @PostMapping("/{id}/star/move")
    StarOrder.Place moveStar(@PathVariable long id, @RequestBody StarMove request) {
        return stars.move(id, request.to(), request.workspaceId());
    }

    /**
     * Moves chats to another workspace, by its id or its name (made on first use); a chat whose same question and
     * answer are already there stays where it is. At most {@value PromptMover#MAX_CHATS} chats at a time;
     * {@code wholeThread: true} takes each with the rest of its conversation (or session).
     */
    @PostMapping("/move")
    MoveResult move(@RequestBody MoveRequest request) {
        return mover.move(request.ids(), request.workspaceId(), request.workspace(),
                Boolean.TRUE.equals(request.wholeThread()));
    }

    /**
     * Tag selected: adds tags to many chats at once and takes others off (at most {@value PromptTagger#MAX_CHATS}
     * chats a call). A chat whose tags change is tagged by hand from then on, as an edit makes it. Says which chats
     * each tag went on or came off, so the same call the other way round undoes it.
     */
    @PostMapping("/tags")
    PromptTagger.TagResult tag(@RequestBody TagRequest request) {
        return tagger.tag(request.ids(), request.add(), request.remove(), Boolean.TRUE.equals(request.wholeThread()));
    }

    /** The tags of exactly these chats, the most used first: what Tag selected offers to take off. */
    @PostMapping("/tags/summary")
    List<PromptTagger.TagCount> tagSummary(@RequestBody TagSummaryRequest request) {
        return tagger.summary(request.ids(), Boolean.TRUE.equals(request.wholeThread()));
    }

    @PostMapping("/bulk-delete")
    Map<String, Integer> bulkDelete(@RequestBody BulkDeleteRequest request) {
        return Map.of("deleted", service.bulkDelete(request.ids()));
    }

    /**
     * Search. {@code mode}: fulltext (default; "phrase", -exclude, OR, ^literal, -^literal) | fuzzy | exact | regex.
     * {@code scope}: all | prompt | response. {@code sort}: auto | relevance | newest | oldest | custom (the user's own
     * order of the starred chats).
     * {@code tags} / repeated {@code tag}: all must match. {@code field} is an alias of {@code scope}.
     * {@code from}/{@code to}: yyyy-MM-dd (whole days, inclusive) or ISO-8601. {@code starred=true}: only starred
     * exchanges. {@code contains} (repeated or comma-separated): only chats holding every kind named: code, image,
     * video, audio, highlight. {@code source}: only chats saved by this AI tool (its id, as {@code /facets} lists it).
     * Size 1..200. Each result says what's inside it ({@code contents}).
     */
    @GetMapping("/search")
    PageResult<PromptSummary> search(@RequestParam(required = false) String q,
            @RequestParam(required = false) String mode, @RequestParam(required = false) String scope,
            @RequestParam(required = false) String field, @RequestParam(required = false) String sort,
            @RequestParam(required = false) Long workspaceId, @RequestParam(required = false) String model,
            @RequestParam(required = false) List<String> tags, @RequestParam(required = false) List<String> tag,
            @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size,
            @RequestParam(required = false) Boolean starred, @RequestParam(required = false) List<String> contains,
            @RequestParam(required = false) String source) {
        return service.search(SearchCriteria.fromRequest(q, mode, scope != null ? scope : field, sort, workspaceId, model,
                allTags(tags, tag), from, to, page, size, starred).withContains(ContentKind.parse(contains))
                .withSource(source));
    }

    /**
     * Every chat a search finds, not only one page: how many ({@code total}) and the first {@code limit} (at most and
     * by default {@value PromptService#MAX_MATCHING}) in the order of the list, each with its workspace and whether it
     * is starred, to act on all of them at once. The same search and filters as {@code /search}, without page and size.
     */
    @GetMapping("/search/ids")
    MatchingChats matching(@RequestParam(required = false) String q,
            @RequestParam(required = false) String mode, @RequestParam(required = false) String scope,
            @RequestParam(required = false) String field, @RequestParam(required = false) String sort,
            @RequestParam(required = false) Long workspaceId, @RequestParam(required = false) String model,
            @RequestParam(required = false) List<String> tags, @RequestParam(required = false) List<String> tag,
            @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) Boolean starred, @RequestParam(required = false) List<String> contains,
            @RequestParam(required = false) String source, @RequestParam(required = false) Integer limit) {
        return service.matching(SearchCriteria.fromRequest(q, mode, scope != null ? scope : field, sort, workspaceId,
                model, allTags(tags, tag), from, to, 0, 1, starred).withContains(ContentKind.parse(contains))
                .withSource(source), limit);
    }

    /**
     * Chats per day of one month ({@code month}: yyyy-MM, default this month) for the calendar in the filters: the same
     * search and filters as {@code /search} except {@code from}/{@code to}, which picking a day sets. Days are local
     * days, as in the date filter; {@code previous}/{@code next} are the nearest days with chats outside the month.
     */
    @GetMapping("/calendar")
    PromptCalendar calendar(@RequestParam(required = false) String month, @RequestParam(required = false) String q,
            @RequestParam(required = false) String mode, @RequestParam(required = false) String scope,
            @RequestParam(required = false) String field, @RequestParam(required = false) Long workspaceId,
            @RequestParam(required = false) String model, @RequestParam(required = false) List<String> tags,
            @RequestParam(required = false) List<String> tag, @RequestParam(required = false) Boolean starred,
            @RequestParam(required = false) List<String> contains, @RequestParam(required = false) String source) {
        return service.calendar(SearchCriteria.fromRequest(q, mode, scope != null ? scope : field, null, workspaceId,
                model, allTags(tags, tag), null, null, 0, 1, starred).withContains(ContentKind.parse(contains))
                .withSource(source), month(month));
    }

    private static List<String> allTags(List<String> tags, List<String> tag) {
        return tags == null ? tag : tag == null ? tags : java.util.stream.Stream.concat(tags.stream(), tag.stream()).toList();
    }

    private static YearMonth month(String value) {
        if (value == null || value.isBlank()) {
            return YearMonth.now();
        }
        try {
            YearMonth month = YearMonth.parse(value.strip());
            if (month.getYear() >= 1 && month.getYear() <= 9999) {
                return month;
            }
        } catch (DateTimeParseException e) {
            // explained below
        }
        throw new BadRequestException("Invalid month \"" + value + "\" (use yyyy-MM, for example 2026-12)");
    }

    /**
     * The filters' choices: the models, the tags with their counts, how many chats hold each kind of content and the
     * AI tools ({@code sources}: each tool's id and its chats, most first).
     */
    @GetMapping("/facets")
    Facets facets(@RequestParam(required = false) Long workspaceId) {
        return service.facets(workspaceId);
    }

    record StarState(long id, java.time.Instant starredAt) {
    }

    record StarMove(String to, Long workspaceId) {
    }

    record MoveRequest(List<Long> ids, Long workspaceId, String workspace, Boolean wholeThread) {
    }

    record TagRequest(List<Long> ids, List<String> add, List<String> remove, Boolean wholeThread) {
    }

    record TagSummaryRequest(List<Long> ids, Boolean wholeThread) {
    }

    record BulkDeleteRequest(List<Long> ids) {
    }

    record BulkImportRequest(List<PromptInput> items) {
    }
}
