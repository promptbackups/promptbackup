package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.prompt.BackupResult;
import com.kvn.promptstore.prompt.PromptInput;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.workspace.WorkspaceService;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Imports a ChatGPT or Claude.ai history download: each exchange is saved like any backed-up prompt (same dedupe,
 * so importing a newer download adds only what is new; automatic tags; the original date). An exchange that can't
 * be stored is skipped and reported; it never stops the rest. Each exchange is its own transaction, so an import cut
 * short keeps what it saved and a second run finishes it.
 */
@Service
public class ChatImportService {

    static final int MAX_PROBLEMS = 5;
    private static final Logger log = LoggerFactory.getLogger(ChatImportService.class);

    private final ChatExportReader reader;
    private final PromptService prompts;

    ChatImportService(ChatExportReader reader, PromptService prompts) {
        this.reader = reader;
        this.prompts = prompts;
    }

    /** {@code workspace} null or blank: "ChatGPT" or "Claude", after where the chats came from. */
    public ChatImportResult importFile(InputStream body, String workspace) {
        String chosen = workspace == null || workspace.isBlank() ? null : workspace.strip();
        if (chosen != null && chosen.length() > WorkspaceService.MAX_NAME) {
            throw new BadRequestException("The workspace name is too long: use at most " + WorkspaceService.MAX_NAME
                    + " characters");
        }
        Path file = null;
        try {
            file = Files.createTempFile("promptbackup-chats-", ".tmp");
            try (OutputStream out = Files.newOutputStream(file)) {
                body.transferTo(out);
            }
            Tally tally = new Tally();
            reader.read(file, (service, conversation) -> save(service, conversation, chosen, tally));
            log.info("Chat import: {} chats, {} exchanges, {} added, {} already there, {} skipped", tally.chats,
                    tally.exchanges, tally.added, tally.alreadyThere, tally.skipped);
            return tally.result();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            delete(file);
        }
    }

    private void save(ChatService service, tools.jackson.databind.JsonNode conversation, String chosen, Tally tally) {
        List<ChatExchange> exchanges = service == ChatService.CHATGPT ? ChatGptExport.exchanges(conversation)
                : ClaudeExport.exchanges(conversation);
        String workspace = chosen != null ? chosen : service.label();
        tally.chats++;
        tally.services.add(service.label());
        tally.workspaces.add(workspace);
        for (ChatExchange exchange : exchanges) {
            tally.exchanges++;
            String chat = exchange.title() == null || exchange.title().isBlank() ? "An untitled chat"
                    : "Chat \"" + exchange.title() + "\"";
            if (exchange.prompt().indexOf('\0') >= 0
                    || exchange.response() != null && exchange.response().indexOf('\0') >= 0) {
                tally.skip(chat + ": a message contains a NUL character (U+0000), which can't be stored, so that "
                        + "exchange was left out");
                continue;
            }
            try {
                BackupResult result = prompts.backup(new PromptInput(workspace, null, exchange.prompt(),
                        exchange.response(), exchange.model(), service.source(), List.of(), exchange.conversationId(),
                        exchange.at(), null), service.source());
                if (result.duplicate()) {
                    tally.alreadyThere++;
                } else {
                    tally.added++;
                }
            } catch (BadRequestException e) {
                tally.skip(chat + ": " + e.getMessage());
            }
        }
    }

    private static void delete(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Could not delete the temporary import file {}: {}", file, e.getMessage());
        }
    }

    private static final class Tally {

        int chats;
        int exchanges;
        int added;
        int alreadyThere;
        int skipped;
        final Set<String> services = new LinkedHashSet<>();
        final Set<String> workspaces = new LinkedHashSet<>();
        final List<String> problems = new ArrayList<>();

        void skip(String problem) {
            skipped++;
            if (problems.size() < MAX_PROBLEMS) {
                problems.add(problem);
            }
        }

        ChatImportResult result() {
            String service = services.isEmpty() ? null : String.join(" and ", services);
            String workspace = workspaces.isEmpty() ? null : workspaces.stream().collect(Collectors.joining(", "));
            return new ChatImportResult(service, workspace, chats, exchanges, added, alreadyThere, skipped,
                    List.copyOf(problems));
        }
    }
}
