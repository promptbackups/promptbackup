package com.kvn.promptstore.backup;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import com.kvn.promptstore.attachment.AttachmentService;
import com.kvn.promptstore.backup.BackupDocument.AttachmentRow;
import com.kvn.promptstore.backup.BackupDocument.ImportResult;
import com.kvn.promptstore.backup.BackupDocument.NoteRow;
import com.kvn.promptstore.checklist.ChecklistTick;
import com.kvn.promptstore.checklist.Checklists;
import com.kvn.promptstore.backup.BackupDocument.NotebookRow;
import com.kvn.promptstore.backup.BackupDocument.PromptRow;
import com.kvn.promptstore.backup.BackupDocument.SavedSearchRow;
import com.kvn.promptstore.backup.BackupDocument.HighlightRow;
import com.kvn.promptstore.backup.BackupDocument.TemplateRow;
import com.kvn.promptstore.backup.BackupDocument.WorkspaceRow;
import com.kvn.promptstore.backup.BackupRepository.AttachmentFile;
import com.kvn.promptstore.notebook.NoteOrder;
import com.kvn.promptstore.notebook.Notebook;
import com.kvn.promptstore.notebook.NotebookService;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.savedsearch.SavedSearchRequest;
import com.kvn.promptstore.savedsearch.SavedSearchService;
import com.kvn.promptstore.search.ContentKind;
import com.kvn.promptstore.secret.BlankedMask;
import com.kvn.promptstore.secret.BlankedMemory;
import com.kvn.promptstore.support.AdvisoryLocks;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.tagging.Tagging;
import com.kvn.promptstore.highlight.HighlightService;
import com.kvn.promptstore.template.TemplateRequest;
import com.kvn.promptstore.template.TemplateService;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.workspace.Workspace;
import com.kvn.promptstore.workspace.WorkspaceService;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.core.TokenStreamFactory;
import tools.jackson.core.TokenStreamLocation;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Full export (one consistent snapshot) and merge restore: workspaces and notebooks are matched by name, prompts are
 * deduplicated by content like every backup, notes are skipped when the same notebook already has a note with the
 * same title and content, and a note's source prompt is re-linked to the prompt's new id. Attachments are matched by
 * their id (the SHA-256 of the bytes). A saved search is added unless one with its name exists, a prompt template
 * unless one has its slash command. Nothing is ever deleted.
 */
@Service
public class BackupService {

    private static final int MAX_NOTE_TITLE = 500;
    /**
     * The lock a restore holds from its first picture to its end: two never run at once, so they can't wait for each
     * other (pictures, templates and saved searches are shared by every workspace).
     */
    private static final String ONE_RESTORE_AT_A_TIME = "restore";

    private final BackupRepository repository;
    private final WorkspaceService workspaces;
    private final NotebookService notebooks;
    private final AttachmentService attachments;
    private final SavedSearchService savedSearches;
    private final TemplateService templates;
    private final HighlightService highlights;
    /** On the desktop, what Sync to cloud keeps of the values blanked out; it travels with backups. */
    private final ObjectProvider<BlankedMemory> blanked;
    private final AdvisoryLocks locks;
    private final JsonMapper json;
    /** Reads a part of an export where it is in the file (the rest of the file comes after it). */
    private final ObjectReader part;
    /** Reads a restore's pictures: no field but their data longer than {@link #MAX_PICTURE_FIELD}. */
    private final JsonFactory picturesParsing;
    /** Writes JSON that, on failure, stays unfinished: closing brackets are written only by a backup written whole. */
    private final ObjectWriter unfinishedOnFailure;
    private final TransactionTemplate snapshot;
    private final TransactionTemplate writing;

    BackupService(BackupRepository repository, WorkspaceService workspaces, NotebookService notebooks,
            AttachmentService attachments, SavedSearchService savedSearches, TemplateService templates,
            HighlightService highlights, ObjectProvider<BlankedMemory> blanked, AdvisoryLocks locks, JsonMapper json,
            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.workspaces = workspaces;
        this.notebooks = notebooks;
        this.attachments = attachments;
        this.savedSearches = savedSearches;
        this.templates = templates;
        this.highlights = highlights;
        this.blanked = blanked;
        this.locks = locks;
        this.json = json.rebuild().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
        this.unfinishedOnFailure = this.json.writer().without(StreamWriteFeature.AUTO_CLOSE_CONTENT);
        this.part = this.json.reader().without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        this.picturesParsing = parsing(StreamReadConstraints.builder().maxStringLength(MAX_PICTURE_FIELD).build());
        this.snapshot = new TransactionTemplate(transactionManager);
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.writing = new TransactionTemplate(transactionManager);
    }

