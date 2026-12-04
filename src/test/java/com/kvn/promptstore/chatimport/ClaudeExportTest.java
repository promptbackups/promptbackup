package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ClaudeExportTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode conversation(String messages) {
        return JSON.readTree("""
                {"uuid": "c-1", "name": "Budget plan", "created_at": "2026-01-15T10:30:00.000Z",
                 "updated_at": "2026-01-15T11:00:00.000Z", "account": {"uuid": "acc"},
                 "chat_messages": [%s]}""".formatted(messages));
    }

    private static String msg(String uuid, String sender, String at, String text) {
        return """
                {"uuid": "%s", "sender": "%s", "created_at": "%s", "text": %s,
                 "content": [{"type": "text", "text": %s}], "attachments": [], "files": []}"""
                .formatted(uuid, sender, at, JSON.writeValueAsString(text), JSON.writeValueAsString(text));
    }

    @Test
    void recognisesAClaudeConversation() {
        assertThat(ClaudeExport.matches(conversation(""))).isTrue();
        assertThat(ClaudeExport.matches(JSON.readTree("{\"mapping\": {}}"))).isFalse();
    }

    @Test
    void pairsHumanAndAssistant() {
        List<ChatExchange> exchanges = ClaudeExport.exchanges(conversation(String.join(",",
                msg("m1", "human", "2026-01-15T10:30:01.500Z", "Plan a budget"),
                msg("m2", "assistant", "2026-01-15T10:30:09.000Z", "Here is a plan."),
                msg("m3", "human", "2026-01-15T10:31:00.000Z", "Shorter please"),
                msg("m4", "assistant", "2026-01-15T10:31:05.000Z", "Short plan."))));

        assertThat(exchanges).extracting(ChatExchange::prompt, ChatExchange::response)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Plan a budget", "Here is a plan."),
                        org.assertj.core.groups.Tuple.tuple("Shorter please", "Short plan."));
        assertThat(exchanges.getFirst()).satisfies(e -> {
            assertThat(e.at()).isEqualTo(Instant.parse("2026-01-15T10:30:01.500Z"));
            assertThat(e.conversationId()).isEqualTo("c-1");
            assertThat(e.title()).isEqualTo("Budget plan");
            assertThat(e.model()).isNull();
        });
    }

    @Test
    void usesTextBlocksOnly() {
        JsonNode c = conversation("""
                {"uuid": "m1", "sender": "human", "created_at": "2026-01-15T10:30:00Z", "text": "fallback question",
                 "content": [], "attachments": [], "files": []},
                {"uuid": "m2", "sender": "assistant", "created_at": "2026-01-15T10:30:05Z", "text": "",
                 "content": [{"type": "thinking", "thinking": "hmm"}, {"type": "text", "text": "a"},
                             {"type": "tool_use", "id": "t", "name": "web_search", "input": {"q": "x"}},
                             {"type": "tool_result", "name": "web_search", "content": [{"type": "text", "text": "r"}]},
                             {"type": "text", "text": "b"}]}""");

        assertThat(ClaudeExport.exchanges(c)).singleElement().satisfies(e -> {
            assertThat(e.prompt()).isEqualTo("fallback question");
            assertThat(e.response()).isEqualTo("a\n\nb");
        });
    }

    @Test
    void aHumanToolResultIsNotANewQuestion() {
        JsonNode c = conversation(String.join(",",
                msg("m1", "human", "2026-01-15T10:30:00Z", "Look it up"),
                msg("m2", "assistant", "2026-01-15T10:30:05Z", "Searching."),
                """
                {"uuid": "m3", "sender": "human", "created_at": "2026-01-15T10:30:06Z", "text": "",
                 "content": [{"type": "tool_result", "name": "web_search", "content": []}]}""",
                msg("m4", "assistant", "2026-01-15T10:30:09Z", "Found it.")));

        assertThat(ClaudeExport.exchanges(c)).singleElement().satisfies(e -> {
            assertThat(e.prompt()).isEqualTo("Look it up");
            assertThat(e.response()).isEqualTo("Searching.\n\nFound it.");
        });
    }

    @Test
    void marksFiles() {
        JsonNode c = conversation("""
                {"uuid": "m1", "sender": "human", "created_at": "2026-01-15T10:30:00Z", "text": "Read this",
                 "content": [{"type": "text", "text": "Read this"}],
                 "attachments": [{"file_name": "report.pdf", "file_size": 10, "extracted_content": "..."}],
                 "files": [{"file_name": "chart.png"}]},
                {"uuid": "m2", "sender": "human", "created_at": "2026-01-15T10:31:00Z", "text": "",
                 "content": [], "attachments": [], "files": [{"file_uuid": "f"}]}""");

        assertThat(ClaudeExport.exchanges(c)).extracting(ChatExchange::prompt).containsExactly(
                "Read this\n[file not imported: report.pdf]\n[file not imported: chart.png]",
                "[file not imported]");
    }

    @Test
    void followsTheNewestBranch() {
        String root = "00000000-0000-4000-8000-000000000000";
        JsonNode c = conversation("""
                {"uuid": "q1", "parent_message_uuid": "%1$s", "sender": "human", "created_at": "2026-01-15T10:30:00Z",
                 "content": [{"type": "text", "text": "first wording"}]},
                {"uuid": "a1", "parent_message_uuid": "q1", "sender": "assistant", "created_at": "2026-01-15T10:30:05Z",
                 "content": [{"type": "text", "text": "first answer"}]},
                {"uuid": "q2", "parent_message_uuid": "%1$s", "sender": "human", "created_at": "2026-01-15T10:32:00Z",
                 "content": [{"type": "text", "text": "edited wording"}]},
                {"uuid": "a2", "parent_message_uuid": "q2", "sender": "assistant", "created_at": "2026-01-15T10:32:05Z",
                 "content": [{"type": "text", "text": "edited answer"}]}""".formatted(root));

        assertThat(ClaudeExport.exchanges(c)).extracting(ChatExchange::prompt, ChatExchange::response)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("edited wording", "edited answer"));
    }

    @Test
    void oddShapesAreSkippedNotFatal() {
        JsonNode c = conversation(String.join(",",
                "{\"uuid\": \"x\", \"sender\": \"system\", \"text\": \"note\"}",
                "{\"sender\": \"assistant\", \"text\": \"answer before any question\"}",
                "{\"uuid\": \"m1\", \"sender\": \"human\", \"created_at\": \"not a date\", \"text\": \"q\"}",
                "42"));
        assertThat(ClaudeExport.exchanges(c)).singleElement().satisfies(e -> {
            assertThat(e.prompt()).isEqualTo("q");
            assertThat(e.at()).isEqualTo(Instant.parse("2026-01-15T10:30:00Z"));
            assertThat(e.response()).isNull();
        });
        assertThat(ClaudeExport.exchanges(JSON.readTree("{\"chat_messages\": \"no\"}"))).isEmpty();
    }
}
