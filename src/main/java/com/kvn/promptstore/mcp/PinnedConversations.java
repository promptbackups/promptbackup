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
import com.kvn.promptstore.prompt.AiPinsChanged;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.web.BadRequestException;
import com.kvn.promptstore.web.NotFoundException;

/**
 * Every conversation the user pinned for AI tools is an MCP resource on both endpoints (/mcp and /sse), which AI tools
 * list to bring it into a new session in one pick (Claude Code: type @; VS Code: Add Context, MCP Resources). Its uri
 * names its first chat and its name ({@code promptbackup://conversations/12/cache-expiry-design}); reading it gives the
 * conversation as get_conversation does (its first part, with the marks), and Read by AI tools lists that read as one
 * of that tool's. The list follows a pin, an unpin or a conversation's hiding as soon as it is saved, and anything else
 * (a rename, a delete, a workspace hidden, a restore) within {@value #SYNC_SECONDS} seconds. One no longer pinned, or
 * hidden from AI tools, can't be read: MCP's "Resource not found", whatever the reason.
 */
@Component
class PinnedConversations implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(PinnedConversations.class);
    static final String SCHEME = "promptbackup://conversations/";
    static final String MIME = "application/json";
    static final int SYNC_SECONDS = 30;
    /** The longest name in a uri: its first words. */
    static final int SLUG_MOST = 60;
    private static final Pattern URI = Pattern.compile(Pattern.quote(SCHEME) + "(\\d{1,18})(?:/[a-z0-9-]*)?");

    private final PromptService prompts;
    private final PromptBackupTools tools;
    private final McpStatelessSyncServer streamable;
    private final McpSyncServer sse;
    private final DatabaseStatus status;

    PinnedConversations(PromptService prompts, PromptBackupTools tools, McpStatelessSyncServer streamable,
            McpSyncServer sse, DatabaseStatus status) {
        this.prompts = prompts;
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

    /** Makes both servers list exactly the pinned conversations AI tools may read. */
    synchronized void sync() {
        List<PromptService.Pinned> pinned;
        try {
            pinned = prompts.pinnedConversations();
        } catch (DataAccessException e) {
            log.warn("The conversations pinned for AI tools are not listed yet, will retry: {}",
                    e.getMostSpecificCause().getMessage());
            return;
        }
        Map<String, McpSchema.Resource> wanted = new LinkedHashMap<>();
        pinned.forEach(p -> {
            McpSchema.Resource resource = resource(p);
            wanted.put(resource.uri(), resource);
        });
        reconcile(streamable::listResources, streamable::removeResource,
                r -> streamable.addResource(new McpStatelessServerFeatures.SyncResourceSpecification(r,
                        (context, request) -> read(request.uri(), context))), wanted);
        reconcile(sse::listResources, sse::removeResource,
                r -> sse.addResource(new McpServerFeatures.SyncResourceSpecification(r,
                        (exchange, request) -> read(request.uri(), exchange.transportContext()))), wanted);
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
        String slug = slug(p.name());
        return McpSchema.Resource.builder(SCHEME + p.id() + (slug.isEmpty() ? "" : "/" + slug), p.name())
                .title(p.name()).description("Pinned in PromptBackup: " + p.questions()
                        + (p.questions() == 1 ? " question" : " questions") + " in the workspace " + p.workspace())
                .mimeType(MIME).build();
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
     * The conversation as get_conversation gives it, when it is still pinned: that tool finds no chat hidden from AI
     * tools (with its conversation or its workspace), nor one deleted meanwhile, and says so as of a missing one.
     */
    private McpSchema.ReadResourceResult read(String uri, McpTransportContext context) {
        Matcher m = URI.matcher(uri == null ? "" : uri);
        if (!m.matches()) {
            throw gone(uri);
        }
        long id = Long.parseLong(m.group(1));
        if (!prompts.pinnedForAi(id)) {
            throw gone(uri);
        }
        String conversation;
        try {
            conversation = tools.getConversation(id, null, null, context);
        } catch (NotFoundException | BadRequestException hiddenOrDeleted) {
            throw gone(uri);
        }
        return McpSchema.ReadResourceResult.builder(List.of(
                McpSchema.TextResourceContents.builder(uri, conversation).mimeType(MIME).build())).build();
    }

    /** What MCP says of a resource it doesn't list: so one listed a moment too long gets the very same words. */
    private static McpError gone(String uri) {
        return McpError.RESOURCE_NOT_FOUND.apply(String.valueOf(uri));
    }
}
