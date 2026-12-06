package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Which AI tool a chat came from, as a filter. People ask several AI tools (Claude Code, GitHub Copilot, ChatGPT...)
 * and PromptBackup keeps them all, so "what did I ask Copilot last week" should be one pick away. The list, "select
 * all", the calendar and the filter's own choices (each tool with its number of chats) all follow it.
 */
class SourceFilterApiTest extends ApiTestSupport {

    private long chat(String workspace, String prompt, String source, String day) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", "An answer to: " + prompt);
        body.put("model", "gpt-5");
        body.put("source", source);
        body.put("capturedAt", LocalDate.parse(day).atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toInstant()
                .toString());
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private long workspaceOf(long chatId) {
        return jdbc.sql("select workspace_id from prompt_entry where id = ?").param(chatId).query(Long.class).single();
    }

    private MvcTestResult ok(String uri, Object... vars) {
        MvcTestResult result = get(uri, vars);
        assertThat(result).hasStatusOk();
        return result;
    }

    private static List<Long> ids(MvcTestResult result, String path) {
        List<Number> ids = list(result, path);
        return ids.stream().map(Number::longValue).toList();
    }

    @Test
    void theListShowsOnlyTheChatsOfThePickedTool() {
        long claude = chat("alpha", "Why is the Kafka consumer lagging?", "claude-code-mcp", "2026-11-02");
        long copilotAlpha = chat("alpha", "Kafka retry topic naming?", "copilot-mcp", "2026-11-03");
        long copilotBeta = chat("beta", "Kafka on Kubernetes?", "copilot-mcp", "2026-11-04");
        long imported = chat("beta", "Spring retry or Resilience4j?", "chatgpt-export", "2026-11-05");

        MvcTestResult copilot = ok("/api/prompts/search?source=copilot-mcp");
        assertThat(ids(copilot, "$.items[*].id")).containsExactly(copilotBeta, copilotAlpha); // newest first
        assertThat(readLong(copilot, "$.total")).isEqualTo(2);
        assertThat(list(copilot, "$.items[*].source")).containsOnly("copilot-mcp");

        // with the search text and the other filters
        assertThat(ids(ok("/api/prompts/search?source=copilot-mcp&q=kafka&workspaceId=" + workspaceOf(copilotAlpha)),
                "$.items[*].id")).containsExactly(copilotAlpha);
        assertThat(ids(ok("/api/prompts/search?source=chatgpt-export&sort=oldest"), "$.items[*].id"))
                .containsExactly(imported);
        // white space around it doesn't count; none, or an empty one, means every tool
        assertThat(ids(ok("/api/prompts/search?source={tool}", " copilot-mcp "), "$.items[*].id"))
                .containsExactly(copilotBeta, copilotAlpha);
        assertThat(ids(ok("/api/prompts/search?source="), "$.items[*].id"))
                .containsExactly(imported, copilotBeta, copilotAlpha, claude);
        // a tool that saved nothing finds nothing, and the name is the tool's own (not a part of it, any case)
        assertThat(readLong(ok("/api/prompts/search?source=cursor"), "$.total")).isZero();
        assertThat(readLong(ok("/api/prompts/search?source=copilot"), "$.total")).isZero();
        assertThat(readLong(ok("/api/prompts/search?source=COPILOT-MCP"), "$.total")).isZero();
    }

    @Test
    void selectAllAndTheCalendarFollowTheTool() {
        long first = chat("alpha", "Kafka retry topic naming?", "copilot-mcp", "2026-11-03");
        chat("alpha", "Why is the Kafka consumer lagging?", "claude-code-mcp", "2026-11-03");
        long second = chat("alpha", "Kafka on Kubernetes?", "copilot-mcp", "2026-11-20");
        chat("alpha", "Kafka on Kubernetes, again?", "claude-code-mcp", "2026-12-01");

        MvcTestResult all = ok("/api/prompts/search/ids?source=copilot-mcp&q=kafka");
        assertThat(readLong(all, "$.total")).isEqualTo(2);
        assertThat(ids(all, "$.items[*].id")).containsExactly(second, first);

        MvcTestResult november = ok("/api/prompts/calendar?month=2026-11&source=copilot-mcp");
        assertThat(readLong(november, "$.total")).isEqualTo(2);
        assertThat(list(november, "$.days[*].date")).containsExactly("2026-11-03", "2026-11-20");
        assertThat(list(november, "$.days[*].count")).containsExactly(1, 1);
        assertThat(value(november, "$.next")).isNull(); // December holds only Claude Code's chat

        assertThat(readLong(ok("/api/prompts/calendar?month=2026-11"), "$.total")).isEqualTo(3);
    }

    @Test
    void theFilterListsEveryToolWithItsChatsMostFirst() {
        long alphaChat = chat("alpha", "Kafka retry topic naming?", "copilot-mcp", "2026-11-03");
        chat("alpha", "Kafka consumer lag?", "claude-code-mcp", "2026-11-04");
        chat("alpha", "Kafka partitions?", "claude-code-mcp", "2026-11-05");
        chat("beta", "Spring retry?", "chatgpt-export", "2026-11-06");
        chat("beta", "Spring batch?", "chatgpt-export", "2026-11-07");
        chat("beta", "Spring cloud?", "manual", "2026-11-08"); // saved without naming its tool

        MvcTestResult facets = ok("/api/prompts/facets");
        // most chats first, then by name
        assertThat(list(facets, "$.sources[*].source")).containsExactly("chatgpt-export", "claude-code-mcp",
                "copilot-mcp", "manual");
        assertThat(list(facets, "$.sources[*].count")).containsExactly(2, 2, 1, 1);

        MvcTestResult alpha = ok("/api/prompts/facets?workspaceId=" + workspaceOf(alphaChat));
        assertThat(list(alpha, "$.sources[*].source")).containsExactly("claude-code-mcp", "copilot-mcp");
        assertThat(list(alpha, "$.sources[*].count")).containsExactly(2, 1);

        // notes are not filtered by tool
        assertThat(list(ok("/api/notes/facets"), "$.sources")).isEmpty();
    }
}
