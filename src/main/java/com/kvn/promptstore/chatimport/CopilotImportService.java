package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.prompt.BackupResult;
import com.kvn.promptstore.prompt.PromptEntry;
import com.kvn.promptstore.prompt.PromptInput;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.InsufficientStorageException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Import from VS Code: the GitHub Copilot chats VS Code keeps on this PC, read by the page from VS Code's folder
 * (the service can't read it) and sent here a few sessions at a time.
 *
 * <p>{@link #folders} looks at the storage folders first: the workspace each one's chats go to (see
 * {@link VsCodeFolder}) and whether VS Code still shows it. It doesn't when the folder has no workspace.json, when
 * VS Code marked it obsolete, or when another storage folder of the same project (the same folder or workspace file)
 * is newer: VS Code makes a new one when a folder is renamed, moved or cloned again, and shows only that one.
 *
 * <p>{@link #importBatch} takes one part: a line of JSON naming each file ({@link Batch}), then the files' bytes one
 * after the other. Every copy of a session comes in the same part. The copy VS Code shows is the one used: a storage
 * folder's or a window without a folder's before a copy VS Code made while moving a chat, the newest first; in a
 * storage folder the .jsonl before the .json (VS Code reads that one), in the places of windows without a folder the
 * newest. A copy that the page couldn't read ends there; a damaged one, or one in a format
 * PromptBackup doesn't know, gives way to the next. A snapshot cut short is read together with the copies after it, up
 * to a whole one ({@link CopilotSession#merged}). A session imported before keeps its workspace, wherever its copy
 * is now. Each request and its answer is saved like any backed-up chat (same dedupe, automatic tags, the original
 * date), in its own transaction, so importing again adds only what is new; a chat Copilot saved itself through
 * PromptBackup's connection while the request ran is counted, not added again (see {@code savedWhileItRan}). A half
 * answer an earlier import saved, and nobody edited, is completed when the finished one goes on from it. One
 * session that fails is counted as damaged and the others go on.
 */
@Service
public class CopilotImportService {

    /**
     * The most a part's files may weigh together. A file is read from a temporary copy, keeping only the chat (at most
     * {@link CopilotSession#MOST_KEPT} characters of it), so its size costs drive space and time, not memory. What the
     * drive can hold is checked before any is copied, and while it is.
     */
    public static final long MOST_BYTES = 16L * 1024 * 1024 * 1024;
    /** What a temporary copy leaves free on its drive. */
    static final long KEPT_FREE = 256L * 1024 * 1024;
    /** How often the free space is looked at while a copy is written. */
    private static final long CHECK_EVERY = 8L * 1024 * 1024;
    /** The workspace of the chats of windows without a folder, and of storage folders that don't name theirs. */
    public static final String NO_FOLDER = "GitHub Copilot (no folder)";
    /** The tag of a request VS Code or an extension sent, not the person. */
    public static final String NOT_TYPED = "sent-by-vs-code";
    static final int MOST_FILES = 2_000;
    static final int MOST_FOLDERS = 100_000;
    static final int MANIFEST_MOST = 4 * 1024 * 1024;
    static final int META_MOST = 64 * 1024;
    static final int MAX_PROBLEMS = 5;
    /** A request still being answered in a file younger than this is left for the next import. */
    static final Duration STILL_WRITING = Duration.ofMinutes(5);
    /** How long after an answer ended a chat Copilot saved itself can be dated (never past the next request). */
    static final Duration SAVED_AFTER = Duration.ofSeconds(30);
    /** The same, from when the request was sent, when VS Code doesn't say when the answer ended. */
    static final Duration NO_END = Duration.ofMinutes(10);

    private static final Logger log = LoggerFactory.getLogger(CopilotImportService.class);
    private static final Pattern FILE_NAME = Pattern.compile("[^/\\\\:*?\"<>|\\x00-\\x1f]{1,250}\\.(?i:jsonl|json)");
    private static final String NOT_OURS = "This isn't a part of Import from VS Code: it starts with a line that "
            + "lists the chat files. Choose the folder in Backup & restore and import again.";

    private final PromptService prompts;
    private final JsonMapper json;
    /** Where the session files of a part are copied to be read. */
    final TempCopies tempCopies = new TempCopies(temporaryFolder());
    /** The bytes free where temporary copies go (a test stands in a full drive). */
    LongSupplier freeSpace = CopilotImportService::temporarySpace;

    CopilotImportService(PromptService prompts, JsonMapper json) {
        this.prompts = prompts;
        this.json = json;
    }

    /** Temporary copies an import left when the service was stopped partway: they go when it starts. */
    @PostConstruct
    void removeLeftovers() {
        tempCopies.removeLeftovers();
    }

    @PreDestroy
    void close() {
        tempCopies.close();
    }

    private static Path temporaryFolder() {
        return Path.of(System.getProperty("java.io.tmpdir"));
    }

    private static long temporarySpace() {
        try {
            return Files.getFileStore(temporaryFolder()).getUsableSpace();
        } catch (IOException e) {
            return Long.MAX_VALUE; // not to be asked: the copy itself then says if there is no room
        }
    }

    // ---------------------------------------------------------------- the folders, before importing

    public CopilotFolders folders(List<CopilotFolders.Given> given) {
        if (given == null) {
            throw new BadRequestException("List the storage folders that hold chats: {\"folders\": [...]}");
        }
        if (given.size() > MOST_FOLDERS) {
            throw new BadRequestException("At most " + MOST_FOLDERS + " folders can be looked at in one go");
        }
        Map<CopilotFolders.Given, VsCodeFolder.Project> projects = new IdentityHashMap<>();
        Map<String, CopilotFolders.Given> newest = new HashMap<>();
        Comparator<CopilotFolders.Given> age = Comparator
                .comparing((CopilotFolders.Given g) -> g.modified() == null ? Long.MIN_VALUE : g.modified())
                .thenComparing(g -> Objects.requireNonNullElse(g.key(), ""));
        for (CopilotFolders.Given folder : given) {
            if (folder == null || folder.key() == null) {
                throw new BadRequestException("Each folder needs its key (its path in the chosen folder)");
            }
            VsCodeFolder.Project project = project(folder.meta());
            projects.put(folder, project);
            if (project != null && !folder.obsolete()) {
                newest.merge(project.identity(), folder, (a, b) -> age.compare(a, b) >= 0 ? a : b);
            }
        }
        List<CopilotFolders.Folder> folders = new ArrayList<>();
        int notShown = 0;
        for (CopilotFolders.Given folder : given) {
            VsCodeFolder.Project project = projects.get(folder);
            boolean shown = project != null && !folder.obsolete() && newest.get(project.identity()) == folder;
            notShown += shown ? 0 : 1;
            folders.add(new CopilotFolders.Folder(folder.key(), project == null ? NO_FOLDER
                    : project.agents() ? null : Objects.requireNonNullElse(project.name(), NO_FOLDER), shown));
        }
        return new CopilotFolders(List.copyOf(folders), folders.size(), notShown, NO_FOLDER);
    }

    private static VsCodeFolder.Project project(String meta) {
        return meta == null || meta.length() > META_MOST ? null : VsCodeFolder.read(meta);
    }

    // ---------------------------------------------------------------- one part of the import

    /**
     * The first line of a part: {@code folders} maps each storage folder's key to its workspace.json as read (null
     * when it has none); {@code files} lists the files in the order their bytes follow.
     */
    record Batch(Map<String, String> folders, List<SessionFile> files) {
    }

    /**
     * One session file: its storage folder's key (null for a window without a folder), its name as VS Code gave it
     * ({@code <sessionId>.json} or {@code .jsonl}), its size and date (milliseconds) and whether it is a copy VS Code
     * made while moving the chat to another window ({@code transferred}). {@code skip}: "unreadable" when the page
     * couldn't read it and sends no bytes for it.
     */
    record SessionFile(String folder, String name, long size, Long modified, boolean transferred, String skip) {

        String sessionId() {
            return name.substring(0, name.lastIndexOf('.'));
        }

        boolean jsonl() {
            return name.toLowerCase(Locale.ROOT).endsWith(".jsonl");
        }

        /** A name VS Code gives a session file: anything else isn't one, and is counted as such. */
        boolean named() {
            return FILE_NAME.matcher(name).matches();
        }
    }

    public CopilotImportResult importBatch(InputStream body) throws IOException {
        InputStream in = new BufferedInputStream(body, 64 * 1024);
        try {
            return importPart(in);
        } catch (BadRequestException | InsufficientStorageException e) {
            takeRest(in);
            throw e;
        }
    }

    /**
     * Reads what is left of a refused upload. Left unread, the server closes the connection, the page never hears why
     * and takes PromptBackup to be gone, and the parts after it don't go.
     */
    private static void takeRest(InputStream in) {
        try {
            in.transferTo(OutputStream.nullOutputStream());
        } catch (IOException e) {
            log.debug("The rest of a refused upload didn't arrive: {}", e.getMessage());
        }
    }

    private CopilotImportResult importPart(InputStream in) throws IOException {
        Batch batch = manifest(in);
        Map<SessionFile, Path> stored = new IdentityHashMap<>();
        room(batch);
        try {
            for (SessionFile file : batch.files()) {
                if (file.skip() != null) {
                    continue;
                }
                if (file.named()) {
                    stored.put(file, receive(in, file.size()));
                } else {
                    pass(in, file.size());
                }
            }
            if (in.read() >= 0) {
                throw new BadRequestException("The upload holds more than the chat files it lists. Import again.");
            }
            Tally tally = new Tally();
            Map<String, List<SessionFile>> sessions = new LinkedHashMap<>();
            for (SessionFile file : batch.files()) {
                if (file.named()) {
                    sessions.computeIfAbsent(file.sessionId(), id -> new ArrayList<>()).add(file);
                } else {
                    tally.sessions++;
                    tally.unknownFormat++; // not a name VS Code gives a session file
                    tally.note("A file that isn't one of VS Code's chat sessions (by its name) was left out");
                }
            }
            Instant now = Instant.now();
            for (List<SessionFile> copies : sessions.values()) {
                try {
                    importSession(copies, batch.folders(), stored, now, tally);
                } catch (DataAccessException | TransactionException e) {
                    // the database, not the session: down, or a query that fails for every session; the part fails,
                    // and the page says so (ApiExceptionHandler tells the two apart with ErrorText)
                    throw e;
                } catch (RuntimeException e) {
                    tally.damaged++;
                    tally.note("A chat session couldn't be imported because of an error (the service's log says more)");
                    if (!tally.failureLogged) {
                        tally.failureLogged = true;
                        log.warn("Copilot import: chat session {} couldn't be imported", copies.getFirst().name(), e);
                    }
                }
            }
            // then the requests only a chat saved in their time could be: the part's word-for-word pairs are made
            for (Request request : List.copyOf(tally.waiting)) { // a copy: settling can never change what it walks
                settle(request, false, tally);
            }
            log.info("Copilot import: {} sessions, {} chats, {} added, {} already there, {} skipped, {} in progress; "
                    + "not imported: {} unknown format, {} damaged, {} too large, {} empty, {} unreadable; {} cut "
                    + "short, {} shortened by VS Code, {} unknown parts", tally.sessions, tally.chats, tally.added,
                    tally.alreadyThere, tally.skipped, tally.inProgress, tally.unknownFormat, tally.damaged,
                    tally.tooLarge, tally.empty, tally.unreadable, tally.cutShort, tally.truncated, tally.unknownParts);
            return tally.result();
        } catch (DriveFull e) {
            stored.values().forEach(TempCopies::delete); // first: what is free is then what the person will find
            throw full(batch);
        } finally {
            stored.values().forEach(TempCopies::delete);
        }
    }

    private Batch manifest(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != '\n') {
            if (b < 0 || line.size() >= MANIFEST_MOST) {
                throw new BadRequestException(NOT_OURS);
            }
            line.write(b);
        }
        Batch batch;
        try {
            batch = json.readValue(line.toByteArray(), Batch.class);
        } catch (JacksonException e) {
            throw new BadRequestException(NOT_OURS);
        }
        if (batch == null || batch.files() == null) {
            throw new BadRequestException(NOT_OURS);
        }
        if (batch.files().size() > MOST_FILES) {
            throw new BadRequestException("Send at most " + MOST_FILES + " chat files in one part");
        }
        long total = 0;
        for (SessionFile file : batch.files()) {
            if (file == null || file.name() == null || file.name().isEmpty()) {
                throw new BadRequestException("Each chat file needs its name");
            }
            if (file.skip() != null && !"unreadable".equals(file.skip())) {
                throw new BadRequestException("A file left out is \"unreadable\"");
            }
            long size = file.skip() == null ? file.size() : 0;
            if (file.size() < 0 || size > MOST_BYTES - total) {
                throw new BadRequestException("A part can hold at most " + MOST_BYTES / (1024 * 1024 * 1024)
                        + " GB of chat files");
            }
            total += size;
        }
        return new Batch(batch.folders() == null ? Map.of() : batch.folders(), batch.files());
    }

    /** Refuses a part its drive has no room to copy, before any of it is. */
    private void room(Batch batch) {
        if (freeSpace.getAsLong() - KEPT_FREE < copied(batch)) {
            throw full(batch);
        }
    }

    /** What the copies of a part take. */
    private static long copied(Batch batch) {
        return batch.files().stream().filter(f -> f.skip() == null && f.named()).mapToLong(SessionFile::size).sum();
    }

    /** What reading this part takes and what its drive has, both said: "free about" reads as that much more. */
    private InsufficientStorageException full(Batch batch) {
        return new InsufficientStorageException("There isn't enough free space to read these chats: PromptBackup needs "
                + ChatGptMedia.size(copied(batch) + KEPT_FREE) + " free on the drive of its temporary folder ("
                + temporaryFolder() + "), for a copy of the chat files while it reads them and " + (KEPT_FREE >> 20)
                + " MB to spare, and only " + ChatGptMedia.size(freeSpace.getAsLong()) + " is free. Free some space on "
                + "that drive, then import again.");
    }

    /** The drive filled while a part was copied: said once the copies are gone. */
    private static final class DriveFull extends RuntimeException {

        @java.io.Serial
        private static final long serialVersionUID = 1L;

        DriveFull() {
            super(null, null, false, false);
        }
    }

    /** The next {@code size} bytes, in a temporary file; refused if its drive fills up meanwhile. */
    private Path receive(InputStream in, long size) throws IOException {
        Path file = tempCopies.create();
        boolean done = false;
        try (OutputStream out = Files.newOutputStream(file)) {
            for (long left = size; left > 0; left -= CHECK_EVERY) {
                copy(in, out, Math.min(left, CHECK_EVERY));
                if (freeSpace.getAsLong() < KEPT_FREE) {
                    throw new DriveFull();
                }
            }
            done = true;
            return file;
        } catch (IOException e) {
            if (freeSpace.getAsLong() < KEPT_FREE) {
                throw new DriveFull(); // the write failed for want of room
            }
            throw e;
        } finally {
            if (!done) {
                TempCopies.delete(file);
            }
        }
    }

    /** Past the next {@code size} bytes, unread: a file that isn't a session. */
    private static void pass(InputStream in, long size) throws IOException {
        copy(in, OutputStream.nullOutputStream(), size);
    }

    private static void copy(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long left = size;
        while (left > 0) {
            int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (n < 0) {
                throw new BadRequestException("The upload ended before all the chat files arrived. Import again.");
            }
            out.write(buffer, 0, n);
            left -= n;
        }
    }

    /**
     * One session: the copy VS Code shows, read and saved, with what older copies hold when that one was cut short; or
     * the reason it can't be.
     */
    private void importSession(List<SessionFile> copies, Map<String, String> folders, Map<SessionFile, Path> stored,
            Instant now, Tally tally) throws IOException {
        tally.sessions++;
        List<SessionFile> order = order(copies);
        CopilotSession.Read failed = null;
        List<CopilotSession.Session> readable = new ArrayList<>();
        SessionFile used = null; // the first copy read: where the chats go, as VS Code shows it
        SessionFile cut = null;
        boolean writing = false;
        boolean olderUsed = false;
        for (SessionFile file : order) {
            if (file.skip() != null) {
                if (file != order.getFirst()) {
                    continue; // only the copy VS Code shows counts: an older one left out doesn't matter
                }
                tally.unreadable++;
                tally.note(file.name() + " couldn't be read: VS Code may have been writing it. Import again");
                return;
            }
            CopilotSession.Read read = CopilotSession.read(stored.get(file), file.name(), modified(file, now));
            if (read.problem() != null) {
                failed = failed == null ? read : failed;
                continue;
            }
            if (used == null) {
                used = file;
                olderUsed = failed != null;
            }
            cut = cut == null && read.session().cutShort() ? file : cut;
            writing |= file.modified() != null && Instant.ofEpochMilli(file.modified()).isAfter(
                    now.minus(STILL_WRITING));
            readable.add(read.session());
            if (!read.session().partial()) {
                break;
            }
        }
        if (readable.isEmpty()) {
            switch (Objects.requireNonNull(failed).problem()) {
                case UNKNOWN_FORMAT -> tally.unknownFormat++;
                case DAMAGED -> tally.damaged++;
                case EMPTY -> tally.empty++;
                case TOO_LARGE -> tally.tooLarge++;
            }
            if (failed.why() != null) {
                tally.note(order.getFirst().name() + " wasn't imported: " + failed.why());
            }
            return;
        }
        if (olderUsed) {
            tally.note("A chat session's newest file couldn't be read, so an older copy of it was imported");
        }
        CopilotSession.Session session = CopilotSession.merged(readable);
        if (cut != null) {
            tally.cutShort(cut.name());
        }
        tally.unknownParts += session.unknownParts();
        if (session.turns().isEmpty()) {
            tally.empty++;
            return;
        }
        VsCodeFolder.Project project = used.folder() == null ? null : project(folders.get(used.folder()));
        String workspace = (project == null ? NO_FOLDER
                : Objects.requireNonNullElse(project.agents() ? VsCodeFolder.nameOf(session.workingDirectory())
                        : project.name(), NO_FOLDER)).strip();
        String path = project != null && !project.agents() && project.name() != null ? project.path() : null;
        if (CopilotSession.saveable(workspace) == null) {
            workspace = NO_FOLDER; // a folder name PostgreSQL can't keep: the chats go where a window without one's do
            path = null;
        }
        path = CopilotSession.saveable(path);
        // the conversation as backup() keeps it (stripped, cut to its length), to find its chats again
        String conversation = Text.meta(session.id(), PromptService.MAX_CONVERSATION);
        // imported before from another place (a moved chat, a folder saved as a workspace): where it went then
        String before = prompts.conversationWorkspace(ChatService.COPILOT.source(), conversation).orElse(null);
        if (before != null && !before.equalsIgnoreCase(workspace)) {
            workspace = before;
            path = null;
        }
        List<CopilotSession.Turn> turns = session.turns();
        for (int i = 0; i < turns.size(); i++) {
            CopilotSession.Turn turn = turns.get(i);
            if (turn.needsInput() || turn.running() && writing) {
                tally.inProgress++; // still being answered, or waiting for an answer: the next import adds it
                continue;
            }
            tally.chats++;
            tally.truncated += turn.truncated() ? 1 : 0;
            if (hasNul(turn.prompt(), turn.response())) { // a detail holding one is left out instead
                tally.skipped++; // PostgreSQL keeps no U+0000 in text
                tally.note("A chat holds a null character (U+0000), which PromptBackup can't save, so it was skipped");
                continue;
            }
            tally.workspaces.add(workspace);
            Instant next = i + 1 < turns.size() ? turns.get(i + 1).at() : null;
            settle(new Request(session.title(), session.id(), turn, workspace, path, conversation, next), true, tally);
        }
    }

    /** One request to pair or save: its session's title and id, where it goes, and when the session's next began. */
    private record Request(String title, String sessionId, CopilotSession.Turn turn, String workspace, String path,
            String conversation, Instant next) {
    }

    /** What pairing a request with a chat already there came to. */
    private enum Pairing {
        /** A chat stands for it: already there. */
        TAKEN,
        /** No chat can: it is saved. */
        NONE,
        /** Only a chat saved in its time can, and the part's word-for-word pairs come first: it waits for them. */
        WAIT
    }

    /**
     * Pairs a request with a chat already there, or saves it; on the part's first pass ({@code first}) a request only
     * a chat saved in its time could be waits in {@code tally.waiting} for the end of the part.
     */
    private void settle(Request request, boolean first, Tally tally) {
        try {
            switch (pair(request, first, tally)) {
                case TAKEN -> tally.alreadyThere++; // by Copilot through PromptBackup, or an earlier import of it
                case WAIT -> tally.waiting.add(request);
                case NONE -> save(request, tally);
            }
        } catch (DataAccessException | TransactionException e) {
            throw e; // the database: the part fails (see importBatch)
        } catch (RuntimeException e) {
            // this chat only: the session's chats saved before it stay counted as added, never also as damaged
            tally.skipped++;
            tally.note("A chat couldn't be imported because of an error (the service's log says more)");
            if (!tally.failureLogged) {
                tally.failureLogged = true;
                log.warn("Copilot import: a chat of session {} couldn't be imported", request.sessionId(), e);
            }
        }
    }

    /**
     * The order VS Code would pick a copy in: where it is (a storage folder or a window without a folder before a
     * moved chat's copy; the place with the newest file first), then in a storage folder the .jsonl before the .json,
     * and in the places of windows without a folder (more than one folder of VS Code) the newest first.
     */
    private static List<SessionFile> order(List<SessionFile> copies) {
        Map<String, List<SessionFile>> places = new LinkedHashMap<>();
        for (SessionFile file : copies) {
            places.computeIfAbsent(file.transferred() + "|" + file.folder(), p -> new ArrayList<>()).add(file);
        }
        Comparator<List<SessionFile>> placeOrder = Comparator
                .comparing((List<SessionFile> place) -> place.getFirst().transferred())
                .thenComparing(place -> place.stream().mapToLong(CopilotImportService::date).max()
                        .orElse(Long.MIN_VALUE), Comparator.reverseOrder())
                .thenComparing(place -> Objects.requireNonNullElse(place.getFirst().folder(), ""));
        Comparator<SessionFile> inFolder = Comparator.comparing((SessionFile f) -> !f.jsonl())
                .thenComparing(SessionFile::name);
        Comparator<SessionFile> byDate = Comparator.comparing(CopilotImportService::date, Comparator.reverseOrder())
                .thenComparing(inFolder);
        List<SessionFile> order = new ArrayList<>();
        places.values().stream().sorted(placeOrder).forEach(place -> place.stream()
                .sorted(place.getFirst().folder() == null ? byDate : inFolder).forEach(order::add));
        return order;
    }

    private static long date(SessionFile file) {
        return file.modified() == null ? Long.MIN_VALUE : file.modified();
    }

    /**
     * Whether a chat already saved is this request: the same question in the workspace, saved while it ran (see
     * {@link #until}) by Copilot itself ({@link ChatService#tools}: copilot-mcp, or mcp for a backup naming no source),
     * or by an earlier import of this session, whatever the question's length. Another AI tool's answer to the same
     * question (asked of Claude Code side by side), a chat added by hand and another import's chat never are. Of
     * several, the session's own comes first, then the one with the same answer, then the one saved nearest the
     * request's end. One chat stands for one request at most: in this part ({@code tally.taken}), and for an AI tool's
     * chat in every part and import after ({@link PromptService#claim}). Within a part the chats holding a request's
     * answer word for word go to their requests first: on the {@code first} pass a request takes only its own session's
     * chat or one with its answer, and waits when only a chat saved in its time could be it.
     */
    private Pairing pair(Request request, boolean first, Tally tally) {
        CopilotSession.Turn turn = request.turn();
        Instant end = turn.end() != null && !turn.end().isBefore(turn.at()) ? turn.end() : turn.at();
        for (PromptService.SavedChat chat : prompts.savedDuring(request.workspace(), turn.prompt(), turn.response(),
                turn.at(), until(turn, request.next()), end, ChatService.SOURCES, ChatService.COPILOT.source(),
                request.conversation(), ChatService.COPILOT.tools(), ChatService.COPILOT.unnamed())) {
            if (tally.taken.contains(chat.id())) {
                continue;
            }
            if (first && !chat.ours() && !chat.sameAnswer()) {
                return Pairing.WAIT; // best first: the chats left are only saved in its time
            }
            if (chat.ours() || prompts.claim(chat.id(), ChatService.SOURCES, ChatService.COPILOT.otherTools(),
                    ChatService.COPILOT.source(), request.conversation())) {
                tally.taken.add(chat.id());
                if (chat.ours() && !chat.sameAnswer()) {
                    complete(chat.id(), request, tally);
                }
                return Pairing.TAKEN;
            }
        }
        return Pairing.NONE;
    }

    /**
     * Completes a chat this import saved when the file then held only part of the answer (VS Code was still writing
     * it): the request is finished now, the stored answer is the start of this one (or empty), and the chat was never
     * edited. A chat an AI tool saved is never rewritten.
     */
    private void complete(long id, Request request, Tally tally) {
        CopilotSession.Turn turn = request.turn();
        if (!turn.finished() || turn.response() == null) {
            return;
        }
        PromptEntry chat = prompts.get(id);
        if (ChatService.COPILOT.source().equals(chat.source())
                && request.conversation().equals(chat.conversationId())
                && chat.updatedAt().equals(chat.createdAt())
                && turn.response().length() > chat.response().length()
                && turn.response().startsWith(chat.response())
                && prompts.fillInImported(id, new PromptService.Imported(chat.source(), chat.conversationId(),
                        chat.prompt(), chat.response()), chat.prompt(), turn.response())) {
            tally.completed++;
        }
    }

    /**
     * When a chat saved while this request ran was saved before: a little after its answer ended, or {@link #NO_END}
     * after it was sent when VS Code doesn't say; never past the next request (an empty time when that came at once).
     */
    static Instant until(CopilotSession.Turn turn, Instant next) {
        Instant until = turn.end() != null && !turn.end().isBefore(turn.at()) ? turn.end().plus(SAVED_AFTER)
                : turn.at().plus(NO_END);
        return next != null && next.isBefore(until) ? next : until;
    }

    private void save(Request request, Tally tally) {
        CopilotSession.Turn turn = request.turn();
        String chat = request.title() == null ? "An untitled chat" : "Chat \"" + request.title() + "\"";
        try {
            BackupResult result = prompts.backup(new PromptInput(request.workspace(), null, turn.prompt(),
                    turn.response(), turn.model(), ChatService.COPILOT.source(),
                    turn.typed() ? List.of() : List.of(NOT_TYPED), request.sessionId(), turn.at(), request.path(),
                    PromptService.cutConversationTitle(request.title())), ChatService.COPILOT.source());
            if (result.duplicate()) {
                // the same text already there: unless another AI tool or an import saved it, it stands for this
                // request from now on (Claude Code's own chat stays for Claude Code's import to find); taken in this
                // part only when it does, so a chat another session took stays free for that session's request
                if (prompts.claim(result.id(), ChatService.SOURCES, ChatService.COPILOT.otherTools(),
                        ChatService.COPILOT.source(), request.conversation())) {
                    tally.taken.add(result.id());
                }
                tally.alreadyThere++;
            } else {
                tally.taken.add(result.id());
                tally.added++;
            }
        } catch (BadRequestException e) {
            tally.skipped++;
            tally.note(chat + ": " + e.getMessage());
        } catch (DataIntegrityViolationException e) {
            tally.skipped++; // this chat only: a text or value the database turns down; the others go on
            tally.note("A chat the database couldn't store was skipped (the service's log says more)");
            if (!tally.refusalLogged) {
                tally.refusalLogged = true;
                log.warn("Copilot import: the database turned down a chat of session {}", request.sessionId(), e);
            }
        }
    }

    private static boolean hasNul(String... texts) {
        for (String text : texts) {
            if (text != null && text.indexOf('\u0000') >= 0) {
                return true;
            }
        }
        return false;
    }

    private static Instant modified(SessionFile file, Instant now) {
        return file.modified() == null || file.modified() <= 0 ? now : Instant.ofEpochMilli(file.modified());
    }

    private static final class Tally {

        int sessions;
        int chats;
        int added;
        int alreadyThere;
        int completed;
        int skipped;
        int inProgress;
        int unknownFormat;
        int damaged;
        int tooLarge;
        int empty;
        int unreadable;
        int cutShort;
        int truncated;
        int unknownParts;
        boolean failureLogged;
        boolean refusalLogged;
        final Set<String> workspaces = new LinkedHashSet<>();
        /** The chats that stand for a request of this part already: each one for one request at most. */
        final Set<Long> taken = new HashSet<>();
        /** The part's requests only a chat saved in their time could be, paired after its word-for-word pairs. */
        final List<Request> waiting = new ArrayList<>();
        final List<String> problems = new ArrayList<>();
        private final Set<String> said = new HashSet<>();
        /** The first of the cut files, told apart from the problems so that they never crowd those out. */
        private final List<String> cutShortFiles = new ArrayList<>();

        void cutShort(String file) {
            cutShort++;
            if (cutShortFiles.size() < MAX_PROBLEMS) {
                cutShortFiles.add(file);
            }
        }

        void note(String problem) {
            if (problems.size() < MAX_PROBLEMS && said.add(problem)) {
                problems.add(problem);
            }
        }

        CopilotImportResult result() {
            return new CopilotImportResult(sessions, chats, added, alreadyThere, completed, skipped, inProgress,
                    List.copyOf(workspaces), unknownFormat, damaged, tooLarge, empty, unreadable, cutShort,
                    List.copyOf(cutShortFiles), truncated, unknownParts, List.copyOf(problems));
        }
    }
}
