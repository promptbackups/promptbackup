package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.attachment.AttachmentService;
import com.kvn.promptstore.prompt.BackupResult;
import com.kvn.promptstore.prompt.PromptInput;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.support.Text;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.workspace.WorkspaceService;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;

/**
 * Imports a ChatGPT or Claude.ai history download, or one Claude Code session file: each exchange is saved like any
 * backed-up prompt (same dedupe, so importing a newer download adds only what is new; automatic tags; the original
 * date). An exchange that can't be stored is skipped and reported; it never stops the rest. Each exchange is its own
 * transaction, so an import cut short keeps what it saved and a second run finishes it.
 *
 * <p>A ChatGPT download's pictures and voice clips are kept with their chats ({@link ChatGptMedia}); a chat imported
 * before that, with a marker line where each picture was, is found again by that text and gets its pictures in place
 * of the markers, and nothing else of it changes. A chat saved from some parts of a split download keeps a record of
 * what it waits for ({@link SplitChat}), and the parts chosen later are put into it ({@link #alreadySaved}).
 */
@Service
public class ChatImportService {

    static final int MAX_PROBLEMS = 5;
    /** How far before an exchange's first and after its last line a chat saved by another tool can be dated. */
    static final Duration BEFORE = Duration.ofMinutes(1);
    static final Duration AFTER = Duration.ofMinutes(2);
    private static final Logger log = LoggerFactory.getLogger(ChatImportService.class);
    /** Why an exchange was left out when saving it failed for a reason of its own (logged in full). */
    static final String NOT_SAVED = "an exchange couldn't be saved, so it was left out";
    static final String LIST_UNREADABLE = "The list of pictures in this download couldn't be read, so some pictures "
            + "may be missing.";

    private final ChatExportReader reader;
    private final ImportSpool spool;
    private final PromptService prompts;
    private final AttachmentService attachments;
    private final long mostMediaBytes;
    private final int mostMediaFiles;

    /**
     * {@code mostMediaBytes} and {@code mostMediaFiles}: the most bytes of pictures and voice clips one import reads
     * from a download (besides at most about twice the download's size) and the most of those files it keeps.
     */
    ChatImportService(ChatExportReader reader, ImportSpool spool, PromptService prompts, AttachmentService attachments,
            @Value("${promptstore.import.max-media-bytes:17179869184}") long mostMediaBytes,
            @Value("${promptstore.import.max-media-files:50000}") int mostMediaFiles) {
        this.reader = reader;
        this.spool = spool;
        this.prompts = prompts;
        this.attachments = attachments;
        if (mostMediaBytes < 1) {
            throw new IllegalArgumentException("promptstore.import.max-media-bytes (PROMPTSTORE_IMPORT_MAX_MEDIA_BYTES) "
                    + "is " + mostMediaBytes + ": it must be 1 or more");
        }
        if (mostMediaFiles < 1) {
            throw new IllegalArgumentException("promptstore.import.max-media-files (PROMPTSTORE_IMPORT_MAX_MEDIA_FILES) "
                    + "is " + mostMediaFiles + ": it must be 1 or more");
        }
        this.mostMediaBytes = mostMediaBytes;
        this.mostMediaFiles = mostMediaFiles;
    }

    /**
     * {@code workspace} null or blank: "ChatGPT" or "Claude" after where the chats came from, and for a Claude Code
     * session the name of its project folder.
     */
    public ChatImportResult importFile(InputStream body, String workspace) {
        return importFile(body, -1, workspace);
    }

    /** The same, {@code length} the number of bytes of the file when the request says it (-1 when not). */
    ChatImportResult importFile(InputStream body, long length, String workspace) {
        return importFile(body, length, workspace, false);
    }

    /**
     * One Claude Code session file and nothing else (what Claude Code's session hook hands over), into the workspace
     * of its project folder; anything else is refused.
     */
    public ChatImportResult importClaudeCodeSession(InputStream body) {
        return importFile(body, -1, null, true);
    }

    /** The .zip parts of one ChatGPT download, one after another in {@code body}: their names and lengths. */
    record Upload(String name, long size) {
    }

    ChatImportResult importParts(InputStream body, List<Upload> uploads, String workspace) {
        String chosen = chosen(workspace);
        List<Path> files = spool.copyAll(body, uploads.stream().map(Upload::size).toList());
        try {
            Tally tally = tally(uploads.stream().mapToLong(Upload::size).sum());
            List<ChatExportReader.Part> parts = new ArrayList<>();
            for (int i = 0; i < files.size(); i++) {
                parts.add(new ChatExportReader.Part(files.get(i), uploads.get(i).name()));
            }
            reader.read(parts, (service, conversation, inParts) -> save(service, conversation, inParts, chosen, tally));
            return finish(tally);
        } finally {
            files.forEach(spool::delete);
        }
    }