    /**
     * Writes a backup, gzip-compressed, from one consistent snapshot, and closes {@code out}. It is written as it is
     * read: a stored file's bytes are read {@link AttachmentService#read a piece at a time} and written out at once,
     * so no picture, nor the backup, is ever whole in memory. The file is the {@link BackupDocument} the whole
     * document would make, byte for byte (earlier versions read it).
     * <p>
     * When something fails on the way, what was written is left unfinished and {@code out} open: no closing brackets,
     * no gzip trailer. So it can never pass for a whole backup with data missing, and a download that broke off is
     * cut off for the browser (the server ends the connection), which says the download failed.
     */
    public void writeGzip(OutputStream out) throws IOException {
        try {
            snapshot.executeWithoutResult(status -> {
                Gzip gz;
                try {
                    gz = new Gzip(out);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                boolean whole = false;
                try {
                    JsonGenerator gen = unfinishedOnFailure.createGenerator(gz);
                    gen.writeStartObject();
                    gen.writeStringProperty("format", BackupDocument.FORMAT);
                    gen.writeNumberProperty("version", BackupDocument.VERSION);
                    gen.writePOJOProperty("exportedAt", Instant.now());
                    gen.writePOJOProperty("workspaces", repository.workspaces());
                    gen.writePOJOProperty("notebooks", repository.notebooks());
                    gen.writePOJOProperty("prompts", repository.prompts());
                    gen.writePOJOProperty("notes", repository.notes());
                    gen.writeName("attachments");
                    gen.writeStartArray();
                    for (AttachmentFile a : repository.attachmentFiles()) {
                        // the fields of AttachmentRow, in its order
                        gen.writeStartObject();
                        gen.writeStringProperty("id", a.id());
                        gen.writeStringProperty("contentType", a.contentType());
                        gen.writeStringProperty("filename", a.filename());
                        gen.writeStringProperty("sourceUrl", a.sourceUrl());
                        gen.writePOJOProperty("createdAt", a.createdAt());
                        gen.writeName("data");
                        try (InputStream bytes = attachments.read(a.id(), a.size())) {
                            gen.writeBinary(bytes, Math.toIntExact(a.size()));
                        }
                        gen.writeEndObject();
                    }
                    gen.writeEndArray();
                    gen.writePOJOProperty("savedSearches", repository.savedSearches());
                    gen.writePOJOProperty("templates", repository.templates());
                    gen.writePOJOProperty("highlights", repository.highlights());
                    BlankedMemory memory = blanked.getIfAvailable();
                    gen.writePOJOProperty("blankedSecrets", memory == null ? List.of() : memory.all());
                    gen.writeEndObject();
                    gen.close(); // finishes the gzip data and closes out
                    whole = true;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                } finally {
                    if (!whole) {
                        gz.abandon();
                    }
                }
            });
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    /** Gzip that can be given up: its compressor freed, its data left without an end. */
    private static final class Gzip extends GZIPOutputStream {
        Gzip(OutputStream out) throws IOException {
            super(out, 1 << 16);
        }

        void abandon() {
            def.end();
        }
    }

    /**
     * Which of a restored item's tags were automatic, as the export says: only tags the item still has, and a
     * tagged_version of 0 (tag again) when the export predates automatic tags or the values make no sense.
     */
    static PromptRow withTagState(PromptRow p, List<String> auto, Short version) {
        TagState s = tagState(p.tags(), auto, version);
        return new PromptRow(p.id(), p.workspaceId(), p.prompt(), p.response(), p.model(), p.source(), p.conversationId(),
                p.tags(), p.createdAt(), p.updatedAt(), s.auto(), s.version(), p.starredAt(), p.conversationTitle(),
                p.chapter(), p.remindOn(), p.starRank(), p.setAsideAt(), p.aiHiddenAt(), p.aiPinnedAt(),
                p.questionName(), p.pinnedAt(), p.checklistTicks(), p.pinRank());
    }

    static NoteRow withTagState(NoteRow n, List<String> auto, Short version) {
        TagState s = tagState(n.tags(), auto, version);
        return new NoteRow(n.id(), n.workspaceId(), n.notebookId(), n.title(), n.content(), n.tags(), n.source(),
                n.model(), n.sourcePromptId(), n.sourcePrompt(), n.createdAt(), n.updatedAt(), s.auto(), s.version(),
                n.aiPinnedAt());
    }

    private record TagState(List<String> auto, short version) {
    }

    private static TagState tagState(List<String> tags, List<String> auto, Short version) {
        if (version == null || version <= 0) {
            return new TagState(List.of(), (short) 0);
        }
        if (version == Tagging.CHOSEN) {
            return new TagState(List.of(), Tagging.CHOSEN);
        }
        List<String> kept = Text.normalizeTags(auto).stream().filter(tags::contains).toList();
        return new TagState(kept, version);
    }

    /** An export to restore, opened as often as the restore reads it (twice: see {@link #restore}). */
    @FunctionalInterface
    public interface Source {
        InputStream open() throws IOException;
    }

    /** The most bytes one picture of an export may have: what a stored file (a bytea) can hold. */
    static final long MAX_PICTURE = 1_000_000_000L;

    /**
     * The most characters a field of a picture other than its data may have (its id, type, name, address, time):
     * PromptBackup stores at most 2,000 (an address), and reads each such field whole.
     */
    static final int MAX_PICTURE_FIELD = 1 << 16;

    /** The most fields one picture of an export may have (PromptBackup writes 6). */
    static final int MAX_PICTURE_FIELDS = 20;

    /** The longest name a field of a picture may have (PromptBackup's longest is 11 characters). */
    static final int MAX_PICTURE_NAME = 100;

    /**
     * For a backup from another PC: at most one part of its JSON (a name, a value, a bracket) for every this many
     * bytes it may unpack. Small parts take more memory than their bytes (an empty chat is 3 bytes in the file and
     * over 100 in memory), so its size alone doesn't bound what it takes; chats and notes as PromptBackup writes them
     * have several times fewer parts.
     */
    static final int BYTES_PER_PART = 32;

    private static final TypeReference<List<WorkspaceRow>> WORKSPACES = new TypeReference<>() { };
    private static final TypeReference<List<NotebookRow>> NOTEBOOKS = new TypeReference<>() { };
    private static final TypeReference<List<PromptRow>> PROMPTS = new TypeReference<>() { };
    private static final TypeReference<List<NoteRow>> NOTES = new TypeReference<>() { };
    private static final TypeReference<List<SavedSearchRow>> SAVED_SEARCHES = new TypeReference<>() { };
    private static final TypeReference<List<TemplateRow>> TEMPLATES = new TypeReference<>() { };
    private static final TypeReference<List<HighlightRow>> HIGHLIGHTS = new TypeReference<>() { };
    private static final TypeReference<List<BlankedMask.Kept>> BLANKED = new TypeReference<>() { };

    /**
     * Reads exports within {@code limits}, and refuses an object with a field twice (no export has one). Names aren't
     * kept in a table for the whole file (as Jackson does by default, to share them): one with a new name in each of
     * a million pictures would fill it.
     */
    private JsonFactory parsing(StreamReadConstraints limits) {
        return json.tokenStreamFactory().rebuild().streamReadConstraints(limits)
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .disable(TokenStreamFactory.Feature.CANONICALIZE_PROPERTY_NAMES).build();
    }

    /**
     * Restores an export, gzip-compressed or plain JSON, of any size, never whole in memory. It is read twice. First
     * everything but the pictures (the attachments, read past without being unpacked): it must be valid JSON without a
     * field twice in one object, a PromptBackup export of a version this server reads, and outside the pictures at
     * most {@code maxOutsideAttachments} bytes once unpacked, in at most one part for every {@link #BYTES_PER_PART} of
     * them (a file from a shared folder can't fill the memory: the service has 512 MB). Each list of chats, notes and
     * the rest is read straight into its rows; a name PromptBackup doesn't write is read past, never kept. The gzip
     * data is read to its end, so damage anywhere is noticed before anything is restored. Then, in one transaction,
     * the pictures one at a time, before the chats and notes: they take the longest and need no locks, so a chat saved
     * meanwhile into one of the backup's workspaces waits only for the chats and notes. Each is unpacked into a
     * temporary file of {@code scratch} (its SHA-256 worked out on the way) and sent to the database from there; one
     * already stored isn't unpacked at all; its other fields have at most {@link #MAX_PICTURE_FIELD} characters.
     * Anything wrong is a 400 and restores nothing; so does a drive too full for the temporary files (a 507 that says
     * so).
     */
    ImportResult restore(Source source, long maxOutsideAttachments, TempFiles scratch) {
        Outline outline = outline(source, maxOutsideAttachments);
        return writing.execute(status -> {
            locks.lock(ONE_RESTORE_AT_A_TIME);
            int[] pictures = outline.pictures() ? restorePictures(source, scratch) : new int[2];
            ImportResult rows = importDocument(outline.doc());
            return new ImportResult(rows.workspacesCreated(), rows.notebooksCreated(), rows.promptsImported(),
                    rows.promptsSkipped(), rows.notesImported(), rows.notesSkipped(), pictures[0], pictures[1],
                    rows.savedSearchesImported(), rows.savedSearchesSkipped(), rows.templatesImported(),
                    rows.templatesSkipped(), rows.templatesLibraryFull(), rows.templatesInvalid(),
                    rows.highlightsImported(), rows.highlightsSkipped());
        });
    }

    /** The export without its pictures, and whether it has any. */
    private record Outline(BackupDocument doc, boolean pictures) {
    }

    /** The export unpacked as it is read: gzip when it starts like gzip, else the bytes themselves. */
    private static InputStream unpacked(InputStream raw) throws IOException {
        BufferedInputStream in = new BufferedInputStream(raw, 1 << 16);
        in.mark(2);
        int first = in.read();
        int second = in.read();
        in.reset();
        if (first < 0) {
            throw new BadRequestException("The file is empty");
        }
        return first == 0x1f && second == 0x8b ? new GZIPInputStream(in, 1 << 16) : in;
    }

    /** Reads everything but the pictures (see {@link #restore}). */
    private Outline outline(Source source, long maxUnpacked) {
        AtMost unpacked = null;
        long maxParts = maxUnpacked == Long.MAX_VALUE ? -1 : Math.max(1 << 16, maxUnpacked / BYTES_PER_PART);
        JsonFactory parsing = parsing(StreamReadConstraints.builder().maxTokenCount(maxParts).build());
        String format = null;
        Integer version = null;
        Instant exportedAt = null;
        List<WorkspaceRow> workspaceRows = null;
        List<NotebookRow> notebookRows = null;
        List<PromptRow> promptRows = null;
        List<NoteRow> noteRows = null;
        List<SavedSearchRow> savedSearchRows = null;
        List<TemplateRow> templateRows = null;
        List<HighlightRow> highlightRows = null;
        List<BlankedMask.Kept> blankedRows = null;
        boolean pictures = false;
        try (InputStream raw = source.open()) {
            unpacked = new AtMost(unpacked(raw), maxUnpacked);
            try (JsonParser p = parsing.createParser(ObjectReadContext.empty(), unpacked)) {
                JsonToken first = p.nextToken();
                if (first != JsonToken.START_OBJECT) {
                    throw notAnExport(first == JsonToken.VALUE_STRING ? p.getString() : null);
                }
                while (p.nextToken() == JsonToken.PROPERTY_NAME) {
                    String name = p.currentName();
                    JsonToken value = p.nextToken();
                    switch (name) {
                        case "attachments" -> {
                            if (value != JsonToken.START_ARRAY && value != JsonToken.VALUE_NULL) {
                                throw notInOurForm();
                            }
                            // read past, not unpacked; their bytes, as the JSON reader counts them (there is one list
                            // of them: a field twice is refused), don't count towards what may be read into memory
                            pictures = value == JsonToken.START_ARRAY;
                            long from = offset(p.currentTokenLocation());
                            unpacked.uncounted(true);
                            if (pictures) {
                                readPastPictures(p);
                            }
                            unpacked.uncounted(false);
                            unpacked.leaveOut(offset(p.currentLocation()) - from);
                        }
                        case "format" -> format = part.forType(String.class).readValue(p);
                        case "version" -> version = part.forType(Integer.class).readValue(p);
                        case "exportedAt" -> exportedAt = part.forType(Instant.class).readValue(p);
                        case "workspaces" -> workspaceRows = part.forType(WORKSPACES).readValue(p);
                        case "notebooks" -> notebookRows = part.forType(NOTEBOOKS).readValue(p);
                        case "prompts" -> promptRows = part.forType(PROMPTS).readValue(p);
                        case "notes" -> noteRows = part.forType(NOTES).readValue(p);
                        case "savedSearches" -> savedSearchRows = part.forType(SAVED_SEARCHES).readValue(p);
                        case "templates" -> templateRows = part.forType(TEMPLATES).readValue(p);
                        case "highlights" -> highlightRows = part.forType(HIGHLIGHTS).readValue(p);
                        case "blankedSecrets" -> blankedRows = part.forType(BLANKED).readValue(p);
                        default -> p.skipChildren(); // not PromptBackup's (or a newer one's): read past, never kept
                    }
                }
            }
            unpacked.transferTo(OutputStream.nullOutputStream()); // the rest, so damaged gzip data is noticed
        } catch (StreamConstraintsException e) {
            if (unpacked != null && unpacked.over()) {
                throw tooLargeToUnpack(maxUnpacked);
            }
            if (maxParts > 0 && e.getOriginalMessage() != null && e.getOriginalMessage().startsWith("Token count")) {
                throw new BadRequestException(BackupCopies.tooMany());
            }
            throw new BadRequestException("This file is not a PromptBackup export: " + firstLine(e.getOriginalMessage())
                    + ". Choose a .json.gz or .json file that PromptBackup exported.");
        } catch (DatabindException e) {
            if (unpacked != null && unpacked.over()) {
                throw tooLargeToUnpack(maxUnpacked);
            }
            IOException io = ioCause(e);
            if (io != null) {
                throw unreadable(io);
            }
            throw new BadRequestException("This file is not a PromptBackup export: " + firstLine(e.getOriginalMessage())
                    + ". Choose a .json.gz or .json file that PromptBackup exported.");
        } catch (JacksonException e) {
            if (unpacked != null && unpacked.over()) {
                throw tooLargeToUnpack(maxUnpacked);
            }
            IOException io = ioCause(e);
            if (io != null) {
                throw unreadable(io);
            }
            throw notJson(e);
        } catch (IOException e) {
            if (unpacked != null && unpacked.over()) {
                throw tooLargeToUnpack(maxUnpacked);
            }
            throw unreadable(e);
        }
        if (!BackupDocument.FORMAT.equals(format)) {
            throw notAnExport(format);
        }
        if (version == null || version < 1 || version > BackupDocument.VERSION) {
            throw new BadRequestException("Unsupported PromptBackup export version " + version
                    + " (this server reads versions 1 to " + BackupDocument.VERSION + ")");
        }
        return new Outline(new BackupDocument(format, version, exportedAt, workspaceRows, notebookRows, promptRows,
                noteRows, null, savedSearchRows, templateRows, highlightRows, blankedRows), pictures);
    }

    /** Where the JSON reader is, in bytes from the start (in characters for a file that isn't UTF-8). */
    private static long offset(TokenStreamLocation at) {
        return at.getByteOffset() >= 0 ? at.getByteOffset() : at.getCharOffset();
    }

    /** Not JSON as PromptBackup writes it: with where, when the reader knows. */
    private static BadRequestException notJson(JacksonException e) {
        String where = e.getLocation() == null || e.getLocation().getLineNr() <= 0 ? ""
                : " (line " + e.getLocation().getLineNr() + ", column " + e.getLocation().getColumnNr() + ")";
        String what = e.getOriginalMessage() != null && e.getOriginalMessage().startsWith("Duplicate ")
                ? "it has the same field twice in one item" : "it is not valid JSON";
        return new BadRequestException("This file is not a PromptBackup export: " + what + where
                + ". Choose a .json.gz or .json file that PromptBackup exported.");
    }

    private static BadRequestException notInOurForm() {
        return new BadRequestException("This file is not a PromptBackup export: its attachments aren't in the form "
                + "PromptBackup writes them");
    }

    private static BadRequestException notAnExport(String format) {
        return new BadRequestException("This file is not a PromptBackup export (its format is \"" + format
                + "\", expected \"" + BackupDocument.FORMAT + "\")");
    }

    /**
     * Reads the export again for its pictures and restores them one at a time (see {@link #restore}):
     * {imported, skipped}.
     */
    private int[] restorePictures(Source source, TempFiles scratch) {
        int[] counts = new int[2];
        try (InputStream raw = source.open();
                JsonParser p = picturesParsing.createParser(ObjectReadContext.empty(), unpacked(raw))) {
            p.nextToken();
            while (p.nextToken() == JsonToken.PROPERTY_NAME) {
                String name = p.currentName();
                JsonToken value = p.nextToken();
                if (!"attachments".equals(name) || value != JsonToken.START_ARRAY) {
                    p.skipChildren();
                    continue;
                }
                JsonToken next;
                while ((next = p.nextToken()) != JsonToken.END_ARRAY) {
                    if (next != JsonToken.START_OBJECT) {
                        throw notInOurForm();
                    }
                    counts[restorePicture(p, scratch) ? 0 : 1]++;
                }
            }
        } catch (TempFiles.WriteFailed e) {
            throw scratch.failed(e); // the drive, not the backup
        } catch (StreamConstraintsException e) {
            if (e.getOriginalMessage() != null && e.getOriginalMessage().startsWith("String value length")) {
                throw new BadRequestException("This file is not a PromptBackup export: an attachment in it has a field "
                        + "longer than " + MAX_PICTURE_FIELD / 1024 + " KB, which PromptBackup never writes");
            }
            throw new BadRequestException("This file is not a PromptBackup export: an attachment in it is damaged ("
                    + firstLine(e.getOriginalMessage()) + ")");
        } catch (JacksonException e) {
            IOException io = ioCause(e);
            if (io != null) {
                throw unreadable(io);
            }
            throw new BadRequestException("This file is not a PromptBackup export: an attachment in it is damaged ("
                    + firstLine(e.getOriginalMessage()) + ")");
        } catch (IOException e) {
            throw unreadable(e);
        }
        return counts;
    }

    /**
     * Reads past the pictures, each checked as {@link #pictureField} says, their values never built (a string's
     * characters are skipped as they come): nothing of them is kept, whatever the file holds.
     */
    private static void readPastPictures(JsonParser p) {
        JsonToken next;
        while ((next = p.nextToken()) != JsonToken.END_ARRAY) {
            if (next != JsonToken.START_OBJECT) {
                throw notInOurForm();
            }
            int fields = 0;
            while (p.nextToken() == JsonToken.PROPERTY_NAME) {
                pictureField(p.currentName(), p.nextToken(), ++fields);
            }
        }
    }

    /**
     * A picture's field as PromptBackup writes them, or a 400: at most {@link #MAX_PICTURE_FIELDS} of them, each name
     * at most {@link #MAX_PICTURE_NAME} characters, each value one value (never a list or an object). Read past whole,
     * a picture with thousands of long names had them all held (the reader keeps an item's names to tell a field
     * twice), enough to fill the service's memory (re-review M1).
     */
    private static void pictureField(String name, JsonToken value, int fields) {
        if (fields > MAX_PICTURE_FIELDS) {
            throw notOurs("an attachment in it has more than " + MAX_PICTURE_FIELDS + " fields");
        }
        if (name.length() > MAX_PICTURE_NAME) {
            throw notOurs("an attachment in it has a field name longer than " + MAX_PICTURE_NAME + " characters");
        }
        if (value == JsonToken.START_OBJECT || value == JsonToken.START_ARRAY) {
            throw notOurs("an attachment in it has a list or an object in a field");
        }
    }

    private static BadRequestException notOurs(String what) {
        return new BadRequestException("This file is not a PromptBackup export: " + what
                + ", which PromptBackup never writes");
    }

    /** One picture, its fields in any order; true when it was new. */
    private boolean restorePicture(JsonParser p, TempFiles scratch) throws IOException {
        String id = null;
        String contentType = null;
        String filename = null;
        String sourceUrl = null;
        Instant createdAt = null;
        boolean data = false;
        boolean known = false;
        TempFile file = null;
        long size = 0;
        String sha256 = null;
        int fields = 0;
        try {
            while (p.nextToken() == JsonToken.PROPERTY_NAME) {
                String field = p.currentName();
                JsonToken value = p.nextToken();
                pictureField(field, value, ++fields);
                boolean none = value == JsonToken.VALUE_NULL;
                switch (field) {
                    case "id" -> id = none ? null : p.getValueAsString();
                    case "contentType" -> contentType = none ? null : p.getValueAsString();
                    case "filename" -> filename = none ? null : p.getValueAsString();
                    case "sourceUrl" -> sourceUrl = none ? null : p.getValueAsString();
                    case "createdAt" -> createdAt = none ? null : part.forType(Instant.class).readValue(p);
                    case "data" -> {
                        if (none) {
                            break;
                        }
                        data = true;
                        if (id != null && attachments.has(id)) {
                            known = true; // stored already: read past, not unpacked
                            break;
                        }
                        if (file != null) { // its data twice: the last counts
                            file.close();
                        }
                        file = scratch.create("picture");
                        MessageDigest sha = sha256();
                        try (OutputStream out = new DigestOutputStream(new AtMostOut(
                                new BufferedOutputStream(file.writer(), 1 << 16), MAX_PICTURE), sha)) {
                            p.readBinaryValue(out);
                        }
                        size = file.size();
                        sha256 = HexFormat.of().formatHex(sha.digest());
                    }
                    default -> {
                        // one value (pictureField): a string's characters are skipped as the next field is read
                    }
                }
            }
            if (id == null) {
                throw new BadRequestException("This file is not a PromptBackup export: an attachment in it has no id");
            }
            if (!data) {
                throw new BadRequestException("Attachment " + id + " in the export has no data");
            }
            if (known) {
                return false;
            }
            return attachments.restore(id, contentType, filename, sourceUrl, createdAt, file::reader, size, sha256);
        } finally {
            if (file != null) {
                file.close();
            }
        }
    }

    /** Takes at most {@code most} bytes: more is an attachment larger than any stored file may be. */
    private static final class AtMostOut extends FilterOutputStream {
        private final long most;
        private long written;

        AtMostOut(OutputStream out, long most) {
            super(out);
            this.most = most;
        }

        @Override
        public void write(int b) throws IOException {
            count(1);
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            count(len);
            out.write(b, off, len);
        }

        private void count(long n) {
            written += n;
            if (written > most) {
                throw new BadRequestException("An attachment in the export is larger than " + most / 1_000_000
                        + " MB, more than PromptBackup can store");
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What reading the file failed on, when its bytes couldn't be read ({@code null}: they were, and they are wrong). */
    private static IOException ioCause(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof IOException io) {
                return io;
            }
        }
        return null;
    }

    /**
     * A file whose bytes couldn't be read: damaged when its gzip data is (the file's fault, said as such), else the
     * drive, the network or a file that can't be opened, which is no fault of the backup (said as an error, logged).
     */
    private static RuntimeException unreadable(IOException e) {
        return e instanceof java.util.zip.ZipException || e instanceof java.io.EOFException ? damaged()
                : new UncheckedIOException(e);
    }

    private static BadRequestException damaged() {
        return new BadRequestException("This file is not a PromptBackup export: its compressed (gzip) data is damaged. "
                + "Choose a .json.gz or .json file that PromptBackup exported.");
    }

    private static BadRequestException tooLargeToUnpack(long maxUnpacked) {
        return new BadRequestException(BackupCopies.tooLarge(maxUnpacked));
    }

    /**
     * What is read through it, up to {@code most} bytes besides those {@link #leaveOut left out}: reading past that
     * fails (and says so through over()).
     */
    private static final class AtMost extends FilterInputStream {
        private final long most;
        private long read;
        private long leftOut;
        private boolean over;
        private boolean uncounted;

        AtMost(InputStream in, long most) {
            super(in);
            this.most = most;
        }

        boolean over() {
            return over;
        }

        /** While on, reading isn't held to the most (the pictures, read past: see {@link #leaveOut}). */
        void uncounted(boolean on) {
            uncounted = on;
        }

        /**
         * Leaves these bytes out of the count: the pictures', from the JSON reader's own count, so what its buffers
         * happened to read meanwhile still counts.
         */
        void leaveOut(long bytes) throws IOException {
            leftOut += bytes;
            check();
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                count(1);
            }
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = super.read(buffer, offset, length);
            if (n > 0) {
                count(n);
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(n);
            count(skipped);
            return skipped;
        }

        @Override
        public boolean markSupported() {
            return false;
        }

        @Override
        public void close() {
            // the JSON reader closes what it reads at its end: the rest is still read after it (see outline)
        }

        private void count(long n) throws IOException {
            read += n;
            if (!uncounted) {
                check();
            }
        }

        private void check() throws IOException {
            if (read - leftOut > most) {
                over = true;
                throw new IOException("more than " + most + " bytes once unpacked");
            }
        }
    }

    /**
     * Writes the export's rows, merging into what is here. The locks, in the order every writer takes them (see
     * {@link AdvisoryLocks}): one restore at a time; the workspaces' names; their chats, one lock per workspace (a
     * save, a move or a restore from Recently deleted into one of them waits until this one ends, so none makes a chat
     * twice), taken before anything is written to them.
     */
    @Transactional
    public ImportResult importDocument(BackupDocument doc) {
        locks.lock(ONE_RESTORE_AT_A_TIME);
        List<WorkspaceRow> wsRows = doc.workspaces() == null ? List.of() : doc.workspaces();
        // same global lock order as bulk imports: all workspace names first, sorted
        wsRows.stream().map(w -> workspaces.lockKey(null, w.name())).distinct().sorted().forEach(locks::lock);

        int workspacesCreated = 0;
        Map<Long, Workspace> wsById = new HashMap<>();
        // the workspaces' order: an order made here is never changed (the ones this restore makes go after it, in the
        // file's order); while they are listed by name here, the file's order (an older file has none)
        boolean arrangedHere = workspaces.inOwnOrder();
        record Made(Long place, long id) {
        }
        List<Made> made = new java.util.ArrayList<>();
        // each workspace found or made (nothing written to one that is there), then their chats held, then the rest
        List<Workspace> places = new java.util.ArrayList<>();
        List<Boolean> there = new java.util.ArrayList<>();
        for (WorkspaceRow w : wsRows) {
            there.add(workspaces.findByName(w.name()).isPresent());
            places.add(workspaces.resolve(null, w.name(), null));
        }
        locks.chatsOf(places.stream().map(Workspace::id).toList());
        for (int i = 0; i < wsRows.size(); i++) {
            WorkspaceRow w = wsRows.get(i);
            boolean existed = there.get(i);
            Workspace ws = places.get(i);
            if (!arrangedHere) {
                workspaces.placeAsInBackup(ws.id(), w.listRank());
            } else if (!existed) {
                made.add(new Made(w.listRank(), ws.id()));
            }
            repository.fillWorkspaceDetailsIfMissing(ws.id(), blankToNull(w.description()), blankToNull(w.path()));
            if (!existed && w.archivedAt() != null) {
                // archived as it was, when this restore made it; one in use here is never taken out of the list
                repository.archiveWorkspace(ws.id(), w.archivedAt());
            }
            if (w.aiHiddenAt() != null) {
                // its chats in the file were hidden from AI tools: they stay hidden here too, also in a workspace
                // that was there already; and a restore never lets AI tools read a workspace hidden here
                repository.hideWorkspaceFromAi(ws.id(), w.aiHiddenAt());
            }
            if (w.color() != null && WorkspaceService.COLORS.contains(w.color())) {
                // its colour, where it has none here; one this version doesn't draw (a newer file) is left out
                repository.colorWorkspace(ws.id(), w.color());
            }
            workspacesCreated += existed ? 0 : 1;
            wsById.put(w.id(), ws);
        }
        workspaces.placeAtTheEnd(made.stream()
                .sorted(java.util.Comparator.comparing(Made::place,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .map(Made::id).distinct().toList());

        int notebooksCreated = 0;
        Map<Long, Notebook> nbById = new HashMap<>();
        for (NotebookRow nb : nullSafe(doc.notebooks())) {
            Workspace ws = workspace(wsById, nb.workspaceId(), "notebook " + nb.id());
            boolean existed = notebooks.findInWorkspace(ws.id(), nb.name()).isPresent();
            Notebook here = notebooks.resolveInWorkspace(ws, nb.name());
            nbById.put(nb.id(), here);
            String order = NoteOrder.kept(nb.noteOrder());
            if (order != null) {
                // its order, where it has none here; one this version doesn't know (a newer file) is left out
                repository.orderNotebook(here.id(), order);
            }
            notebooksCreated += existed ? 0 : 1;
        }

        int promptsImported = 0;
        int promptsSkipped = 0;
        Map<Long, Long> promptIds = new HashMap<>();
        for (PromptRow p : nullSafe(doc.prompts())) {
            if (p.prompt() == null || p.prompt().isBlank()) {
                throw new BadRequestException("Prompt " + p.id() + " in the export has no prompt text");
            }
            Workspace ws = workspace(wsById, p.workspaceId(), "prompt " + p.id());
            String response = p.response() == null ? "" : p.response();
            String hash = Text.sha256(p.prompt(), response);
            locks.chat(ws.id(), hash); // held already: its workspace's chats
            String conversation = Text.meta(p.conversationId(), PromptService.MAX_CONVERSATION);
            PromptRow clean = new PromptRow(p.id(), p.workspaceId(), p.prompt(), response,
                    Text.meta(p.model(), PromptService.MAX_MODEL), Text.meta(p.source(), PromptService.MAX_SOURCE),
                    conversation, Text.normalizeTags(p.tags()), p.createdAt(), p.updatedAt(), null, null, p.starredAt(),
                    conversation == null ? null : PromptService.cutConversationTitle(p.conversationTitle()),
                    PromptService.cutChapter(p.chapter()), p.remindOn(),
                    p.starredAt() == null ? null : p.starRank(), // a place means something only with a star
                    p.setAsideAt(), p.aiHiddenAt(), p.aiPinnedAt(), PromptService.cutQuestionName(p.questionName()),
                    p.pinnedAt(), Checklists.clean(p.checklistTicks()),
                    p.pinnedAt() == null ? null : p.pinRank()); // a place means something only with a pin
            clean = withTagState(clean, p.autoTags(), p.taggedVersion());
            var inserted = repository.insertPrompt(ws.id(), clean, hash);
            if (inserted.isPresent()) {
                promptsImported++;
                promptIds.put(p.id(), inserted.get());
            } else {
                promptsSkipped++;
                String chapter = clean.chapter();
                String questionName = clean.questionName();
                List<ChecklistTick> ticks = clean.checklistTicks();
                repository.findPrompt(ws.id(), hash).ifPresent(id -> {
                    promptIds.put(p.id(), id);
                    if (p.starredAt() != null) {
                        repository.addStar(id, p.starredAt(), p.starRank());
                    }
                    if (chapter != null) {
                        repository.addChapter(id, chapter);
                    }
                    if (questionName != null) {
                        repository.addQuestionName(id, questionName);
                    }
                    if (p.remindOn() != null) {
                        repository.addReminder(id, p.remindOn());
                    }
                    if (p.setAsideAt() != null) {
                        repository.addAside(id, p.setAsideAt());
                    }
                    if (p.aiHiddenAt() != null) {
                        repository.addAiHidden(id, p.aiHiddenAt());
                    }
                    if (p.aiPinnedAt() != null) {
                        repository.addAiPinned(id, p.aiPinnedAt());
                    }
                    if (p.pinnedAt() != null) {
                        repository.addPinned(id, p.pinnedAt(), p.pinRank());
                    }
                    if (!ticks.isEmpty()) {
                        repository.addChecklistTicks(id, ticks);
                    }
                });
            }
        }

        int notesImported = 0;
        int notesSkipped = 0;
        for (NoteRow n : nullSafe(doc.notes())) {
            Workspace ws = workspace(wsById, n.workspaceId(), "note " + n.id());
            Notebook nb = nbById.get(n.notebookId());
            if (nb == null || nb.workspaceId() != ws.id()) {
                nb = notebooks.resolveInWorkspace(ws, NotebookService.DEFAULT_NAME);
            }
            String title = n.title() == null || n.title().isBlank()
                    ? Text.deriveTitle(n.sourcePrompt(), n.content()) : Text.truncate(n.title(), MAX_NOTE_TITLE);
            String content = n.content() == null ? "" : n.content();
            Optional<Long> here = repository.findNote(nb.id(), title, content);
            if (here.isPresent()) {
                if (n.aiPinnedAt() != null) {
                    repository.addNoteAiPinned(here.get(), n.aiPinnedAt()); // pinned in the file: pinned here too
                }
                notesSkipped++;
                continue;
            }
            NoteRow clean = new NoteRow(n.id(), n.workspaceId(), n.notebookId(), title, content,
                    Text.normalizeTags(n.tags()), Text.meta(n.source(), PromptService.MAX_SOURCE),
                    Text.meta(n.model(), PromptService.MAX_MODEL), n.sourcePromptId(), n.sourcePrompt(), n.createdAt(),
                    n.updatedAt(), null, null, n.aiPinnedAt());
            clean = withTagState(clean, n.autoTags(), n.taggedVersion());
            repository.insertNote(ws.id(), nb.id(), clean,
                    n.sourcePromptId() == null ? null : promptIds.get(n.sourcePromptId()));
            notesImported++;
        }
        int attachmentsImported = 0;
        int attachmentsSkipped = 0;
        for (AttachmentRow a : nullSafe(doc.attachments())) {
            if (attachments.restore(a.id(), a.contentType(), a.filename(), a.sourceUrl(), a.createdAt(), a.data())) {
                attachmentsImported++;
            } else {
                attachmentsSkipped++;
            }
        }
        int savedSearchesImported = 0;
        int savedSearchesSkipped = 0;
        for (SavedSearchRow s : nullSafe(doc.savedSearches())) {
            Long workspaceId = s.workspaceId() == null ? null
                    : workspace(wsById, s.workspaceId(), "saved search " + s.id()).id();
            Long notebookId = null;
            if (s.notebookId() != null) {
                Notebook nb = nbById.get(s.notebookId());
                if (nb == null) {
                    throw new BadRequestException("The export's saved search " + s.id() + " refers to notebook "
                            + s.notebookId() + ", which is not in the file");
                }
                notebookId = nb.id();
            }
            boolean added = savedSearches.restore(new SavedSearchRequest(s.name(), s.view(), workspaceId, notebookId,
                    s.q(), s.mode(), s.scope(), s.sort(), s.model(), s.tags(), s.from(), s.to(), s.starred(),
                    ContentKind.ids(ContentKind.known(s.contains())), s.source()),
                    s.createdAt());
            if (added) {
                savedSearchesImported++;
            } else {
                savedSearchesSkipped++;
            }
        }
        int templatesImported = 0;
        int templatesSkipped = 0;
        int templatesLibraryFull = 0;
        int templatesInvalid = 0;
        for (TemplateRow t : nullSafe(doc.templates())) {
            TemplateService.Restored restored;
            try {
                restored = templates.restore(new TemplateRequest(t.name(), t.body(), t.description(), t.tags()),
                        t.createdAt(), t.updatedAt(), t.starredAt(), t.useCount(), t.lastUsedAt());
            } catch (DataIntegrityViolationException e) {
                // the database refused it all the same (no check saw why): its savepoint is undone, the rest goes on
                restored = TemplateService.Restored.INVALID;
            }
            switch (restored) {
                case ADDED -> templatesImported++;
                case ALREADY_THERE -> templatesSkipped++;
                case LIBRARY_FULL -> templatesLibraryFull++;
                case INVALID -> templatesInvalid++;
            }
        }
        int highlightsImported = 0;
        int highlightsSkipped = 0;
        for (HighlightRow h : nullSafe(doc.highlights())) {
            Long promptId = promptIds.get(h.promptId());
            if (promptId == null) {
                throw new BadRequestException("The export's highlight " + h.id() + " refers to prompt " + h.promptId()
                        + ", which is not in the file");
            }
            if (highlights.restore(promptId, h.field(), h.quote(), h.prefix(), h.suffix(), h.position(), h.note(),
                    h.kind(), h.outdatedAt(), h.createdAt(), h.updatedAt())) {
                highlightsImported++;
            } else {
                highlightsSkipped++;
            }
        }
        blanked.ifAvailable(memory -> memory.restore(nullSafe(doc.blankedSecrets())));
        return new ImportResult(workspacesCreated, notebooksCreated, promptsImported, promptsSkipped, notesImported,
                notesSkipped, attachmentsImported, attachmentsSkipped, savedSearchesImported, savedSearchesSkipped,
                templatesImported, templatesSkipped, templatesLibraryFull, templatesInvalid, highlightsImported,
                highlightsSkipped);
    }

    private static Workspace workspace(Map<Long, Workspace> wsById, long id, String what) {
        Workspace ws = wsById.get(id);
        if (ws == null) {
            throw new BadRequestException("The export's " + what + " refers to workspace " + id
                    + ", which is not in the file");
        }
        return ws;
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "unreadable";
        }
        int nl = message.indexOf('\n');
        return nl < 0 ? message : message.substring(0, nl);
    }
}
