package com.kvn.promptstore.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.springframework.core.env.Environment;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import com.kvn.promptstore.airead.AiClients;
import com.kvn.promptstore.airead.AiReadService;
import com.kvn.promptstore.checklist.ChecklistService;
import com.kvn.promptstore.checklist.ChecklistView;
import com.kvn.promptstore.code.CodePage;
import com.kvn.promptstore.code.CodeQuery;
import com.kvn.promptstore.code.CodeService;
import com.kvn.promptstore.conversation.ConversationPage;
import com.kvn.promptstore.conversation.ConversationService;
import com.kvn.promptstore.highlight.ChatMark;
import com.kvn.promptstore.highlight.HighlightPage;
import com.kvn.promptstore.highlight.HighlightService;
import com.kvn.promptstore.note.NoteInput;
import com.kvn.promptstore.note.NoteService;
import com.kvn.promptstore.notebook.Notebook;
import com.kvn.promptstore.notebook.NotebookService;
import com.kvn.promptstore.note.NoteSummary;
import com.kvn.promptstore.prompt.BackupResult;
import com.kvn.promptstore.prompt.ConversationPart;
import com.kvn.promptstore.prompt.PromptInput;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.prompt.PromptSummary;
import com.kvn.promptstore.search.PageResult;
import com.kvn.promptstore.search.SearchCriteria;
import com.kvn.promptstore.search.SearchMode;
import com.kvn.promptstore.search.SearchScope;
import com.kvn.promptstore.search.SortOrder;
import com.kvn.promptstore.suggestion.SuggestionRequest;
import com.kvn.promptstore.suggestion.SuggestionService;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.trash.TrashService;
import com.kvn.promptstore.workspace.AiHidden;
import com.kvn.promptstore.workspace.Workspace;
import com.kvn.promptstore.workspace.WorkspaceService;

/**
 * MCP tools served at {@code /mcp} (server "prompt-backup"). Deliberately no tools that delete or move chats: that is
 * the user's to do, in the app or its API. An AI tool can only suggest it (suggest_change), for the user to apply.
 * Results are compact JSON text so agents can read them cheaply. A workspace the user hid from AI tools is not there
 * for these tools ({@link AiHidden}): every search and list leaves it out, a chat or note of it asked for by its id is
 * missing, with the words a missing one gets, and only saving to it (backup_prompt, save_note) works. Each search or
 * read is noted down for the user's list of what AI tools read ({@link AiReadService}): which tool, by the name it
 * gives when it connects, what it asked and which chats and notes it was given. A chat they find or read comes with
 * the passages its user marked in it ({@link HighlightService#marksOf}), so an AI tool tells the idea that was settled
 * on from the one that was ruled out, also where the chat's own words still argue for it.
 */
@Component
public class PromptBackupTools {

    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 200;
    /** The most of one highlighted passage search_highlights gives; get_prompt has the whole chat. */
    static final int MAX_PASSAGE = 2_000;
    /** The most marks of one chat a search result carries: its decisions, open questions and dead ends first. */
    static final int MARKS_IN_RESULTS = 5;
    /** The most marks of one chat get_prompt and get_conversation give (decisions, open questions, dead ends first). */
    static final int MARKS_IN_CHAT = 50;
    /** The most characters of a marked passage that go with its chat: enough to find it in the chat's text. */
    static final int MARK_QUOTE = 300;
    /** What the marks a chat carries are and what to do with them, in the words of each tool that gives them. */
    private static final String MARKS = "Each mark is a decision (settled), question (still open), dead_end (tried or "
            + "considered and ruled out) or highlight, in the question or the answer, word for word (quoteCut: "
            + "characters left out) with the user's note. Go by the marks over the chat's own words: build on a "
            + "decision, and don't suggest a dead end again, even where the chat argues for it, unless the user asks. "
            + "A mark with outdatedAt no longer holds since then (a decision replaced or reversed, a question "
            + "answered, a dead end worth trying again): it is history, so don't build on it.";

    private final PromptService prompts;
    private final NoteService notes;
    private final WorkspaceService workspaces;
    private final NotebookService notebooks;
    private final CodeService code;
    private final ConversationService conversations;
    private final SuggestionService suggestions;
    private final HighlightService highlights;
    private final AiHidden aiHidden;
    private final AiReadService reads;
    private final ChecklistService checklists;
    private final Environment environment;
    private final JsonMapper json;

    PromptBackupTools(PromptService prompts, NoteService notes, WorkspaceService workspaces, NotebookService notebooks,
            CodeService code, ConversationService conversations, SuggestionService suggestions,
            HighlightService highlights, AiHidden aiHidden, AiReadService reads, ChecklistService checklists,
            Environment environment, JsonMapper json) {
        this.checklists = checklists;
        this.prompts = prompts;
        this.notes = notes;
        this.workspaces = workspaces;
        this.notebooks = notebooks;
        this.code = code;
        this.conversations = conversations;
        this.suggestions = suggestions;
        this.highlights = highlights;
        this.aiHidden = aiHidden;
        this.reads = reads;
        this.environment = environment;
        this.json = json;
    }

    /** Notes down what the AI tool read, for its user's list: never fails the call. */
    private void read(McpTransportContext context, String tool, Map<String, Object> asked, long found, List<Long> chats,
            List<Long> notesGiven) {
        reads.record(McpRequestHeaders.userAgent(context), tool, asked, found, chats, notesGiven, Map.of());
    }

    /** The same, for chats that went with their marks: how many of each kind went along. */
    private void read(McpTransportContext context, String tool, Map<String, Object> asked, long found, List<Long> chats,
            Map<Long, List<ChatMark>> marks) {
        Map<String, Integer> kinds = new java.util.TreeMap<>();
        marks.values().forEach(of -> of.forEach(m -> kinds.merge(kindOf(m), 1, Integer::sum)));
        reads.record(McpRequestHeaders.userAgent(context), tool, asked, found, chats, List.of(), kinds);
    }