    private static String chosen(String workspace) {
        String chosen = workspace == null || workspace.isBlank() ? null : workspace.strip();
        if (chosen != null && chosen.length() > WorkspaceService.MAX_NAME) {
            throw new BadRequestException("The workspace name is too long: use at most " + WorkspaceService.MAX_NAME
                    + " characters");
        }
        return chosen;
    }

    private Tally tally(long uploadBytes) {
        return new Tally(attachments, ChatGptMedia.Limits.forUpload(uploadBytes, mostMediaBytes, mostMediaFiles));
    }

    private ChatImportResult finish(Tally tally) {
        ChatImportResult result = tally.result();
        log.info("Chat import: {} chats, {} exchanges, {} added, {} already there, {} skipped, {} saved by the tool, "
                + "{} in progress; {}", tally.chats, tally.exchanges, tally.added, tally.alreadyThere, tally.skipped,
                tally.savedByTool, tally.inProgress, result.pictures());
        return result;
    }

    private ChatImportResult importFile(InputStream body, long length, String workspace, boolean sessionOnly) {
        String chosen = chosen(workspace);
        Path file = null;
        try {
            file = spool.copy(body, length);
            Tally tally = tally(Files.size(file));
            if (ClaudeCodeSession.looksLike(firstLine(file))) {
                importSession(file, chosen, tally);
            } else if (sessionOnly) {
                throw new BadRequestException("This isn't a Claude Code session: only the .jsonl files Claude Code "
                        + "writes in its projects folder are kept");
            } else {
                reader.read(file, (service, conversation, files) -> save(service, conversation, files, chosen, tally));
            }
            return finish(tally);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            spool.delete(file);
        }
    }

    private void save(ChatService service, tools.jackson.databind.JsonNode conversation, ChatGptFiles files,
            String chosen, Tally tally) {
        String workspace = chosen != null ? chosen : service.label();
        tally.chats++;
        tally.services.add(service.label());
        tally.workspaces.add(workspace);
        if (service == ChatService.CHATGPT) {
            ChatGptMedia media = tally.media(files);
            List<ChatGptExport.Exchange> exchanges = ChatGptExport.read(conversation, files);
            Saved saved = new Saved(files.parts() != null, ChatGptExport.id(conversation), workspace);
            for (ChatGptExport.Exchange exchange : exchanges) {
                saveChatGpt(exchange, media, saved, tally);
            }
            ChatGptFiles.LeftOut leftOut = files.leftOut(ChatGptExport.id(conversation));
            if (leftOut.count() > 0) {
                media.overLimit += leftOut.count();
                String chat = exchanges.isEmpty() ? "A chat"
                        : chatName(exchanges.getFirst().render(ChatGptExport.Version.EARLIER, null));
                tally.note(leftOutNote(chat, leftOut, files.limits()));
            }
            return;
        }
        for (ChatExchange exchange : ClaudeExport.exchanges(conversation)) {
            saveExchange(service, exchange, workspace, null, tally);
        }
    }

    /**
     * Keeps the exchange's pictures and voice clips, then saves it in full, unless the workspace holds this turn of the
     * conversation already ({@link #alreadySaved}).
     */
    private void saveChatGpt(ChatGptExport.Exchange exchange, ChatGptMedia media, Saved saved, Tally tally) {
        try {
            keepAndSave(exchange, media, saved, tally);
        } catch (TransientDataAccessException | DataAccessResourceFailureException e) {
            throw e;
        } catch (RuntimeException | StackOverflowError e) {
            // before saveExchange counted it (it handles its own failures)
            log.warn("Could not keep the pictures of an imported exchange; leaving it out", e);
            tally.exchanges++;
            tally.skip(chatName(exchange.render(ChatGptExport.Version.EARLIER, null)) + ": " + NOT_SAVED);
        }
    }

    private void keepAndSave(ChatGptExport.Exchange exchange, ChatGptMedia media, Saved saved, Tally tally) {
        if (!exchange.pointsAtFiles()) {
            saveExchange(ChatService.CHATGPT, exchange.render(ChatGptExport.Version.FULL, null), saved.workspace, null,
                    tally);
            return;
        }
        media.keep(exchange.media(), chatName(exchange.render(ChatGptExport.Version.EARLIER, null)), tally::note);
        ChatExchange full = exchange.render(ChatGptExport.Version.FULL, media::shown);
        ChatExchange save = full;
        if (!hasNul(full) && prompts.findImported(saved.workspace, imported(full)).isEmpty()) {
            save = alreadySaved(exchange, media, saved, tally).orElse(full);
        }
        OptionalLong added = saveExchange(ChatService.CHATGPT, save, saved.workspace, null, tally);
        if (saved.inParts && added.isPresent()) {
            remember(added.getAsLong(), SplitChat.of(exchange, media::url, media::notChosen));
        }
    }

