package com.kvn.promptstore.backup;

import java.time.Instant;
import java.util.List;
import com.kvn.promptstore.secret.BlankedMask;

/**
 * The {@value #FORMAT} format, version {@value #VERSION}: every workspace, notebook, prompt and note with its
 * timestamps, plus (since version 2) every stored attachment with its bytes (base64); text is exported verbatim. Ids
 * are the exporting database's and only link records inside the file, except attachment ids: those are the SHA-256 of
 * the bytes, the same in every database, so note Markdown that shows an attachment needs no rewriting. Version 1
 * files (no attachments) are still read. Prompts may carry {@code starredAt} (when someone starred them) and
 * {@code starRank} (the starred chat's place in the Starred list, lowest first), and the file
 * may carry {@code savedSearches}, {@code templates}, {@code highlights} and {@code blankedSecrets} (of each key or
 * password blanked out, a SHA-256 and a length, never the value: Sync to cloud on the restoring PC then masks its other
 * copies too); these were added later without a new version: older apps ignore them, and files without them import
 * unstarred and without saved searches, templates, highlights or those.
 */
public record BackupDocument(String format, Integer version, Instant exportedAt, List<WorkspaceRow> workspaces,
        List<NotebookRow> notebooks, List<PromptRow> prompts, List<NoteRow> notes, List<AttachmentRow> attachments,
        List<SavedSearchRow> savedSearches, List<TemplateRow> templates, List<HighlightRow> highlights,
        List<BlankedMask.Kept> blankedSecrets) {

    public static final String FORMAT = "promptbackup-export";
    public static final int VERSION = 2;

    /**
     * {@code archivedAt}: when it was taken out of the sidebar's list, null while in it; {@code aiHiddenAt}: when the
     * user hid it from AI tools, null while they read it; {@code color}: the colour its user gave it, null for none;
     * {@code listRank}: its place in its user's own order of the workspaces, lowest first, null while they were
     * listed by name (all four absent in older files).
     */
    public record WorkspaceRow(long id, String name, String description, String path, Instant createdAt,
            Instant archivedAt, Instant aiHiddenAt, String color, Long listRank) {
    }

    /** {@code noteOrder}: how it lists its notes, null for the usual order (absent in older files). */
    public record NotebookRow(long id, long workspaceId, String name, Instant createdAt, String noteOrder) {
    }

    /**
     * {@code setAsideAt}: when its user set the question aside, a detour of its conversation; {@code aiPinnedAt}:
     * when its conversation was pinned for AI tools; {@code questionName}: the short name its user gave the question;
     * {@code pinnedAt}: when its conversation was pinned to the top; {@code checklistTicks}: its user's ticks on the
     * checklist items of the answer, each naming its item by place and words; {@code pinRank}: its conversation's
     * place in the Pinned list, lowest first (null: none; all six absent in older files).
     */
    public record PromptRow(long id, long workspaceId, String prompt, String response, String model, String source,
            String conversationId, List<String> tags, Instant createdAt, Instant updatedAt, List<String> autoTags,
            Short taggedVersion, Instant starredAt, String conversationTitle, String chapter,
            java.time.LocalDate remindOn, Long starRank, Instant setAsideAt, Instant aiHiddenAt,
            Instant aiPinnedAt, String questionName, Instant pinnedAt,
            List<com.kvn.promptstore.checklist.ChecklistTick> checklistTicks, Long pinRank) {
    }

    public record NoteRow(long id, long workspaceId, long notebookId, String title, String content, List<String> tags,
            String source, String model, Long sourcePromptId, String sourcePrompt, Instant createdAt, Instant updatedAt,
            List<String> autoTags, Short taggedVersion, Instant aiPinnedAt) {
    }

    public record AttachmentRow(String id, String contentType, String filename, String sourceUrl, Instant createdAt,
            byte[] data) {
    }

    /**
     * A saved search with the search box's values ({@code view} prompts or notes, dates yyyy-MM-dd). Its workspace and
     * notebook ids link to rows of the file; null means every workspace or every notebook. {@code source}: the AI tool
     * its chats come from (null: every tool, and in files made before the AI tool filter).
     */
    public record SavedSearchRow(long id, String name, String view, Long workspaceId, Long notebookId, String q,
            String mode, String scope, String sort, String model, List<String> tags, String from, String to,
            Boolean starred, List<String> contains, String source, Instant createdAt) {
    }

    /**
     * A prompt template, its text verbatim, with what the prompt library keeps of it: its description, tags, when it
     * was starred and how often and when last it was used (all absent in files from before the library, which restore
     * with none). The count is read as a long so that a file with a count too big for this version still restores
     * (with the most it counts).
     */
    public record TemplateRow(long id, String name, String body, Instant createdAt, Instant updatedAt,
            String description, List<String> tags, Instant starredAt, Long useCount, Instant lastUsedAt) {
    }

    /**
     * A highlighted passage of a prompt of the file ({@code promptId}), verbatim, with its note and its kind ("decision",
     * "question", "dead_end", or null for a plain one; files from before kinds have none, and a version that doesn't
     * know a kind restores the highlight as a plain one) and when its owner said it no longer holds
     * ({@code outdatedAt}; null while it holds, and in files from before).
     */
    public record HighlightRow(long id, long promptId, String field, String quote, String prefix, String suffix,
            Integer position, String note, Instant createdAt, Instant updatedAt, String kind, Instant outdatedAt) {
    }

    /**
     * What an import added and what it found already present (a saved search: one with the same name; a template: one
     * with the same slash command). Prompts of the library it left out are counted apart: those that found the library
     * full ({@code templatesLibraryFull}) and those that are not prompts (no name or text, or too long:
     * {@code templatesInvalid}).
     */
    public record ImportResult(int workspacesCreated, int notebooksCreated, int promptsImported, int promptsSkipped,
            int notesImported, int notesSkipped, int attachmentsImported, int attachmentsSkipped,
            int savedSearchesImported, int savedSearchesSkipped, int templatesImported, int templatesSkipped,
            int templatesLibraryFull, int templatesInvalid, int highlightsImported, int highlightsSkipped) {
    }
}