    /**
     * A chat's marks as an AI tool gets them (null for none): what each is, where, its words, the user's note, and when
     * it stopped holding (only for one that no longer holds).
     */
    private static List<Map<String, Object>> marks(List<ChatMark> of) {
        return of == null ? null : of.stream().map(m -> compact("id", m.id(), "kind", kindOf(m),
                "in", "prompt".equals(m.field()) ? "question" : "answer", "quote", m.quote(),
                "quoteCut", m.quoteCut() > 0 ? m.quoteCut() : null, "note", m.note(),
                "markedAt", m.markedAt().toString(),
                "outdatedAt", m.outdatedAt() == null ? null : m.outdatedAt().toString())).toList();
    }

    /** How many marks of a chat were left out because it has more than go with it; null when none were. */
    private static Integer marksMore(List<ChatMark> of) {
        return of == null || of.getFirst().ofChat() <= of.size() ? null : of.getFirst().ofChat() - of.size();
    }

    /** A mark's kind as AI tools read it: a plain one is a highlight. */
    private static String kindOf(ChatMark mark) {
        return mark.kind() == null ? "highlight" : mark.kind();
    }

    /** A search in a workspace that isn't there for AI tools: noted down as finding nothing. */
    private String nothingFound(McpTransportContext context, String tool, Map<String, Object> asked) {
        read(context, tool, asked, 0, List.of(), List.of());
        return emptyResult();
    }

    /** A chat of a workspace hidden from AI tools is, for them, a chat that isn't there. */
    private void readableChat(long id) {
        if (aiHidden.chat(id)) {
            throw PromptService.notFound(id);
        }
    }

    /** A note of a workspace hidden from AI tools is, for them, a note that isn't there. */
    private void readableNote(long id) {
        if (aiHidden.note(id)) {
            throw NoteService.notFound(id);
        }
    }