    /**
     * The chat an earlier import saved for this very turn (the same conversation and time, so a turn that only says the
     * same words is a chat of its own), as this import leaves it; saving that again adds nothing. It is one of:
     * <ul>
     * <li>one filled in already with just these files;</li>
     * <li>one saved from parts of a split download ({@link SplitChat}): the files it was waiting for are put into
     * it;</li>
     * <li>one still as imports wrote it before pictures were kept: the files are put in place of its marker lines. Not
     * one saved from parts: its record says what it waits for, and nothing else is put into it.</li>
     * </ul>
     * A chat edited since is never rewritten. Any other chat stays as it is, and the exchange is saved as a new one, so
     * a newer download with a picture an earlier one lacked adds the chat again.
     */
    private Optional<ChatExchange> alreadySaved(ChatGptExport.Exchange exchange, ChatGptMedia media, Saved saved,
            Tally tally) {
        List<PromptService.StoredChat> turn = saved.chats().stream()
                .filter(chat -> chat.createdAt().equals(exchange.at())).toList();
        ChatExchange filled = exchange.render(ChatGptExport.Version.FILLED_IN, media::shown);
        if (turn.stream().anyMatch(chat -> sameStored(filled, chat))) {
            return Optional.of(filled);
        }
        for (PromptService.StoredChat chat : turn) {
            Optional<SplitChat.Filled> found = chat.parts() == null ? Optional.empty() : SplitChat.read(chat.parts())
                    .with(chat.prompt(), chat.response(), exchange, media::url, media::notChosen);
            if (found.isPresent()) {
                ChatExchange before = found.get().before();
                ChatExchange after = found.get().after();
                if (chat.edited() || sameStored(after, chat)) {
                    return Optional.of(before);
                }
                if (fill(chat, before, after, tally)) {
                    remember(chat.id(), found.get().then());
                }
                return Optional.of(after);
            }
        }
        ChatExchange earlier = exchange.render(ChatGptExport.Version.EARLIER, media::shown);
        for (PromptService.StoredChat chat : turn) {
            if (chat.parts() == null && sameStored(earlier, chat)) {
                if (chat.edited()) {
                    return Optional.of(earlier);
                }
                if (fill(chat, earlier, filled, tally) && saved.inParts) {
                    remember(chat.id(), SplitChat.of(exchange, media::url, media::notChosen));
                }
                return Optional.of(filled);
            }
        }
        return Optional.empty();
    }

    private boolean fill(PromptService.StoredChat chat, ChatExchange before, ChatExchange after, Tally tally) {
        boolean done = prompts.fillInImported(chat.id(), imported(before), after.prompt(), after.response());
        if (done) {
            tally.filledIn++;
        }
        return done;
    }

    /** A record that doesn't get written, or no longer fits the text, only means the chat is added again later. */
    private void remember(long id, SplitChat record) {
        prompts.rememberImportedParts(id, record.json());
    }

    private static boolean sameStored(ChatExchange exchange, PromptService.StoredChat chat) {
        return exchange.prompt().equals(chat.prompt())
                && Objects.requireNonNullElse(exchange.response(), "").equals(chat.response());
    }

    /** The chats earlier imports saved for one conversation, read only when needed, and once. */
    private final class Saved {

        final boolean inParts;
        final String conversationId;
        final String workspace;
        private List<PromptService.StoredChat> chats;

        Saved(boolean inParts, String conversationId, String workspace) {
            this.inParts = inParts;
            this.conversationId = conversationId;
            this.workspace = workspace;
        }

        List<PromptService.StoredChat> chats() {
            if (chats == null) {
                chats = prompts.importedOf(workspace, ChatService.CHATGPT.source(), conversationId);
            }
            return chats;
        }
    }

    /** The chat an import of this ChatGPT exchange saved, as the import would have saved it. */
    private static PromptService.Imported imported(ChatExchange exchange) {
        return new PromptService.Imported(ChatService.CHATGPT.source(), exchange.conversationId(), exchange.prompt(),
                exchange.response());
    }

