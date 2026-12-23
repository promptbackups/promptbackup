package com.kvn.promptstore.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import com.kvn.promptstore.database.DatabaseStatus;
import com.kvn.promptstore.note.NoteService;
import com.kvn.promptstore.prompt.AiPinsChanged;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.NotFoundException;

/**
 * Every conversation and note the user pinned for AI tools is an MCP resource on both endpoints (/mcp and /sse), which
 * AI tools list to bring it into a new session in one pick (Claude Code: type @; VS Code: Add Context, MCP
 * Resources). Its uri names it and its name ({@code promptbackup://conversations/12/cache-expiry-design},
 * {@code promptbackup://notes/7/project-brief}); reading it gives it as get_conversation or get_note does (a
 * conversation's first part, with the marks), and Read by AI tools lists that read as one of that tool's. The list
 * follows a pin, an unpin or a conversation's hiding as soon as it is saved, and anything else (a rename, a delete, a
 * workspace hidden, a restore) within {@value #SYNC_SECONDS} seconds. One no longer pinned, or hidden from AI tools,
 * can't be read: MCP's "Resource not found", whatever the reason.
 */
@org.springframework.context.annotation.Profile("!cloud")
@Component
class PinnedResources implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(PinnedResources.class);
    static final String CONVERSATIONS = "promptbackup://conversations/";
    static final String NOTES = "promptbackup://notes/";
    static final String MIME = "application/json";
    static final int SYNC_SECONDS = 30;
    /** The longest name in a uri: its first words. */
    static final int SLUG_MOST = 60;
    private static final Pattern URI =
            Pattern.compile("promptbackup://(conversations|notes)/(\\d{1,18})(?:/[a-z0-9-]*)?");

    private final PromptService prompts;
    private final NoteService notes;
    private final PromptBackupTools tools;
    private final McpStatelessSyncServer streamable;
    private final McpSyncServer sse;
    private final DatabaseStatus status;

    PinnedResources(PromptService prompts, NoteService notes, PromptBackupTools tools,
            McpStatelessSyncServer streamable, McpSyncServer sse, DatabaseStatus status) {
        this.prompts = prompts;
        this.notes = notes;
        this.tools = tools;
        this.streamable = streamable;
        this.sse = sse;
        this.status = status;
    }

    @TransactionalEventListener(fallbackExecution = true)
    void onChange(AiPinsChanged event) {
        sync();
    }

    /** After every bean is made and the migrations ran, before the web server takes requests. */
    @Override
    public void afterSingletonsInstantiated() {
        if (status.ready()) {
            sync();
        }
    }

    /** What changed behind a pin's back: renames, deletes, workspaces hidden, restores (and a late database). */
    @Scheduled(initialDelayString = "${promptstore.pins.mcp-sync-ms:30000}",
            fixedDelayString = "${promptstore.pins.mcp-sync-ms:30000}")
    void syncNow() {
        if (status.ready()) {
            sync();
        }
    }

    /** Makes both servers list exactly the pinned conversations and notes AI tools may read (in an order of theirs). */
    synchronized void sync() {
        Map<String, McpSchema.Resource> wanted = new LinkedHashMap<>();
        try {
            prompts.pinnedConversations().forEach(p -> add(wanted, resource(p)));
            notes.pinnedNotes().forEach(n -> add(wanted, resource(n)));
        } catch (DataAccessException e) {
            log.warn("The conversations and notes pinned for AI tools are not listed yet, will retry: {}",
                    e.getMostSpecificCause().getMessage());
            return;
        }
        reconcile(streamable::listResources, streamable::removeResource,
                r -> streamable.addResource(new McpStatelessServerFeatures.SyncResourceSpecification(r,
                        (context, request) -> read(request.uri(), context))), wanted);
        reconcile(sse::listResources, sse::removeResource,
                r -> sse.addResource(new McpServerFeatures.SyncResourceSpecification(r,
                        (exchange, request) -> read(request.uri(), exchange.transportContext()))), wanted);
    }

    private static void add(Map<String, McpSchema.Resource> wanted, McpSchema.Resource resource) {
        wanted.put(resource.uri(), resource);
    }

    private static void reconcile(Supplier<List<McpSchema.Resource>> current, Consumer<String> remove,
            Consumer<McpSchema.Resource> add, Map<String, McpSchema.Resource> wanted) {
        Map<String, McpSchema.Resource> have = new HashMap<>();
        current.get().forEach(r -> have.put(r.uri(), r));
        have.forEach((uri, resource) -> {
            if (!resource.equals(wanted.get(uri))) {
                remove.accept(uri);
            }
        });
        wanted.forEach((uri, resource) -> {
            if (!resource.equals(have.get(uri))) {
                add.accept(resource);
            }
        });
    }

    static McpSchema.Resource resource(PromptService.Pinned p) {
        return resource(CONVERSATIONS, p.id(), p.name(), "Pinned in PromptBackup: " + p.questions()
                + (p.questions() == 1 ? " question" : " questions") + " in the workspace " + p.workspace());
    }

    static McpSchema.Resource resource(NoteService.PinnedNote n) {
        return resource(NOTES, n.id(), n.name(), "Pinned in PromptBackup: a note in the notebook " + n.notebook()
                + " of the workspace " + n.workspace());
    }

    private static McpSchema.Resource resource(String kind, long id, String name, String description) {
        String slug = slug(name);
        return McpSchema.Resource.builder(kind + id + (slug.isEmpty() ? "" : "/" + slug), name).title(name)
                .description(description).mimeType(MIME).build();
    }

    /** A name's first words as a uri may hold them: lower case letters and digits, joined by dashes. */
    static String slug(String name) {
        String plain = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT);
        String slug = plain.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (slug.length() > SLUG_MOST) {
            int cut = slug.lastIndexOf('-', SLUG_MOST);
            slug = slug.substring(0, cut > 0 ? cut : SLUG_MOST);
        }
        return slug;
    }

    /**
     * The conversation or note as get_conversation or get_note gives it, when it is still pinned: those tools find
     * nothing hidden from AI tools (a conversation, or a workspace), nor one deleted meanwhile, and say so as of a
     * missing one.
     */
    private McpSchema.ReadResourceResult read(String uri, McpTransportContext context) {
        Matcher m = URI.matcher(uri == null ? "" : uri);
        if (!m.matches()) {
            throw gone(uri);
        }
        boolean note = m.group(1).equals("notes");
        long id = Long.parseLong(m.group(2));
        if (!(note ? notes.pinnedForAi(id) : prompts.pinnedForAi(id))) {
            throw gone(uri);
        }
        String text;
        try {
            text = note ? tools.getNote(id, context) : tools.getConversation(id, null, null, context);
        } catch (NotFoundException | BadRequestException hiddenOrDeleted) {
            throw gone(uri);
        }
        return McpSchema.ReadResourceResult.builder(List.of(
                McpSchema.TextResourceContents.builder(uri, text).mimeType(MIME).build())).build();
    }

    /** What MCP says of a resource it doesn't list: so one listed a moment too long gets the very same words. */
    private static McpError gone(String uri) {
        return McpError.RESOURCE_NOT_FOUND.apply(String.valueOf(uri));
    }
}
