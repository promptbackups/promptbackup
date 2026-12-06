package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Importing a ChatGPT or Claude history download through the page's endpoint. */
class ChatImportApiTest extends ApiTestSupport {

    private static final MediaType ZIP = MediaType.parseMediaType("application/zip");

    /** A ChatGPT conversation of alternating user/assistant text messages on one branch. */
    private static String gpt(String id, String title, String... texts) {
        StringBuilder mapping = new StringBuilder("\"root\": {\"id\": \"root\", \"message\": null, \"parent\": null, "
                + "\"children\": [\"" + id + "-0\"]}");
        for (int i = 0; i < texts.length; i++) {
            String node = id + "-" + i;
            String parent = i == 0 ? "root" : id + "-" + (i - 1);
            String children = i + 1 < texts.length ? "[\"" + id + "-" + (i + 1) + "\"]" : "[]";
            mapping.append(", \"%s\": {\"id\": \"%s\", \"parent\": \"%s\", \"children\": %s, \"message\": {"
                    .formatted(node, node, parent, children)
                    + "\"author\": {\"role\": \"" + (i % 2 == 0 ? "user" : "assistant") + "\"}, "
                    + "\"create_time\": " + (1_767_225_600 + i * 10) + ".5, "
                    + "\"content\": {\"content_type\": \"text\", \"parts\": [" + quote(texts[i]) + "]}, "
                    + "\"metadata\": {\"model_slug\": \"gpt-4o\"}}}");
        }
        return "{\"id\": \"" + id + "\", \"title\": \"" + title + "\", \"current_node\": \"" + id + "-"
                + (texts.length - 1) + "\", \"mapping\": {" + mapping + "}}";
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\u0000", "\\u0000")
                + "\"";
    }

