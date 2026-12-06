package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Conversation titles: the name a conversation has in the AI tool it came from, kept with each of its chats, shown
 * with them, and renamed for the whole conversation at once. Only chats saved with a conversation have one.
 */
class ConversationTitleApiTest extends ApiTestSupport {

    private long backup(String workspace, String prompt, String conversationId, String title) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", "answer to " + prompt);
        body.put("source", "chatgpt-web");
        body.put("conversationId", conversationId);
        body.put("conversationTitle", title);
        return readLong(postJson("/api/prompts", body), "$.id");
    }

    private MvcTestResult rename(long id, String title) {
        Map<String, Object> body = new HashMap<>();
        body.put("title", title);
        return putJson("/api/prompts/" + id + "/conversation-title", body);
    }

    private String titleOf(long id) {
        return (String) value(get("/api/prompts/{id}", id), "$.conversationTitle");
    }

    @Test
    void aChatKeepsItsConversationsTitleAndShowsItInTheListAndWhenOpened() {
        long first = backup("alpha", "How do I retry a Kafka consumer?", "c1", "  Kafka retry strategies  ");
        backup("alpha", "And with a delay?", "c1", "Kafka retry strategies");
        long alone = backup("alpha", "A question on its own", null, "Not kept without a conversation");

        assertThat(titleOf(first)).isEqualTo("Kafka retry strategies");
        assertThat(titleOf(alone)).isNull();
        var found = get("/api/prompts/search?q={q}", "retry Kafka consumer");
        assertThat((String) read(found, "$.items[0].conversationTitle")).isEqualTo("Kafka retry strategies");
        assertThat(list(get("/api/prompts/search"), "$.items[*].conversationTitle")).contains("Kafka retry strategies");
    }

    @Test
    void renamingAChatRenamesItsWholeConversationInThatWorkspaceOnlyAndIsNoEdit() {
        long first = backup("alpha", "How do I retry a Kafka consumer?", "c1", "Kafka retry strategies");
        long second = backup("alpha", "And with a delay?", "c1", null);
        long elsewhere = backup("beta", "Same id, another workspace", "c1", "Kafka retry strategies");
        long other = backup("alpha", "Another conversation", "c2", "Budget");
        String updated = read(get("/api/prompts/{id}", first), "$.updatedAt");

        var renamed = rename(second, "  My Kafka notes ");
        assertThat(renamed).hasStatusOk();
        assertThat((String) read(renamed, "$.title")).isEqualTo("My Kafka notes");
        assertThat(readLong(renamed, "$.chats")).isEqualTo(2);
        assertThat(titleOf(first)).isEqualTo("My Kafka notes");
        assertThat(titleOf(second)).isEqualTo("My Kafka notes");
        assertThat(titleOf(elsewhere)).isEqualTo("Kafka retry strategies");
        assertThat(titleOf(other)).isEqualTo("Budget");
        assertThat((String) read(get("/api/prompts/{id}", first), "$.updatedAt")).isEqualTo(updated);
    }

    @Test
    void aBlankNameRemovesTheTitle() {
        long first = backup("alpha", "How do I retry?", "c1", "Kafka retry strategies");

        var cleared = rename(first, "   ");
        assertThat(cleared).hasStatusOk();
        assertThat(value(cleared, "$.title")).isNull();
        assertThat(titleOf(first)).isNull();
    }

    @Test
    void aNameIsAtMost200CharactersAndOnlyAConversationHasOne() {
        long first = backup("alpha", "How do I retry?", "c1", null);
        long alone = backup("alpha", "On its own", null, null);

        var tooLong = rename(first, "x".repeat(PromptService.MAX_CONVERSATION_TITLE + 1));
        assertThat(tooLong).hasStatus(400);
        assertThat((String) read(tooLong, "$.detail")).contains("200");
        assertThat(rename(first, "x".repeat(PromptService.MAX_CONVERSATION_TITLE))).hasStatusOk();
        // counted as people see characters: an emoji is one, not two
        assertThat(rename(first, "x".repeat(PromptService.MAX_CONVERSATION_TITLE - 1) + "\uD83D\uDE00")).hasStatusOk();
        var single = rename(alone, "A name");
        assertThat(single).hasStatus(400);
        assertThat((String) read(single, "$.detail")).contains("conversation");
        assertThat(rename(999_999, "A name")).hasStatus(404);
        Map<String, Object> body = new HashMap<>(Map.of("workspace", "alpha", "prompt", "Q", "response", "A",
                "conversationId", "c9", "conversationTitle", "y".repeat(PromptService.MAX_CONVERSATION_TITLE + 1)));
        assertThat(postJson("/api/prompts", body)).hasStatus(400);
    }

    @Test
    void aConversationHasOneNameWhicheverOfItsChatsBringsIt() {
        // an AI tool that sends the name with one message only
        long first = backup("alpha", "How do I retry?", "c1", null);
        long second = backup("alpha", "And with a delay?", "c1", "Kafka retry strategies");
        long third = backup("alpha", "Show the dead-letter part", "c1", null);

        assertThat(titleOf(first)).isEqualTo("Kafka retry strategies"); // a name given later reaches earlier chats
        assertThat(titleOf(second)).isEqualTo("Kafka retry strategies");
        assertThat(titleOf(third)).isEqualTo("Kafka retry strategies"); // a later chat takes the conversation's
        // the chats saved after a rename take the name someone chose
        assertThat(rename(first, "My Kafka notes")).hasStatusOk();
        long fourth = backup("alpha", "How many retries?", "c1", null);
        assertThat(titleOf(fourth)).isEqualTo("My Kafka notes");
        // a new name from the AI tool stays with its chat (the rename stays with the others); the next chat takes it
        long fifth = backup("alpha", "Renamed in ChatGPT since", "c1", "Kafka, renamed in ChatGPT");
        assertThat(titleOf(fifth)).isEqualTo("Kafka, renamed in ChatGPT");
        assertThat(titleOf(first)).isEqualTo("My Kafka notes");
        assertThat(titleOf(backup("alpha", "And then?", "c1", null))).isEqualTo("Kafka, renamed in ChatGPT");
        // the same conversation id in another workspace is another conversation
        assertThat(titleOf(backup("beta", "Same id elsewhere", "c1", null))).isNull();
    }

    @Test
    void recentlyDeletedAndBackupsKeepTheTitle() throws Exception {
        long first = backup("alpha", "How do I retry?", "c1", "Kafka retry strategies");

        assertThat(mvc.delete().uri("/api/prompts/{id}", first).exchange()).hasStatus(204);
        var restored = postJson("/api/trash/restore", Map.of("ids", List.of(first)));
        long back = readLong(restored, "$.restored[0].id");
        assertThat(titleOf(back)).isEqualTo("Kafka retry strategies");

        byte[] gz = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();
        jdbc.sql("TRUNCATE workspace CASCADE").update();
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange()).hasStatusOk();
        long again = jdbc.sql("select id from prompt_entry where conversation_id = 'c1'").query(Long.class).single();
        assertThat(titleOf(again)).isEqualTo("Kafka retry strategies");
    }
}
