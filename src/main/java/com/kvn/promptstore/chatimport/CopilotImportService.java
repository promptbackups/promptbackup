package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.prompt.BackupResult;
import com.kvn.promptstore.prompt.PromptInput;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.web.BadRequestException;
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
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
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
 * folder's or a window without a folder's before a copy VS Code made while moving a chat, the newest first, and in one
 * folder the .jsonl before the .json (VS Code reads that one). A copy that is too large or that the page couldn't read
 * ends there; a damaged one, or one in a format PromptBackup doesn't know, gives way to the next. Each request and its
 * answer is saved like any backed-up chat (same dedupe, automatic tags, the original date), in its own transaction, so
 * importing again adds only what is new; a chat Copilot saved itself through PromptBackup's connection while the
 * request ran (the same question, between the request and the end of its answer) is counted, not added again.
 */
@Service
public class CopilotImportService {

    /** The largest session file imported, for now: the attachment limit, well within what the service can take. */
    public static final long MOST_BYTES = 100L * 1024 * 1024;
    /** The workspace of the chats of windows without a folder, and of storage folders that don't name theirs. */
    public static final String NO_FOLDER = "GitHub Copilot (no folder)";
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

    CopilotImportService(PromptService prompts, JsonMapper json) {
        this.prompts = prompts;
        this.json = json;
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
        return new CopilotFolders(List.copyOf(folders), folders.size(), notShown, MOST_BYTES, NO_FOLDER);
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
     * made while moving the chat to another window ({@code transferred}). {@code skip}: "too-large" or "unreadable"
     * when the page sends no bytes for it, and why.
     */
    record SessionFile(String folder, String name, long size, Long modified, boolean transferred, String skip) {

        String sessionId() {
            return name.substring(0, name.lastIndexOf('.'));
        }

        boolean jsonl() {
            return name.toLowerCase(Locale.ROOT).endsWith(".jsonl");
        }
    }

    public CopilotImportResult importBatch(InputStream body) throws IOException {
        InputStream in = new BufferedInputStream(body, 64 * 1024);
        Batch batch = manifest(in);
        Map<SessionFile, Path> stored = new IdentityHashMap<>();
        try {
            for (SessionFile file : batch.files()) {
                if (file.skip() == null) {
                    stored.put(file, receive(in, file.size()));
                }
            }
            Map<String, List<SessionFile>> sessions = new LinkedHashMap<>();
            for (SessionFile file : batch.files()) {
                sessions.computeIfAbsent(file.sessionId(), id -> new ArrayList<>()).add(file);
            }
            Tally tally = new Tally();
            Instant now = Instant.now();
            for (List<SessionFile> copies : sessions.values()) {
                importSession(copies, batch.folders(), stored, now, tally);
            }
            log.info("Copilot import: {} sessions, {} chats, {} added, {} already there, {} skipped, {} in progress; "
                    + "not imported: {} unknown format, {} damaged, {} too large, {} empty, {} unreadable; {} cut "
                    + "short, {} unknown parts", tally.sessions, tally.chats, tally.added, tally.alreadyThere,
                    tally.skipped, tally.inProgress, tally.unknownFormat, tally.damaged, tally.tooLarge, tally.empty,
                    tally.unreadable, tally.cutShort, tally.unknownParts);
            return tally.result();
        } finally {
            stored.values().forEach(CopilotImportService::delete);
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
        for (SessionFile file : batch.files()) {
            if (file == null || file.name() == null || !FILE_NAME.matcher(file.name()).matches()) {
                throw new BadRequestException("Only VS Code's chat session files (<session id>.json or .jsonl) "
                        + "are imported");
            }
            if (file.size() < 0 || file.skip() == null && file.size() > MOST_BYTES) {
                throw new BadRequestException("A chat file can be at most " + MOST_BYTES / (1024 * 1024) + " MB");
            }
            if (file.skip() != null && !"too-large".equals(file.skip()) && !"unreadable".equals(file.skip())) {
                throw new BadRequestException("A file left out is \"too-large\" or \"unreadable\"");
            }
        }
        return new Batch(batch.folders() == null ? Map.of() : batch.folders(), batch.files());
    }

    /** The next {@code size} bytes, in a temporary file. */
    private static Path receive(InputStream in, long size) throws IOException {
        Path file = Files.createTempFile("promptbackup-copilot-", ".tmp");
        boolean done = false;
        try (OutputStream out = Files.newOutputStream(file)) {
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
            done = true;
            return file;
        } finally {
            if (!done) {
                delete(file);
            }
        }
    }

    /** One session: the copy VS Code shows, read and saved; or the reason it can't be. */
    private void importSession(List<SessionFile> copies, Map<String, String> folders, Map<SessionFile, Path> stored, Instant now,
            Tally tally) throws IOException {
        tally.sessions++;
        List<SessionFile> order = order(copies);
        CopilotSession.Problem problem = null;
        CopilotSession.Session session = null;
        SessionFile used = null;
        for (SessionFile file : order) {
            if (file.skip() != null) {
                if (file != order.getFirst()) {
                    continue; // only the copy VS Code shows counts: an older one left out doesn't matter
                }
                if ("too-large".equals(file.skip())) {
                    tally.tooLarge++;
                } else {
                    tally.unreadable++;
                }
                return;
            }
            CopilotSession.Read read = CopilotSession.read(stored.get(file), file.name(), modified(file, now));
            if (read.problem() == null) {
                session = read.session();
                used = file;
                break;
            }
            problem = problem == null ? read.problem() : problem;
        }
        if (session == null) {
            switch (Objects.requireNonNull(problem)) {
                case UNKNOWN_FORMAT -> tally.unknownFormat++;
                case DAMAGED -> tally.damaged++;
                case EMPTY -> tally.empty++;
            }
            return;
        }
        if (problem != null) {
            tally.note("A chat session's newest file couldn't be read, so an older copy of it was imported");
        }
        tally.cutShort += session.cutShort() ? 1 : 0;
        tally.unknownParts += session.unknownParts();
        if (session.turns().isEmpty()) {
            tally.empty++;
            return;
        }
        VsCodeFolder.Project project = used.folder() == null ? null : project(folders.get(used.folder()));
        String workspace = project == null ? NO_FOLDER
                : Objects.requireNonNullElse(project.agents() ? VsCodeFolder.nameOf(session.workingDirectory())
                        : project.name(), NO_FOLDER);
        String path = project != null && !project.agents() && project.name() != null ? project.path() : null;
        boolean writing = used.modified() != null && Instant.ofEpochMilli(used.modified()).isAfter(
                now.minus(STILL_WRITING));
        List<CopilotSession.Turn> turns = session.turns();
        for (int i = 0; i < turns.size(); i++) {
            CopilotSession.Turn turn = turns.get(i);
            if (turn.needsInput() || turn.running() && writing) {
                tally.inProgress++; // still being answered, or waiting for an answer: the next import adds it
                continue;
            }
            tally.chats++;
            tally.workspaces.add(workspace);
            Instant next = i + 1 < turns.size() ? turns.get(i + 1).at() : null;
            if (savedWhileItRan(workspace, session.id(), turn, next, tally)) {
                tally.alreadyThere++; // by Copilot through PromptBackup, or by an earlier import of this session
                continue;
            }
            save(session, turn, workspace, path, tally);
        }
    }

    /**
     * The order VS Code would pick a copy in: where it is (a storage folder or a window without a folder before a
     * moved chat's copy; the place with the newest file first), then in one place the .jsonl before the .json.
     */
    private static List<SessionFile> order(List<SessionFile> copies) {
        Map<String, List<SessionFile>> places = new LinkedHashMap<>();
        for (SessionFile file : copies) {
            places.computeIfAbsent(file.transferred() + "|" + file.folder(), p -> new ArrayList<>()).add(file);
        }
        Comparator<List<SessionFile>> placeOrder = Comparator
                .comparing((List<SessionFile> place) -> place.getFirst().transferred())
                .thenComparing(place -> place.stream().mapToLong(f -> f.modified() == null ? Long.MIN_VALUE
                        : f.modified()).max().orElse(Long.MIN_VALUE), Comparator.reverseOrder())
                .thenComparing(place -> Objects.requireNonNullElse(place.getFirst().folder(), ""));
        List<SessionFile> order = new ArrayList<>();
        places.values().stream().sorted(placeOrder).forEach(place -> place.stream()
                .sorted(Comparator.comparing((SessionFile f) -> !f.jsonl()).thenComparing(SessionFile::name)).forEach(order::add));
        return order;
    }

    /**
     * Whether a chat already saved is this request: the same question in the workspace, saved while it ran (see
     * {@link #until}) by an AI tool, or by an earlier import of this session. A question shorter than {@link
     * PromptService#SAME_QUESTION_MIN} characters ("continue") can't tell one asking from another, so only the same
     * answer counts for it ({@link PromptService#backup}'s check). One chat stands for one request at most.
     */
    private boolean savedWhileItRan(String workspace, String conversation, CopilotSession.Turn turn, Instant next,
            Tally tally) {
        if (turn.prompt().codePoints().filter(c -> !Character.isWhitespace(c)).count()
                < PromptService.SAME_QUESTION_MIN) {
            return false;
        }
        for (long id : prompts.savedDuring(workspace, turn.prompt(), turn.at(), until(turn, next),
                ChatService.COPILOT.source(), conversation)) {
            if (tally.taken.add(id)) {
                return true;
            }
        }
        return false;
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

    private void save(CopilotSession.Session session, CopilotSession.Turn turn, String workspace, String path,
            Tally tally) {
        String chat = session.title() == null ? "An untitled chat" : "Chat \"" + session.title() + "\"";
        try {
            BackupResult result = prompts.backup(new PromptInput(workspace, null, turn.prompt(), turn.response(),
                    turn.model(), ChatService.COPILOT.source(), List.of(), session.id(), turn.at(), path,
                    PromptService.cutConversationTitle(session.title())), ChatService.COPILOT.source());
            tally.taken.add(result.id());
            if (result.duplicate()) {
                tally.alreadyThere++;
            } else {
                tally.added++;
            }
        } catch (BadRequestException e) {
            tally.skipped++;
            tally.note(chat + ": " + e.getMessage());
        }
    }

    private static Instant modified(SessionFile file, Instant now) {
        return file.modified() == null || file.modified() <= 0 ? now : Instant.ofEpochMilli(file.modified());
    }

    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Could not delete the temporary import file {}: {}", file, e.getMessage());
        }
    }

    private static final class Tally {

        int sessions;
        int chats;
        int added;
        int alreadyThere;
        int skipped;
        int inProgress;
        int unknownFormat;
        int damaged;
        int tooLarge;
        int empty;
        int unreadable;
        int cutShort;
        int unknownParts;
        final Set<String> workspaces = new LinkedHashSet<>();
        /** The chats that stand for a request of this part already: each one for one request at most. */
        final Set<Long> taken = new HashSet<>();
        final List<String> problems = new ArrayList<>();
        private final Set<String> said = new HashSet<>();

        void note(String problem) {
            if (problems.size() < MAX_PROBLEMS && said.add(problem)) {
                problems.add(problem);
            }
        }

        CopilotImportResult result() {
            return new CopilotImportResult(sessions, chats, added, alreadyThere, skipped, inProgress,
                    List.copyOf(workspaces), unknownFormat, damaged, tooLarge, empty, unreadable, cutShort,
                    unknownParts, List.copyOf(problems));
        }
    }
}
