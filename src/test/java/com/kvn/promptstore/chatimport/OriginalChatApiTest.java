package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * What the page needs to lead back to the original chat (PBACKUP-8): an imported chat keeps the service's own id of
 * its conversation and says which import it came from, in the open chat and in the conversation read on one page; a
 * Claude Code session's workspace knows its project folder. The page builds the link or the command from these alone.
 */
class OriginalChatApiTest extends ApiTestSupport {

    private static final String GPT_ID = "6759a2c4-1f30-800c-9a3e-2b7f0c1d4e5a";
    private static final String CLAUDE_ID = "3f2b8c1e-7a4d-4e9b-b6c2-9d0e1f2a3b4c";
    private static final String SESSION_ID = "0b6e4f3a-2c1d-4e5f-8a9b-7c6d5e4f3a2b";
    private static final String CWD = "C:\\work\\shop-api";

    private MvcTestResult upload(MediaType type, byte[] body) {
        return mvc.post().uri("/api/import/chats").contentType(type).content(body).exchange();
    }

    private static byte[] zip(String name, String text) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(text.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    /** The chats of a source, oldest first. */
    private List<Long> chats(String source) {
        return jdbc.sql("select id from prompt_entry where source = ? order by created_at, id").param(source)
                .query(Long.class).list();
    }

    /** The open chat and the conversation read on one page both say where it came from, with the service's id. */
    private void leadsBack(long id, String source, String conversationId) {
        MvcTestResult chat = get("/api/prompts/" + id);
        assertThat((String) read(chat, "$.source")).isEqualTo(source);
        assertThat((String) read(chat, "$.conversationId")).isEqualTo(conversationId);
        MvcTestResult part = get("/api/prompts/" + id + "/conversation?from=1");
        assertThat((String) read(part, "$.kind")).isEqualTo("conversation");
        assertThat((String) read(part, "$.source")).isEqualTo(source);
        assertThat((String) read(part, "$.conversationId")).isEqualTo(conversationId);
    }

    @Test
    void aChatGptConversationKeepsItsIdForTheLinkBack() throws IOException {
        String conversation = """
                [{"id": "%1$s", "conversation_id": "%1$s", "title": "Kafka retries", "current_node": "n1",
                  "mapping": {
                    "root": {"id": "root", "message": null, "parent": null, "children": ["n0"]},
                    "n0": {"id": "n0", "parent": "root", "children": ["n1"], "message": {"author": {"role": "user"},
                      "create_time": 1767225600.5, "content": {"content_type": "text", "parts": ["How do I retry?"]}}},
                    "n1": {"id": "n1", "parent": "n0", "children": [], "message": {"author": {"role": "assistant"},
                      "create_time": 1767225610.5, "content": {"content_type": "text", "parts": ["Use a retry topic."]},
                      "metadata": {"model_slug": "gpt-4o"}}}}}]""".formatted(GPT_ID);

        assertThat(upload(MediaType.parseMediaType("application/zip"), zip("conversations.json", conversation)))
                .hasStatusOk();

        assertThat(chats("chatgpt-export")).hasSize(1);
        leadsBack(chats("chatgpt-export").getFirst(), "chatgpt-export", GPT_ID);
    }

    @Test
    void aClaudeConversationKeepsItsIdForTheLinkBack() {
        String claude = """
                [{"uuid": "%s", "name": "Essay plan", "created_at": "2026-02-01T09:00:00Z", "chat_messages": [
                  {"uuid": "m1", "sender": "human", "created_at": "2026-02-01T09:00:01Z",
                   "content": [{"type": "text", "text": "Outline an essay on tides"}]},
                  {"uuid": "m2", "sender": "assistant", "created_at": "2026-02-01T09:00:09Z",
                   "content": [{"type": "text", "text": "1. Intro"}]}]}]""".formatted(CLAUDE_ID);

        assertThat(upload(MediaType.APPLICATION_JSON, claude.getBytes(StandardCharsets.UTF_8))).hasStatusOk();

        assertThat(chats("claude-export")).hasSize(1);
        leadsBack(chats("claude-export").getFirst(), "claude-export", CLAUDE_ID);
    }

    @Test
    void aClaudeCodeSessionKeepsItsIdAndItsWorkspaceTheProjectFolder() {
        String line = "{\"parentUuid\":null,\"isSidechain\":false,\"userType\":\"external\",\"cwd\":\""
                + CWD.replace("\\", "\\\\") + "\",\"sessionId\":\"" + SESSION_ID + "\",\"version\":\"2.1.0\"";
        String session = String.join("\n",
                line + ",\"type\":\"user\",\"uuid\":\"u1\",\"timestamp\":\"2026-03-01T09:00:00Z\","
                        + "\"message\":{\"role\":\"user\",\"content\":\"Why does checkout fail?\"}}",
                line + ",\"type\":\"assistant\",\"uuid\":\"u2\",\"timestamp\":\"2026-03-01T09:00:05Z\","
                        + "\"message\":{\"id\":\"m\",\"role\":\"assistant\",\"model\":\"claude-opus-5-5\","
                        + "\"content\":[{\"type\":\"text\",\"text\":\"The cart id is null.\"}]}}",
                line + ",\"type\":\"system\",\"uuid\":\"u3\",\"timestamp\":\"2026-03-01T09:00:06Z\","
                        + "\"subtype\":\"turn_duration\",\"durationMs\":900}");

        assertThat(upload(MediaType.parseMediaType("application/x-ndjson"), session.getBytes(StandardCharsets.UTF_8)))
                .hasStatusOk();

        assertThat(chats("claude-code-import")).hasSize(1);
        long id = chats("claude-code-import").getFirst();
        leadsBack(id, "claude-code-import", SESSION_ID);
        String workspace = read(get("/api/prompts/" + id), "$.workspace");
        List<Object> paths = list(get("/api/workspaces"), "$[?(@.name == '" + workspace + "')].path");
        assertThat(paths).containsExactly(CWD);
    }

    @Test
    void aChatSavedByAnAiToolSaysSoWhateverItsConversationIdLooksLike() {
        assertThat(postJson("/api/prompts", java.util.Map.of("workspace", "shop-api", "prompt", "Hi", "response",
                "Hello", "source", "claude-code-mcp", "conversationId", SESSION_ID))).hasStatus(201);

        long id = chats("claude-code-mcp").getFirst();
        leadsBack(id, "claude-code-mcp", SESSION_ID); // the page offers nothing for this source
    }
}