    private static byte[] zip(Map<String, String> entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (var e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private MvcTestResult upload(String workspace, MediaType type, byte[] body) {
        var request = mvc.post().uri("/api/import/chats").contentType(type).content(body);
        return (workspace == null ? request : request.param("workspace", workspace)).exchange();
    }

    private static byte[] chatGptDownload() throws IOException {
        return zip(Map.of("conversations.json", "[" + gpt("c1", "Kafka retries", "How do I retry?", "Use a retry topic.",
                "And dead letters?", "Add a DLQ.") + "," + gpt("c2", "Budget", "Plan a budget", "Here is one.") + "]",
                "chat.html", "<html></html>"));
    }

    @Test
    void importsAChatGptDownloadOnce() throws IOException {
        MvcTestResult first = upload(null, ZIP, chatGptDownload());

        assertThat(first).hasStatusOk();
        assertThat((String) read(first, "$.service")).isEqualTo("ChatGPT");
        assertThat((String) read(first, "$.workspace")).isEqualTo("ChatGPT");
        assertThat(readLong(first, "$.chats")).isEqualTo(2);
        assertThat(readLong(first, "$.exchanges")).isEqualTo(3);
        assertThat(readLong(first, "$.added")).isEqualTo(3);
        assertThat(readLong(first, "$.alreadyThere")).isZero();

        List<Map<String, Object>> rows = jdbc.sql("""
                select p.prompt, p.response, p.model, p.source, p.conversation_id, p.created_at
                from prompt_entry p join workspace w on w.id = p.workspace_id
                where w.name = 'ChatGPT' order by p.created_at, p.id""").query().listOfRows();
        assertThat(rows).extracting(r -> r.get("prompt"))
                .containsExactly("How do I retry?", "Plan a budget", "And dead letters?");
        assertThat(rows.getFirst()).containsEntry("response", "Use a retry topic.").containsEntry("model", "gpt-4o")
                .containsEntry("source", "chatgpt-export").containsEntry("conversation_id", "c1");
        assertThat(((java.sql.Timestamp) rows.getFirst().get("created_at")).toInstant())
                .isEqualTo(Instant.parse("2026-01-01T00:00:00.500Z"));

        MvcTestResult again = upload(null, ZIP, chatGptDownload());
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(3);
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(3);
    }

    /** Each conversation of the workspace and the title its chats carry. */
    private Map<String, String> titles(String workspace) {
        Map<String, String> titles = new java.util.TreeMap<>();
        for (Map<String, Object> row : jdbc.sql("""
                select distinct p.conversation_id, p.conversation_title
                from prompt_entry p join workspace w on w.id = p.workspace_id where w.name = ?""")
                .param(workspace).query().listOfRows()) {
            titles.put((String) row.get("conversation_id"), (String) row.get("conversation_title"));
        }
        return titles;
    }

    @Test
    void conversationsKeepTheirTitlesAndAnImportAgainFillsMissingOnesButNeverARename() throws IOException {
        upload(null, ZIP, chatGptDownload());
        assertThat(titles("ChatGPT")).containsEntry("c1", "Kafka retries").containsEntry("c2", "Budget");

        jdbc.sql("update prompt_entry set conversation_title = null").update(); // imported before titles were kept
        long budget = jdbc.sql("select id from prompt_entry where conversation_id = 'c2'").query(Long.class).single();
        assertThat(putJson("/api/prompts/" + budget + "/conversation-title", Map.of("title", "Household budget")))
                .hasStatusOk();
        MvcTestResult again = upload(null, ZIP, chatGptDownload());
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(3);
        assertThat(titles("ChatGPT")).containsEntry("c1", "Kafka retries").containsEntry("c2", "Household budget");
        assertThat(jdbc.sql("select count(distinct conversation_title) from prompt_entry where conversation_id = 'c1'")
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void aLongTitleIsCutNotRefused() throws IOException {
        String title = "t".repeat(240) + "\uD83D\uDE00";
        MvcTestResult result = upload(null, ZIP, zip(Map.of("conversations.json", "[" + gpt("c9", title, "Q?", "A.")
                + "]")));

        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(titles("ChatGPT").get("c9")).isEqualTo("t".repeat(
                com.kvn.promptstore.prompt.PromptService.MAX_CONVERSATION_TITLE));
    }

    @Test
    void claudeConversationsKeepTheirNames() {
        String claude = """
                [{"uuid": "k7", "name": "Essay plan", "created_at": "2026-02-01T09:00:00Z", "chat_messages": [
                  {"uuid": "m1", "sender": "human", "created_at": "2026-02-01T09:00:01Z",
                   "content": [{"type": "text", "text": "Outline an essay on tides"}]},
                  {"uuid": "m2", "sender": "assistant", "created_at": "2026-02-01T09:00:09Z",
                   "content": [{"type": "text", "text": "1. Intro"}]}]}]""";

        assertThat(upload("Research", MediaType.APPLICATION_JSON, claude.getBytes(StandardCharsets.UTF_8)))
                .hasStatusOk();
        assertThat(titles("Research")).containsEntry("k7", "Essay plan");
    }

    @Test
    void importsClaudeIntoTheChosenWorkspace() {
        String claude = """
                [{"uuid": "k1", "name": "Essay", "created_at": "2026-02-01T09:00:00Z", "chat_messages": [
                  {"uuid": "m1", "sender": "human", "created_at": "2026-02-01T09:00:01Z",
                   "content": [{"type": "text", "text": "Outline an essay"}]},
                  {"uuid": "m2", "sender": "assistant", "created_at": "2026-02-01T09:00:09Z",
                   "content": [{"type": "text", "text": "1. Intro"}]}]}]""";

        MvcTestResult result = upload(" Research ", MediaType.APPLICATION_JSON,
                claude.getBytes(StandardCharsets.UTF_8));

        assertThat(result).hasStatusOk();
        assertThat((String) read(result, "$.service")).isEqualTo("Claude");
        assertThat((String) read(result, "$.workspace")).isEqualTo("Research");
        assertThat(jdbc.sql("select p.source from prompt_entry p join workspace w on w.id = p.workspace_id "
                + "where w.name = 'Research'").query(String.class).list()).containsExactly("claude-export");
    }

    @Test
    void oneUnstorableExchangeIsSkippedAndNamed() throws IOException {
        byte[] file = zip(Map.of("conversations.json", "[" + gpt("c1", "Binary paste", "has a \u0000 in it", "ok",
                "fine question", "fine answer") + "]"));

        MvcTestResult result = upload(null, ZIP, file);

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(readLong(result, "$.skipped")).isEqualTo(1);
        assertThat((String) read(result, "$.problems[0]")).contains("\"Binary paste\"").contains("NUL character");
    }

    @Test
    void aBrokenEmojiDoesNotStopTheImport() throws IOException {
        String broken = "[" + gpt("c1", "Emoji", "half an emoji \\ud83d here", "ok", "next question", "next answer")
                .replace("half an emoji \\\\ud83d here", "half an emoji \\ud83d here") + "]";
        MvcTestResult result = upload(null, ZIP, zip(Map.of("conversations.json", broken)));

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.added") + readLong(result, "$.skipped")).isEqualTo(2);
        assertThat(readLong(result, "$.added")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void explainsWhatToChooseInstead() {
        assertThat(upload(null, ZIP, new byte[0])).hasStatus(400).bodyJson().extractingPath("$.detail").asString()
                .contains("The file is empty");
        assertThat(upload(null, MediaType.APPLICATION_JSON,
                "{\"format\": \"promptbackup\", \"prompts\": []}".getBytes(StandardCharsets.UTF_8)))
                .hasStatus(400).bodyJson().extractingPath("$.detail").asString()
                .contains("isn't a ChatGPT or Claude history download");
        assertThat(upload("w".repeat(256), ZIP, new byte[] {1})).hasStatus(400).bodyJson()
                .extractingPath("$.detail").asString().contains("workspace name is too long");
    }
}