    /** A message of the exchange holds U+0000: it is never sent to the database. */
    private static boolean hasNul(ChatExchange exchange) {
        return hasNul(exchange.prompt()) || hasNul(exchange.response());
    }

    /** What a chat says of the pictures ChatGPT made that it left out, with the limit or limits that did. */
    static String leftOutNote(String chat, ChatGptFiles.LeftOut leftOut, ChatGptFiles.Limits limits) {
        List<String> past = new ArrayList<>();
        if (leftOut.pastChat() > 0) {
            past.add(String.format(Locale.ROOT, "%,d in a chat", limits.madePerChat()));
        }
        if (leftOut.pastDownload() > 0) {
            past.add(String.format(Locale.ROOT, "%,d in a download", limits.entries()));
        }
        int count = leftOut.count();
        return String.format(Locale.ROOT, "%s: %,d %s ChatGPT made %s kept, past the most one import keeps (%s)", chat,
                count, count == 1 ? "picture" : "pictures", count == 1 ? "wasn't" : "weren't", String.join(", ", past));
    }

    /** How problems name a chat: by its conversation's title. */
    private static String chatName(ChatExchange exchange) {
        return exchange.title() == null || exchange.title().isBlank() ? "An untitled chat"
                : "Chat \"" + exchange.title() + "\"";
    }