    @McpTool(name = "backup_prompt", title = "Back up prompt and response",
            description = """
                    Back up one chat exchange verbatim. Call this exactly once after EVERY final answer you give: \
                    pass the user's message as `prompt` and your complete final answer as `response`, both copied \
                    character-for-character (no summarising, no truncation). `workspace` is the project root folder \
                    name (created automatically). Re-sending an identical exchange is harmless (deduplicated).""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String backupPrompt(
            @McpToolParam(description = "Workspace / project name, e.g. the repository folder name") String workspace,
            @McpToolParam(description = "The user's prompt, verbatim") String prompt,
            @McpToolParam(description = "Your complete final response, verbatim (markdown kept as-is)") String response,
            @McpToolParam(required = false, description = "Model id that produced the response, e.g. claude-opus-5-5")
            String model,
            @McpToolParam(required = false, description = "Client id, e.g. claude-code-mcp or copilot-mcp") String source,
            @McpToolParam(required = false, description = "Optional short topic tags, e.g. [\"kafka\", \"retry\"]")
            List<String> tags,
            @McpToolParam(required = false, description = "Optional chat/session id to group exchanges")
            String conversationId,
            @McpToolParam(required = false, description = "Absolute path of the workspace root folder, if known")
            String workspacePath) {
        return ToolErrors.plain("backupPrompt", () -> {
            BackupResult result = prompts.backup(new PromptInput(workspace, null, prompt, response, model, source, tags,
                    conversationId, null, workspacePath, null), "mcp");
            return result.duplicate()
                    ? "Already backed up as #" + result.id() + " in workspace \"" + result.workspace() + "\" (duplicate ignored)."
                    : "Backed up as #" + result.id() + " in workspace \"" + result.workspace() + "\".";
        });
    }

    @McpTool(name = "search_prompts", title = "Search backed-up prompts",
            description = """
                    Search earlier backed-up prompts and responses. Full-text syntax: words, "exact phrase", -exclude, \
                    OR, ^literal for verbatim code tokens (e.g. ^@Transactional). Returns previews; use get_prompt for \
                    the full text. A chat its user marked passages in carries `marks`, the first few (marksMore: how \
                    many more; decisions, open questions and dead ends come before plain highlights).\s""" + MARKS,
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String searchPrompts(
            @McpToolParam(description = "Search text") String query,
            @McpToolParam(required = false, description = "Limit to this workspace name") String workspace,
            @McpToolParam(required = false, description = "fulltext (default), fuzzy, exact or regex") String mode,
            @McpToolParam(required = false, description = "all (default), prompt or response") String scope,
            @McpToolParam(required = false, description = "Max results, default 10, max 200") Integer limit,
            @McpToolParam(required = false, description = "true: only answers the user starred (with an empty "
                    + "query, in the order the user put them in)") Boolean starred,
            @McpToolParam(required = false, description = "Only chats saved by this AI tool, its id as in each result's "
                    + "source, e.g. copilot-mcp") String source,
            McpTransportContext context) {
        return ToolErrors.plain("searchPrompts", () -> {
            Map<String, Object> asked = compact("query", query, "workspace", workspace, "mode", mode, "scope", scope,
                    "limit", limit, "starred", starred, "source", source);
            Optional<Long> workspaceId = workspaceFilter(workspace);
            if (workspaceId.isEmpty()) {
                return nothingFound(context, "search_prompts", asked);
            }
            PageResult<PromptSummary> page = prompts.search(new SearchCriteria(query, SearchMode.from(mode),
                    SearchScope.from(scope), SortOrder.AUTO, workspaceId.get() < 0 ? null : workspaceId.get(), null, null,
                    null, null, 0, limit(limit), Boolean.TRUE.equals(starred)).withSource(source).forAiTools());
            List<Long> ids = page.items().stream().map(PromptSummary::id).toList();
            Map<Long, List<ChatMark>> marks = highlights.marksOf(ids, MARKS_IN_RESULTS, MARK_QUOTE);
            read(context, "search_prompts", asked, page.total(), ids, marks);
            return json.writeValueAsString(Map.of("total", page.total(), "items", page.items().stream().map(p -> compact(
                    "id", p.id(), "workspace", p.workspace(), "createdAt", p.createdAt().toString(), "model", p.model(),
                    "source", p.source(),
                    "prompt", p.promptSnippet() != null ? p.promptSnippet() : p.promptPreview(),
                    "response", p.responseSnippet() != null ? p.responseSnippet() : p.responsePreview(),
                    "tags", p.tags(), "starred", p.starredAt() != null ? Boolean.TRUE : null,
                    "marks", marks(marks.get(p.id())), "marksMore", marksMore(marks.get(p.id())))).toList()));
        });
    }

    @McpTool(name = "search_code", title = "Search code from earlier answers",
            description = """
                    Find code blocks in backed-up answers, newest first: every word of the query must appear in the \
                    code, ignoring case ("a phrase" in quotes; no other syntax, so -flags and % are code). Returns the \
                    code exactly, its language and the answer it came from (get_prompt for the whole answer). Use it \
                    to reuse code from earlier work instead of writing it again.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String searchCode(
            @McpToolParam(required = false, description = "Words or \"a phrase\" that must appear in the code")
            String query,
            @McpToolParam(required = false, description = "Language, e.g. python, shell, sql, java, yaml") String language,
            @McpToolParam(required = false, description = "Limit to this workspace name") String workspace,
            @McpToolParam(required = false, description = "Max results, default 10, max 50") Integer limit,
            McpTransportContext context) {
        return ToolErrors.plain("searchCode", () -> {
            Map<String, Object> asked = compact("query", query, "language", language, "workspace", workspace,
                    "limit", limit);
            Optional<Long> workspaceId = workspaceFilter(workspace);
            if (workspaceId.isEmpty()) {
                return nothingFound(context, "search_code", asked);
            }
            CodePage page = code.search(CodeQuery.of(query, language, workspaceId.get() < 0 ? null : workspaceId.get(),
                    false, null, null, 0, Math.min(limit(limit), 50)).forAiTools());
            read(context, "search_code", asked, page.total(), page.items().stream().map(c -> c.promptId()).toList(),
                    List.of());
            return json.writeValueAsString(Map.of("total", page.total(), "items", page.items().stream().map(c -> compact(
                    "promptId", c.promptId(), "language", c.language(), "lines", c.lines(), "workspace", c.workspace(),
                    "createdAt", c.createdAt().toString(), "question", c.question(), "code", c.code(),
                    "truncated", c.truncated() ? Boolean.TRUE : null)).toList()));
        });
    }

    @McpTool(name = "search_highlights", title = "Read the decisions, open questions and dead ends the user marked",
            description = """
                    Read the passages the user marked in their saved chats, newest first: decisions (what was \
                    settled), open questions (what is still to settle), dead ends (what was tried or considered and \
                    ruled out) and plain highlights, each word for word with the user's note, the day it was marked \
                    and the chat it is in (read that chat with get_prompt or get_conversation). kind \
                    "decision,question,dead_end" is a project's record: read it when you start work on a project, or \
                    when the user asks what was decided, what is still open or what didn't work; build on their \
                    decisions instead of asking again, and don't suggest a dead end again unless the user asks. \
                    `query` finds words in the passages and their notes. Marks the user said no longer hold (a \
                    decision replaced or reversed, a question answered, a dead end worth trying again) are left out: \
                    outdated=true gives them too, after the others, each with outdatedAt, for how things changed.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String searchHighlights(
            @McpToolParam(required = false, description = "Words or \"a phrase\" of the passage or its note, in any "
                    + "case") String query,
            @McpToolParam(required = false, description = "Limit to this workspace name") String workspace,
            @McpToolParam(required = false, description = "decision, question or dead_end, or several "
                    + "comma-separated (decision,question,dead_end for a project's record); omit for every highlight")
            String kind,
            @McpToolParam(required = false, description = "Max results, default 20, max 100") Integer limit,
            @McpToolParam(required = false, description = "true: also the marks that no longer hold, each with "
                    + "outdatedAt (default false: only what still holds)") Boolean outdated,
            McpTransportContext context) {
        return ToolErrors.plain("searchHighlights", () -> {
            Map<String, Object> asked = compact("query", query, "workspace", workspace, "kind", kind, "limit", limit,
                    "outdated", outdated);
            Optional<Long> workspaceId = workspaceFilter(workspace);
            if (workspaceId.isEmpty()) {
                return nothingFound(context, "search_highlights", asked);
            }
            HighlightPage page = highlights.search(query, workspaceId.get() < 0 ? null : workspaceId.get(),
                    kind == null ? null : List.of(kind), 0,
                    limit == null || limit <= 0 ? 20 : Math.min(limit, HighlightService.MAX_SIZE), true,
                    Boolean.TRUE.equals(outdated));
            read(context, "search_highlights", asked, page.total(),
                    page.items().stream().map(h -> h.promptId()).toList(), List.of());
            return json.writeValueAsString(Map.of("total", page.total(), "items", page.items().stream().map(h -> compact(
                    "id", h.id(), "kind", h.kind(), "quote", h.quote().length() > MAX_PASSAGE
                            ? h.quote().substring(0, MAX_PASSAGE) : h.quote(),
                    "quoteCut", h.quote().length() > MAX_PASSAGE ? h.quote().length() - MAX_PASSAGE : null,
                    "note", h.note(), "markedAt", h.createdAt().toString(),
                    "outdatedAt", h.outdatedAt() == null ? null : h.outdatedAt().toString(), "promptId", h.promptId(),
                    "in", "prompt".equals(h.field()) ? "question" : "answer", "question", h.promptPreview(),
                    "conversation", h.conversationTitle(), "workspace", h.workspace(), "source", h.source()))
                    .toList()));
        });
    }

    /** The answers list_checklists gives at a time, by default and at most. */
    static final int CHECKLISTS_DEFAULT = 5;
    static final int CHECKLISTS_MOST = 20;
    /** The most items of one answer a list gives; with the answer's id, every item. */
    static final int ITEMS_IN_LIST = 50;
    /** Who ticked an item, for an AI tool whose name PromptBackup doesn't know. */
    static final String SOME_AI_TOOL = "an AI tool";

    @McpTool(name = "list_checklists", title = "Read what's left on the user's checklists",
            description = """
                    Read the checklists in the user's saved answers (to-do lists written as "- [ ] step"), newest \
                    first: for each answer its id, workspace, conversation and question, itemCount and how many are \
                    left, and its items, each with its position, words (text), done and key (what \
                    tick_checklist_item needs). By default only the items left to do, of the answers that have \
                    some; state=all gives every item of every checklist. Use it when the user asks to carry on with \
                    a plan or to-do list from an earlier chat, or what is left to do in a project (workspace = the \
                    project's folder name); then do the items and tick them off with tick_checklist_item. An item \
                    someone ticked has tickedBy (the AI tool's name, or user) and tickedAt. A list gives `limit` \
                    answers at a time (next: the page to ask for next) and at most 50 items of an answer \
                    (checklistMore: how many more); id gives one answer's whole checklist.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String listChecklists(
            @McpToolParam(required = false, description = "Limit to this workspace name, e.g. the project's folder "
                    + "name") String workspace,
            @McpToolParam(required = false, description = "Words that must all be in the question, the answer or the "
                    + "conversation's name, in any case") String query,
            @McpToolParam(required = false, description = "open (default: only the items left to do) or all (every "
                    + "item, done or not)") String state,
            @McpToolParam(required = false, description = "The id of one answer (from a list, search_prompts or "
                    + "get_conversation): its whole checklist") Long id,
            @McpToolParam(required = false, description = "Answers at a time, default 5, max 20") Integer limit,
            @McpToolParam(required = false, description = "Page: 0 = the first (default); next from the previous "
                    + "list") Integer page,
            McpTransportContext context) {
        return ToolErrors.plain("listChecklists", () -> {
            Map<String, Object> asked = compact("workspace", workspace, "query", query, "state", state, "id", id,
                    "limit", limit, "page", page);
            boolean all = "all".equals(state);
            if (state != null && !state.isBlank() && !all && !"open".equals(state)) {
                throw new com.kvn.promptstore.web.BadRequestException("state must be open (the items left to do) or "
                        + "all (every item, done or not), not \"" + state + "\"");
            }
            if (id != null) {
                readableChat(id);
                ChecklistView.Listed one = checklists.listed(id);
                read(context, "list_checklists", asked, 1, List.of(id), List.of());
                return json.writeValueAsString(Map.of("total", 1, "items",
                        List.of(checklistAnswer(one, all, Integer.MAX_VALUE))));
            }
            Optional<Long> workspaceId = workspaceFilter(workspace);
            if (workspaceId.isEmpty()) {
                return nothingFound(context, "list_checklists", asked);
            }
            int size = limit == null || limit <= 0 ? CHECKLISTS_DEFAULT : Math.min(limit, CHECKLISTS_MOST);
            int from = page == null || page < 0 ? 0 : page;
            ChecklistView.Page found = checklists.list(query, workspaceId.get() < 0 ? null : workspaceId.get(),
                    all ? "all" : "open", from, size, true);
            read(context, "list_checklists", asked, found.total(),
                    found.items().stream().map(ChecklistView.Listed::id).toList(), List.of());
            return json.writeValueAsString(compact("total", found.total(), "items", found.items().stream()
                    .map(a -> checklistAnswer(a, all, ITEMS_IN_LIST)).toList(),
                    "next", (long) (from + 1) * size < found.total() ? from + 1 : null));
        });
    }

    /** An answer's checklist as an AI tool reads it: the items left to do (all: every item), at most {@code most}. */
    private static Map<String, Object> checklistAnswer(ChecklistView.Listed a, boolean all, int most) {
        List<ChecklistView.Item> shown = a.items().stream().filter(i -> all || !i.done()).toList();
        return compact("id", a.id(), "workspace", a.workspace(), "conversation", a.conversationTitle(),
                "questionName", a.questionName(), "question", a.question(), "createdAt", a.createdAt().toString(),
                "itemCount", a.total(), "left", a.open(),
                "checklist", shown.stream().limit(most).map(i -> compact("position", i.position(), "text", i.text(),
                        "done", i.done(), "key", i.key(),
                        "tickedBy", i.tickedBy() != null ? i.tickedBy() : i.tickedAt() != null ? "user" : null,
                        "tickedAt", i.tickedAt() == null ? null : i.tickedAt().toString())).toList(),
                "checklistMore", shown.size() > most ? shown.size() - most : null);
    }

    @McpTool(name = "tick_checklist_item", title = "Tick off an item of a checklist",
            description = """
                    Tick off an item of a checklist in the user's saved answers once you have done it, so the user \
                    sees what is left under Checklists in PromptBackup; done=false unticks it. Give the answer's id, \
                    the item's position and its key, all from list_checklists. Only the tick changes, never the \
                    answer's text, and the user sees that you ticked it and when. If the answer was edited and the \
                    item at that position has other words now, nothing is ticked: read the checklist again with \
                    list_checklists. Tick off only what is really done.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String tickChecklistItem(
            @McpToolParam(description = "The answer's id (from list_checklists)") long id,
            @McpToolParam(description = "The item's position (from list_checklists; 0 = the answer's first item)")
            int position,
            @McpToolParam(description = "The item's key (from list_checklists): it names the item by its words")
            String key,
            @McpToolParam(required = false, description = "true (default) ticks it off as done; false unticks it")
            Boolean done,
            McpTransportContext context) {
        return ToolErrors.plain("tickChecklistItem", () -> {
            if (key == null || key.isBlank()) {
                throw new com.kvn.promptstore.web.BadRequestException(
                        "key is required: the item's key, as list_checklists gives it");
            }
            readableChat(id);
            boolean tick = !Boolean.FALSE.equals(done);
            String by = Optional.ofNullable(AiClients.name(McpRequestHeaders.userAgent(context))).orElse(SOME_AI_TOOL);
            ChecklistView.Ticked ticked;
            try {
                ticked = checklists.tick(id, position, key, tick, by);
            } catch (com.kvn.promptstore.web.ConflictException e) {
                throw new com.kvn.promptstore.web.ConflictException(e.getMessage() + " with list_checklists.");
            }
            read(context, "tick_checklist_item", compact("id", id, "position", position, "done", tick), 1,
                    List.of(id), List.of());
            String left = ticked.open() > 0
                    ? ticked.open() + " of " + ticked.total() + (ticked.total() == 1 ? " item" : " items") + " left"
                    : ticked.total() == 1 ? "the checklist is done" : "all " + ticked.total() + " items are done";
            return (tick ? "Ticked off item " : "Unticked item ") + position + " of chat #" + id + " (“"
                    + Text.truncate(ticked.text(), 80) + "”): " + left + ".";
        });
    }

    @McpTool(name = "star_prompt", title = "Star a backed-up answer",
            description = """
                    Star a backed-up exchange so the user finds it again in one click (the Starred view in \
                    PromptBackup), or remove the star with starred=false. Use it when the user asks to star, pin or \
                    favourite an answer; the id comes from backup_prompt ("Backed up as #12") or search_prompts.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String starPrompt(
            @McpToolParam(description = "Prompt entry id (from backup_prompt or search_prompts)") long id,
            @McpToolParam(required = false, description = "false removes the star; default true") Boolean starred) {
        return ToolErrors.plain("starPrompt", () -> {
            readableChat(id);
            if (Boolean.FALSE.equals(starred)) {
                prompts.unstar(id);
                return "Removed the star from #" + id + ".";
            }
            prompts.star(id);
            return "Starred #" + id + ": it's in the Starred view in PromptBackup.";
        });
    }

    private static final java.time.format.DateTimeFormatter REMIND_DAY =
            java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM uuuu", java.util.Locale.ENGLISH);

    @McpTool(name = "set_reminder", title = "Remind the user of a backed-up answer",
            description = """
                    Put a backed-up exchange on the user's Reminders in PromptBackup for a day, so they come back to \
                    it: from that day on it is listed first under Reminders. Give the day as on (yyyy-MM-dd) or as days \
                    from today (1 = tomorrow, 7 = in a week); remove=true takes the reminder off. Use it when the user \
                    asks to be reminded of an answer or to come back to it later; the id comes from backup_prompt \
                    ("Backed up as #12") or search_prompts.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String setReminder(
            @McpToolParam(description = "Prompt entry id (from backup_prompt or search_prompts)") long id,
            @McpToolParam(required = false, description = "The day to come back to it, yyyy-MM-dd") String on,
            @McpToolParam(required = false, description = "Instead of on: days from today, 1 = tomorrow, 7 = in a week")
            Integer days,
            @McpToolParam(required = false, description = "true takes the reminder off") Boolean remove) {
        return ToolErrors.plain("setReminder", () -> {
            if (Boolean.TRUE.equals(remove)) {
                readableChat(id);
                prompts.removeReminder(id);
                return "Removed the reminder from #" + id + ".";
            }
            String day;
            if (on != null && !on.isBlank()) {
                day = on;
            } else if (days != null) {
                if (days < 1) {
                    throw new com.kvn.promptstore.web.BadRequestException(
                            "days must be 1 (tomorrow) or more; for today, give on as today's date");
                }
                day = java.time.LocalDate.now().plusDays(days).toString();
            } else {
                throw new com.kvn.promptstore.web.BadRequestException(
                        "Say when: on (yyyy-MM-dd) or days from today (1 = tomorrow, 7 = in a week)");
            }
            PromptService.remindDay(day); // a bad day is refused first, as for any chat
            readableChat(id);
            java.time.LocalDate set = prompts.remind(id, day);
            return "Reminder set: #" + id + " comes back under Reminders in PromptBackup on " + REMIND_DAY.format(set)
                    + ".";
        });
    }

    @McpTool(name = "suggest_change", title = "Suggest a change to the user's chats",
            description = """
                    Suggest a change to the user's saved chats, for them to approve: move chats to a workspace \
                    (action move: ids and workspace, an existing name or a new one), name a conversation (action \
                    rename: the id of any chat of it and name), delete chats (action delete: ids), mark a passage of \
                    a chat as a decision, an open question or a dead end (action mark: the chat's id in ids, kind and \
                    quote, with an optional note), or say decisions, open questions or dead ends the user marked no \
                    longer hold (action outdated: marks, their ids). It changes nothing: the suggestion waits under \
                    Suggestions in PromptBackup until the user applies it (they can leave chats or marks out) or \
                    dismisses it. Give why in one short sentence the user reads first. Use move, rename and delete \
                    when the user asks to tidy up, sort, organise or clean up their chats: find them with \
                    search_prompts or list_conversations, then make one suggestion per group of chats. Use mark when \
                    the user settles something, leaves a question open or rules something out in a chat you saved \
                    (quote its words exactly, a sentence or two; not for every answer), and outdated when a decision \
                    they marked is replaced or reversed, an open question answered, or a dead end worth trying \
                    again.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String suggestChange(
            @McpToolParam(description = "move, rename, delete, mark or outdated") String action,
            @McpToolParam(required = false, description = "Ids of the chats (from search_prompts or "
                    + "list_conversations); for rename, one id of the conversation; for mark, the id of the chat with "
                    + "the words") List<Long> ids,
            @McpToolParam(required = false, description = "For move: the workspace to move them to; a new name makes "
                    + "a new workspace") String workspace,
            @McpToolParam(required = false, description = "For rename: the conversation's new name") String name,
            @McpToolParam(required = false, description = "For mark: decision, question (an open one) or dead_end")
            String kind,
            @McpToolParam(required = false, description = "For mark: the words to mark, copied from the chat's "
                    + "question or answer (markdown may stay): one passage, at most 2,000 characters") String quote,
            @McpToolParam(required = false, description = "For mark: a short note to keep with it, e.g. what was "
                    + "weighed") String note,
            @McpToolParam(required = false, description = "For outdated: the ids of the marks that no longer hold "
                    + "(the id of each in search_highlights, or of a chat's marks)") List<Long> marks,
            @McpToolParam(required = false, description = "Why, in one short sentence the user reads before deciding")
            String why,
            @McpToolParam(required = false, description = "Client id, e.g. claude-code-mcp or copilot-mcp") String source) {
        return ToolErrors.plain("suggestChange", () -> {
            SuggestionService.Created made = suggestions.suggest(new SuggestionRequest(action, ids, workspace, name,
                    why, source, kind, quote, note, marks), true);
            String where = "under Suggestions in PromptBackup (http://localhost:"
                    + environment.getProperty("local.server.port", environment.getProperty("server.port", "18080"))
                    + "/?view=suggestions)";
            if (made.duplicate()) {
                return "Already suggested as #" + made.id() + ": it is waiting for the user " + where + ".";
            }
            String chats = made.chats() + (made.chats() == 1 ? " chat" : " chats");
            String what = switch (made.action()) {
                case "move" -> "move " + chats + " to “" + made.workspace() + "”"
                        + (made.newWorkspace() ? " (a new workspace)" : "");
                case "rename" -> "name the conversation “" + made.title() + "”"
                        + (made.previousTitle() == null ? "" : " (now “" + made.previousTitle() + "”)");
                case "mark" -> "mark “" + Text.truncate(made.quote(), 120) + "” as " + KIND_WORDS.get(made.kind())[2]
                        + " in the " + ("prompt".equals(made.field()) ? "question" : "answer") + " of chat #"
                        + ids.getFirst();
                case "outdated" -> "say that " + noLongerHold(made.marks(), made.kinds());
                default -> "delete " + chats + " (they would wait " + TrashService.KEEP_DAYS
                        + " days in Recently deleted)";
            };
            return "Suggested #" + made.id() + ": " + what + ". Nothing has changed: the user applies or dismisses it "
                    + where + ".";
        });
    }

    /** A kind of mark in words: one, many, and with its article. */
    private static final Map<String, String[]> KIND_WORDS = Map.of(
            "decision", new String[] {"decision", "decisions", "a decision"},
            "question", new String[] {"open question", "open questions", "an open question"},
            "dead_end", new String[] {"dead end", "dead ends", "a dead end"});

    /**
     * "1 decision no longer holds", "2 open questions were answered", "3 marks no longer hold (2 decisions and 1 dead
     * end)": what an outdated suggestion says of its marks.
     */
    private static String noLongerHold(int marks, Map<String, Integer> kinds) {
        if (kinds.size() == 1) {
            Map.Entry<String, Integer> only = kinds.entrySet().iterator().next();
            String words = marks + " " + KIND_WORDS.get(only.getKey())[marks == 1 ? 0 : 1];
            return words + ("question".equals(only.getKey()) ? (marks == 1 ? " was answered" : " were answered")
                    : (marks == 1 ? " no longer holds" : " no longer hold"));
        }
        List<String> each = kinds.entrySet().stream()
                .map(k -> k.getValue() + " " + KIND_WORDS.get(k.getKey())[k.getValue() == 1 ? 0 : 1]).toList();
        String list = each.size() == 1 ? each.getFirst()
                : String.join(", ", each.subList(0, each.size() - 1)) + " and " + each.getLast();
        return marks + " marks no longer hold (" + list + ")";
    }

    @McpTool(name = "list_notebooks", title = "List notebooks",
            description = """
                    List notebooks with their note counts — of one workspace (by name) or of all workspaces. Use it to \
                    reuse an existing notebook name when saving a note. An unknown workspace returns none.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String listNotebooks(
            @McpToolParam(required = false, description = "Workspace name; omit for all workspaces") String workspace,
            McpTransportContext context) {
        return ToolErrors.plain("listNotebooks", () -> {
            List<Notebook> found;
            if (workspace == null || workspace.isBlank()) {
                java.util.Set<Long> hidden = aiHidden.workspaces();
                found = notebooks.list(null).stream().filter(nb -> !hidden.contains(nb.workspaceId())).toList();
            } else {
                found = workspaceFilter(workspace).map(ws -> notebooks.list(ws)).orElse(List.of());
            }
            read(context, "list_notebooks", compact("workspace", workspace), found.size(), List.of(), List.of());
            return json.writeValueAsString(found.stream().map(nb -> Map.of("id", nb.id(), "workspace", nb.workspace(),
                    "name", nb.name(), "noteCount", nb.noteCount())).toList());
        });
    }

    /** Ordered map that leaves out null values (so agents never see the string "null"). */
    private static Map<String, Object> compact(Object... keyValues) {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            if (keyValues[i + 1] != null) {
                map.put((String) keyValues[i], keyValues[i + 1]);
            }
        }
        return map;
    }

    @McpTool(name = "get_prompt", title = "Get a backed-up exchange",
            description = "Return the full, verbatim prompt and response of a backed-up exchange by id, with `marks`: "
                    + "the passages its user marked in it, in the order of its text (marksMore: how many more). "
                    + MARKS,
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String getPrompt(@McpToolParam(description = "Prompt entry id (from search_prompts)") long id,
            McpTransportContext context) {
        return ToolErrors.plain("getPrompt", () -> {
            readableChat(id);
            ObjectNode chat = json.valueToTree(prompts.get(id));
            Map<Long, List<ChatMark>> marks = highlights.marksOf(List.of(id), MARKS_IN_CHAT, MARK_QUOTE);
            if (marks.containsKey(id)) {
                chat.set("marks", json.valueToTree(marks(marks.get(id))));
                Integer more = marksMore(marks.get(id));
                if (more != null) {
                    chat.put("marksMore", more);
                }
            }
            read(context, "get_prompt", compact("id", id), 1, List.of(id), marks);
            return json.writeValueAsString(chat);
        });
    }

    @McpTool(name = "list_conversations", title = "List earlier conversations",
            description = """
                    List the user's earlier conversations, one entry each, the last used first: its name (or its first \
                    question), how many questions it has, the AI tool, the workspace and when it started and was last \
                    used. Every AI tool PromptBackup keeps is in it (ChatGPT, Claude, Gemini, imports); a Claude Code \
                    or Copilot session counts as one conversation. `query` finds conversations by the words of their \
                    name or first question. Use it when the user refers to an earlier conversation ("continue our \
                    Kafka conversation", "what did we decide yesterday?"), then read it with get_conversation. To \
                    help tidy up, `atMostQuestions` and `quietForMonths` list only the short conversations nothing \
                    was added to for that long (none with a starred answer, a pin, a note kept from it, a highlight, \
                    a checklist item left to do or a reminder), each with its `chats`: never delete them yourself, \
                    offer the user to delete them with suggest_change (action delete, those chats).""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String listConversations(
            @McpToolParam(required = false, description = "Words or \"a phrase\" of the conversation's name or first "
                    + "question, in any case") String query,
            @McpToolParam(required = false, description = "Limit to this workspace name") String workspace,
            @McpToolParam(required = false, description = "recent (the last used first, default), started (the newest "
                    + "first), questions (the most first), name, or largest (the most space first: each then has "
                    + "`bytes`, its questions and answers plus its stored files, and `files`, how many)") String sort,
            @McpToolParam(required = false, description = "Max results, default 10, max 50") Integer limit,
            @McpToolParam(required = false, description = "Tidy up: only conversations of at most this many "
                    + "questions (1 to 50; 2 when only quietForMonths is given)") Integer atMostQuestions,
            @McpToolParam(required = false, description = "Tidy up: only conversations nothing was added to for this "
                    + "many months (1 to 120; 6 when only atMostQuestions is given)") Integer quietForMonths,
            McpTransportContext context) {
        return ToolErrors.plain("listConversations", () -> {
            Map<String, Object> asked = compact("query", query, "workspace", workspace, "sort", sort, "limit", limit,
                    "atMostQuestions", atMostQuestions, "quietForMonths", quietForMonths);
            ConversationService.Tidy tidy = ConversationService.Tidy.of(atMostQuestions, quietForMonths);
            Optional<Long> workspaceId = workspaceFilter(workspace);
            if (workspaceId.isEmpty()) {
                return nothingFound(context, "list_conversations", asked);
            }
            ConversationPage page = conversations.list(query, workspaceId.get() < 0 ? null : workspaceId.get(), sort,
                    0, Math.min(limit(limit), 50), tidy, true);
            read(context, "list_conversations", asked, page.total(),
                    page.items().stream().map(c -> c.firstId()).toList(), List.of());
            return json.writeValueAsString(Map.of("total", page.total(), "items", page.items().stream()
                    .map(c -> compact("id", c.firstId(), "name", c.title(), "firstQuestion", c.question(),
                            "kind", c.kind(), "questions", c.questions(), "workspace", c.workspace(),
                            "source", c.source(), "startedAt", c.startedAt().toString(),
                            "lastAt", c.lastAt().toString(), "starred", c.starred() > 0 ? c.starred() : null,
                            "bytes", c.bytes(), "files", c.files() != null && c.files() > 0 ? c.files() : null,
                            "chats", c.chatIds()))
                    .toList()));
        });
    }

    @McpTool(name = "get_conversation", title = "Read an earlier conversation",
            description = """
                    Read an earlier conversation word for word: every question with its answer, oldest first, and the \
                    conversation's name, AI tool, workspace and dates. `id` is any chat of it, from list_conversations \
                    or search_prompts. A long conversation comes in parts of about maxChars characters: `next` is \
                    where the next part starts (call again with from=next); from=-5 reads its last five questions, to \
                    pick up where it left off. A question or answer longer than a whole part is cut: promptCut and \
                    responseCut say how many characters were left out (get_prompt has it whole). A question where \
                    its user started a chapter has `chapter`, the name of the topic that begins there; one its user \
                    gave a name of its own has `questionName`, the short name they know it by; one its user \
                    set aside has `setAside: true`: a detour (a side question, or one needed only once), not the \
                    conversation's main line. A question its user marked passages in has `marks`, in the order of its \
                    text (marksMore: how many more).\s""" + MARKS,
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String getConversation(
            @McpToolParam(description = "Id of any chat of the conversation (from list_conversations or "
                    + "search_prompts)") long id,
            @McpToolParam(required = false, description = "Position of the first question to read: 1 = the first "
                    + "(default), next from the previous part, or negative to count from the end: -5 = the last five")
            Integer from,
            @McpToolParam(required = false, description = "About how many characters of questions and answers to "
                    + "return: default 30000, at least 1000, at most 60000") Integer maxChars,
            McpTransportContext context) {
        return ToolErrors.plain("getConversation", () -> {
            readableChat(id); // a conversation is in one workspace: the one of any of its chats
            ConversationPart part = prompts.readConversation(id, from, maxChars);
            // a session can hold chats hidden from AI tools besides this one: they are left out
            java.util.Set<Long> hidden = aiHidden.chats(part.items().stream().map(t -> t.id()).toList());
            List<ConversationPart.Turn> turns = part.items().stream().filter(t -> !hidden.contains(t.id())).toList();
            List<Long> ids = turns.stream().map(t -> t.id()).toList();
            Map<Long, List<ChatMark>> marks = highlights.marksOf(ids, MARKS_IN_CHAT, MARK_QUOTE);
            read(context, "get_conversation", compact("id", id, "from", from, "maxChars", maxChars), part.questions(),
                    ids, marks);
            return json.writeValueAsString(compact("kind", part.kind(), "name", part.title(),
                    "workspace", part.workspace(), "source", part.source(), "questions", part.questions(),
                    "startedAt", part.startedAt().toString(), "lastAt", part.lastAt().toString(),
                    "from", part.from(), "to", part.to(), "next", part.next(),
                    "items", turns.stream().map(t -> compact("position", t.position(), "id", t.id(),
                            "chapter", t.chapter(), "questionName", t.questionName(),
                            "createdAt", t.createdAt().toString(), "model", t.model(),
                            "starred", t.starredAt() != null ? Boolean.TRUE : null,
                            "setAside", t.setAsideAt() != null ? Boolean.TRUE : null, "prompt", t.prompt(),
                            "response", t.response(), "promptCut", t.promptCut() > 0 ? t.promptCut() : null,
                            "responseCut", t.responseCut() > 0 ? t.responseCut() : null,
                            "marks", marks(marks.get(t.id())), "marksMore", marksMore(marks.get(t.id())))).toList()));
        });
    }

    @McpTool(name = "list_workspaces", title = "List workspaces",
            description = "List workspaces (projects) with their number of backed-up prompts and notes, and whether "
                    + "the user archived them (taken out of the sidebar's list; saving to one brings it back). "
                    + "Workspaces the user hid from AI tools are not listed, and nothing in them can be found or read "
                    + "with these tools; saving to one still works.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String listWorkspaces(McpTransportContext context) {
        return ToolErrors.plain("listWorkspaces", () -> {
            List<Workspace> all = workspaces.list().stream().filter(w -> w.aiHiddenAt() == null).toList();
            read(context, "list_workspaces", Map.of(), all.size(), List.of(), List.of());
            return json.writeValueAsString(all.stream().map(w -> Map.of("id", w.id(), "name", w.name(),
                    "promptCount", w.promptCount(), "noteCount", w.noteCount(), "archived", w.archivedAt() != null))
                    .toList());
        });
    }

    @McpTool(name = "save_note", title = "Save a note",
            description = """
                    Save a durable note in a workspace notebook ("My Notes › General" by default): facts worth \
                    remembering, e.g. where code lives, decisions, commands. Only use when the user explicitly asks \
                    to save, keep or note something.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = false,
                    openWorldHint = false))
    public String saveNote(
            @McpToolParam(description = "Workspace / project name") String workspace,
            @McpToolParam(required = false, description = "Short title (derived from the content when blank)")
            String title,
            @McpToolParam(description = "Note content (markdown), stored verbatim") String content,
            @McpToolParam(required = false, description = "Notebook name, default General") String notebook,
            @McpToolParam(required = false, description = "Optional tags") List<String> tags,
            @McpToolParam(required = false, description = "The user's question that produced this knowledge, verbatim")
            String sourcePrompt,
            @McpToolParam(required = false, description = "Model id that produced the content") String model) {
        return ToolErrors.plain("saveNote", () -> {
            var note = notes.create(new NoteInput(workspace, null, notebook, null, title, content, tags, null, model, null,
                    sourcePrompt), "mcp");
            return savedNote(note);
        });
    }

    @McpTool(name = "promote_prompt_to_note", title = "Save a backed-up answer as a note",
            description = """
                    Save a backed-up exchange as a note: the response becomes the note content and the prompt is kept \
                    as its source. Only use when the user explicitly asks to keep or note an earlier answer.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false, idempotentHint = false,
                    openWorldHint = false))
    public String promotePromptToNote(
            @McpToolParam(description = "Prompt entry id (from backup_prompt or search_prompts)") long id,
            @McpToolParam(required = false, description = "Notebook name, default General") String notebook,
            @McpToolParam(required = false, description = "Title (derived from the prompt when blank)") String title,
            @McpToolParam(required = false, description = "Replacement tags (default: the prompt's tags)")
            List<String> tags,
            @McpToolParam(required = false, description = "Keep the prompt text as the note's source (default true)")
            Boolean includePrompt) {
        return ToolErrors.plain("promotePromptToNote", () -> {
            readableChat(id);
            return savedNote(notes.promote(id, new NoteService.PromoteRequest(null, notebook, title, tags, includePrompt)));
        });
    }

    @McpTool(name = "search_notes", title = "Search notes",
            description = """
                    Search saved notes (title, content and tags) with the same syntax as search_prompts. Without a \
                    query, lists the most recently updated notes. All given tags must match.""",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String searchNotes(
            @McpToolParam(required = false, description = "Search text; omit to list the newest notes") String query,
            @McpToolParam(required = false, description = "Limit to this workspace name") String workspace,
            @McpToolParam(required = false, description = "Limit to this notebook name") String notebook,
            @McpToolParam(required = false, description = "Only notes having all these tags") List<String> tags,
            @McpToolParam(required = false, description = "Max results, default 10, max 200") Integer limit,
            @McpToolParam(required = false, description = "Page number, default 0") Integer page,
            McpTransportContext context) {
        return ToolErrors.plain("searchNotes", () -> {
            Map<String, Object> asked = compact("query", query, "workspace", workspace, "notebook", notebook,
                    "tags", tags, "limit", limit, "page", page);
            Optional<Long> workspaceId = workspaceFilter(workspace);
            if (workspaceId.isEmpty()) {
                return nothingFound(context, "search_notes", asked);
            }
            PageResult<NoteSummary> found = notes.search(new SearchCriteria(query, SearchMode.FULLTEXT, SearchScope.ALL,
                    SortOrder.AUTO, workspaceId.get() < 0 ? null : workspaceId.get(), null, tags, null, null,
                    page == null ? 0 : page, limit(limit)).forAiTools(), null, notebook);
            read(context, "search_notes", asked, found.total(), List.of(),
                    found.items().stream().map(NoteSummary::id).toList());
            return json.writeValueAsString(Map.of("total", found.total(), "items", found.items().stream().map(n -> compact(
                    "id", n.id(), "workspace", n.workspace(), "notebook", n.notebook(), "title", n.title(),
                    "content", n.contentPreview(), "updatedAt", n.updatedAt().toString())).toList()));
        });
    }

    private static String savedNote(com.kvn.promptstore.note.Note note) {
        return "Saved note #" + note.id() + " in workspace \"" + note.workspace() + "\" › \"" + note.notebook() + "\".";
    }

    @McpTool(name = "get_note", title = "Get a note",
            description = "Return a saved note in full by id.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true,
                    openWorldHint = false))
    public String getNote(@McpToolParam(description = "Note id (from search_notes)") long id,
            McpTransportContext context) {
        return ToolErrors.plain("getNote", () -> {
            readableNote(id);
            String note = json.writeValueAsString(notes.get(id));
            read(context, "get_note", compact("id", id), 1, List.of(), List.of(id));
            return note;
        });
    }

    /**
     * -1 = no filter; empty = a named workspace that does not exist, or that the user hid from AI tools (so nothing can
     * match).
     */
    private Optional<Long> workspaceFilter(String workspace) {
        if (workspace == null || workspace.isBlank()) {
            return Optional.of(-1L);
        }
        return workspaces.findByName(workspace).filter(w -> w.aiHiddenAt() == null).map(Workspace::id);
    }

    private String emptyResult() {
        return json.writeValueAsString(Map.of("total", 0, "items", List.of()));
    }

    private static int limit(Integer limit) {
        return limit == null || limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
    }
}
