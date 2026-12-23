package com.kvn.promptstore.mcp;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import com.kvn.promptstore.database.DatabaseStatus;
import com.kvn.promptstore.template.Placeholders;
import com.kvn.promptstore.template.PromptTemplate;
import com.kvn.promptstore.template.TemplateService;
import com.kvn.promptstore.template.TemplatesChanged;

/**
 * Every prompt template is an MCP prompt on both endpoints (/mcp and /sse), which AI tools show as a slash command
 * (Claude Code: /mcp__prompt-backup__security-review); its {{fields}} are the prompt's arguments. The list follows each
 * change after it is saved. It is loaded at startup before the port opens (the database is migrated by then), so an AI
 * tool that connects right away sees every template; when the database comes up later, within seconds of that. Getting
 * a prompt reads the template's current text and fills in the arguments given; a field left out keeps its placeholder.
 * Getting one is running the slash command: it counts as a use in the prompt library (on this PC), listing them does
 * not. A template's own description, when it has one, is what the slash-command menu shows: its first line, cut to 120
 * characters, as for the text (a menu shows one short line next to the name; the page shows the whole description).
 */
@org.springframework.context.annotation.Profile("!cloud")
@Component
class TemplatePrompts implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(TemplatePrompts.class);
    static final int DESCRIPTION_MAX = 120;

    private final TemplateService templates;
    private final McpStatelessSyncServer streamable;
    private final McpSyncServer sse;
    private final DatabaseStatus status;
    private volatile boolean loaded;

    TemplatePrompts(TemplateService templates, McpStatelessSyncServer streamable, McpSyncServer sse,
            DatabaseStatus status) {
        this.templates = templates;
        this.streamable = streamable;
        this.sse = sse;
        this.status = status;
    }

    @TransactionalEventListener(fallbackExecution = true)
    void onChange(TemplatesChanged event) {
        sync();
    }

    /** After every bean is made and the migrations ran, before the web server takes requests. */
    @Override
    public void afterSingletonsInstantiated() {
        if (status.ready()) {
            sync();
        }
    }

    /** When the database was down at startup: as soon as it is reachable (a check of a flag every 2 s). */
    @Scheduled(initialDelayString = "${promptstore.templates.mcp-retry-ms:2000}",
            fixedDelayString = "${promptstore.templates.mcp-retry-ms:2000}")
    void loadOnceReady() {
        if (!loaded && status.ready()) {
            sync();
        }
    }

    /** Makes both servers list exactly the templates in the database. */
    synchronized void sync() {
        List<PromptTemplate> all;
        try {
            all = templates.list();
        } catch (DataAccessException e) {
            log.warn("Library prompts are not slash commands yet, will retry: {}",
                    e.getMostSpecificCause().getMessage());
            return;
        }
        Map<String, McpSchema.Prompt> wanted = new LinkedHashMap<>();
        all.forEach(t -> wanted.put(t.command(), prompt(t)));
        reconcile(streamable::listPrompts, streamable::removePrompt,
                p -> streamable.addPrompt(new McpStatelessServerFeatures.SyncPromptSpecification(p,
                        (context, request) -> render(request))), wanted);
        reconcile(sse::listPrompts, sse::removePrompt,
                p -> sse.addPrompt(new McpServerFeatures.SyncPromptSpecification(p,
                        (exchange, request) -> render(request))), wanted);
        loaded = true;
    }

    private static void reconcile(Supplier<List<McpSchema.Prompt>> current, Consumer<String> remove,
            Consumer<McpSchema.Prompt> add, Map<String, McpSchema.Prompt> wanted) {
        Map<String, McpSchema.Prompt> have = new HashMap<>();
        current.get().forEach(p -> have.put(p.name(), p));
        have.forEach((name, prompt) -> {
            if (!prompt.equals(wanted.get(name))) {
                remove.accept(name);
            }
        });
        wanted.forEach((name, prompt) -> {
            if (!prompt.equals(have.get(name))) {
                add.accept(prompt);
            }
        });
    }

    static McpSchema.Prompt prompt(PromptTemplate t) {
        List<McpSchema.PromptArgument> arguments = t.fields().stream()
                .map(f -> new McpSchema.PromptArgument(f.id(), f.label(), "Replaces {{" + f.label() + "}}", false))
                .toList();
        return McpSchema.Prompt.builder(t.command()).title(t.name()).description(description(t))
                .arguments(arguments).build();
    }

    /** The first line of the description given in the prompt library, else of the text, shortened. */
    static String description(PromptTemplate t) {
        return description(t.description() == null || t.description().isBlank() ? t.body() : t.description());
    }

    /**
     * The first line with words, shortened to 120 characters (an emoji is one, and is never cut in two): what the
     * slash-command menu shows next to the name.
     */
    static String description(String text) {
        String line = text.lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst().orElse("");
        return line.codePointCount(0, line.length()) <= DESCRIPTION_MAX ? line
                : line.substring(0, line.offsetByCodePoints(0, DESCRIPTION_MAX - 1)).stripTrailing() + "…";
    }

    private McpSchema.GetPromptResult render(McpSchema.GetPromptRequest request) {
        PromptTemplate t = templates.findByCommand(request.name()).orElseThrow(() -> new IllegalArgumentException(
                "The prompt " + request.name() + " is no longer in the prompt library: it was renamed or deleted in "
                        + "PromptBackup"));
        Map<String, String> values = new HashMap<>();
        if (request.arguments() != null) {
            request.arguments().forEach((k, v) -> {
                if (v != null) {
                    values.put(k, v.toString());
                }
            });
        }
        McpSchema.TextContent text = McpSchema.TextContent.builder(Placeholders.fill(t.body(), values)).build();
        McpSchema.GetPromptResult result = McpSchema.GetPromptResult.builder(
                List.of(new McpSchema.PromptMessage(McpSchema.Role.USER, text))).description(description(t)).build();
        countUse(t); // last: a command that fails is not counted
        return result;
    }

    /** The slash command was run: one more use in the prompt library. A count that fails never fails the command. */
    private void countUse(PromptTemplate t) {
        try {
            templates.used(t.id());
        } catch (RuntimeException e) {
            log.debug("The use of the prompt {} was not counted: {}", t.command(), e.getMessage());
        }
    }
}