    /** One Claude Code session: its exchanges go to the workspace of the project folder Claude Code worked in. */
    private void importSession(Path file, String chosen, Tally tally) throws IOException {
        ClaudeCodeSession.Contents contents;
        // a decoder that replaces broken bytes instead of failing on them, like a browser would
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(Files.newInputStream(file),
                StandardCharsets.UTF_8))) {
            contents = ClaudeCodeSession.read(lines, Instant.now());
        }
        ChatService service = ChatService.CLAUDE_CODE;
        tally.chats++;
        tally.services.add(service.label());
        tally.savedByTool += contents.savedByTool();
        tally.inProgress += contents.inProgress();
        tally.exchanges += contents.savedByTool() + contents.inProgress();
        if (contents.unreadableLines() > 0) {
            tally.note(contents.unreadableLines() + (contents.unreadableLines() == 1 ? " line" : " lines")
                    + " of the session couldn't be read and " + (contents.unreadableLines() == 1 ? "was" : "were")
                    + " left out (the file may be cut short)");
        }
        for (ClaudeCodeSession.Exchange exchange : contents.exchanges()) {
            // PostgreSQL text keeps no U+0000: a folder holding one counts as none (the chats go where a session's
            // without one do), so does a session id, title or model (the exchange is saved without it)
            String cwd = hasNul(exchange.cwd()) ? null : exchange.cwd();
            String folder = ClaudeCodeSession.workspaceName(cwd);
            String workspace = chosen != null ? chosen : Objects.requireNonNullElse(folder, service.label());
            tally.workspaces.add(workspace);
            ChatExchange chat = withoutNulDetails(exchange.chat());
            if (chat.at() != null && exchange.until() != null && savedMeanwhile(workspace, chat, exchange.until())) {
                tally.exchanges++; // saved while it happened, by a hook or another way: already there
                tally.alreadyThere++;
                continue;
            }
            saveExchange(service, chat, workspace, chosen == null && folder != null ? cwd : null, tally);
        }
    }

    /**
     * Whether this exchange was saved while it happened: by Claude Code itself (over MCP, or by the old Stop hook:
     * {@link ChatService#tools}), or by an earlier import of this session. Another AI tool's answer to the same
     * question (asked of Copilot side by side), a chat without a source and another import's chat are never this one.
     */
    private boolean savedMeanwhile(String workspace, ChatExchange chat, Instant until) {
        if (hasNul(chat.prompt()) || hasNul(chat.response())) {
            return false; // never sent to the database: saveExchange skips it, saying why
        }
        return !prompts.savedDuring(workspace, chat.prompt(), chat.response(), chat.at().minus(BEFORE),
                until.plus(AFTER), until, ChatService.SOURCES, ChatService.CLAUDE_CODE.source(),
                Text.meta(chat.conversationId(), PromptService.MAX_CONVERSATION), ChatService.CLAUDE_CODE.tools(),
                ChatService.CLAUDE_CODE.unnamed()).isEmpty();
    }

    /**
     * The exchange with its session id, title and model each left out when it holds U+0000; its messages stay as they
     * are (saveExchange skips an exchange whose message holds one, saying why).
     */
    private static ChatExchange withoutNulDetails(ChatExchange chat) {
        return new ChatExchange(hasNul(chat.conversationId()) ? null : chat.conversationId(),
                hasNul(chat.title()) ? null : chat.title(), chat.prompt(), chat.response(),
                hasNul(chat.model()) ? null : chat.model(), chat.at());
    }

    /** PostgreSQL text can't hold U+0000: such text is never sent to the database. */
    private static boolean hasNul(String text) {
        return text != null && text.indexOf('\0') >= 0;
    }

    /** {@code path}: the project folder, for a workspace that has none yet; null to leave it. */
    private OptionalLong saveExchange(ChatService service, ChatExchange exchange, String workspace, String path,
            Tally tally) {
        tally.exchanges++;
        String chat = chatName(exchange);
        if (hasNul(exchange)) {
            tally.skip(chat + ": a message contains a NUL character (U+0000), which can't be stored, so that "
                    + "exchange was left out");
            return OptionalLong.empty();
        }
        try {
            BackupResult result = prompts.backup(new PromptInput(workspace, null, exchange.prompt(),
                    exchange.response(), exchange.model(), service.source(), List.of(), exchange.conversationId(),
                    exchange.at(), path, PromptService.cutConversationTitle(exchange.title())), service.source());
            if (result.duplicate()) {
                tally.alreadyThere++;
            } else {
                tally.added++;
                return OptionalLong.of(result.id());
            }
        } catch (BadRequestException e) {
            tally.skip(chat + ": " + e.getMessage());
        } catch (TransientDataAccessException | DataAccessResourceFailureException e) {
            throw e; // the database, not this exchange: the import stops, and running it again finishes it
        } catch (RuntimeException | StackOverflowError e) {
            log.warn("Could not save an imported exchange; leaving it out", e);
            tally.skip(chat + ": " + NOT_SAVED);
        }
        return OptionalLong.empty();
    }

    /** The file's first line that isn't blank, without a byte-order mark; null when there is none. */
    private static String firstLine(Path file) throws IOException {
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(Files.newInputStream(file),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = lines.readLine()) != null) {
                String clean = line.startsWith("\uFEFF") ? line.substring(1) : line;
                if (!clean.isBlank()) {
                    return clean;
                }
            }
            return null;
        }
    }

    private static final class Tally {

        final AttachmentService attachments;
        final ChatGptMedia.Limits limits;
        ChatGptMedia media;
        List<String> absentParts = List.of();
        int filledIn;
        int chats;
        int exchanges;
        int added;
        int alreadyThere;
        int skipped;
        int savedByTool;
        int inProgress;
        final Set<String> services = new LinkedHashSet<>();
        final Set<String> workspaces = new LinkedHashSet<>();
        final List<String> problems = new ArrayList<>();

        Tally(AttachmentService attachments, ChatGptMedia.Limits limits) {
            this.attachments = attachments;
            this.limits = limits;
        }

        /** What keeps this download's pictures (one download per import). */
        ChatGptMedia media(ChatGptFiles files) {
            if (media == null || !media.of(files)) {
                media = new ChatGptMedia(files, attachments, limits);
                if (files.listUnreadable()) {
                    note(LIST_UNREADABLE);
                }
                if (files.parts() != null) {
                    files.parts().notes().forEach(this::note);
                    absentParts = files.parts().absent();
                }
            }
            return media;
        }

        void skip(String problem) {
            skipped++;
            note(problem);
        }

        void note(String problem) {
            if (problems.size() < MAX_PROBLEMS) {
                problems.add(problem);
            }
        }

        ChatImportResult result() {
            String service = services.isEmpty() ? null : String.join(" and ", services);
            String workspace = workspaces.isEmpty() ? null : workspaces.stream().collect(Collectors.joining(", "));
            ChatGptMedia m = media;
            ChatImportResult.Pictures pictures = new ChatImportResult.Pictures(m == null ? 0 : m.kept,
                    m == null ? 0 : m.missing, m == null ? 0 : m.voiceClips, m == null ? 0 : m.tooLarge,
                    m == null ? 0 : m.unreadable, filledIn, attachments.maxBytes(), m == null ? 0 : m.tooPacked,
                    m == null ? 0 : m.overLimit, m == null ? 0 : m.keptNew, m == null ? 0 : m.voiceClipsNew,
                    m == null ? 0 : m.notChosen,
                    m == null || m.notChosen + m.voiceClipsNotChosen == 0 ? List.of() : absentParts,
                    m == null ? 0 : m.voiceClipsNotChosen);
            return new ChatImportResult(service, workspace, chats, exchanges, added, alreadyThere, skipped,
                    List.copyOf(problems), savedByTool, inProgress, pictures);
        }
    }
}
