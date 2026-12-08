package com.kvn.promptstore.tagging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/** Manage tags: every tag with how many chats and notes have it; renamed (or merged) and deleted everywhere. */
class TagManagerApiTest extends ApiTestSupport {

    private long chat(String prompt, List<String> tags) {
        Map<String, Object> body = new HashMap<>(Map.of("workspace", "alpha", "prompt", prompt, "response", "a"));
        body.put("tags", tags);
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private long note(String title, List<String> tags) {
        MvcTestResult saved = postJson("/api/notes", Map.of("workspace", "alpha", "title", title, "content", "c",
                "tags", tags));
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private List<String> chatTags(long id) {
        return list(get("/api/prompts/{id}", id), "$.tags");
    }

    private List<String> noteTags(long id) {
        return list(get("/api/notes/{id}", id), "$.tags");
    }

    @Test
    void listsEveryTagWithItsChatsAndNotesTheMostUsedFirst() {
        chat("q1", List.of("kafka", "draft"));
        chat("q2", List.of("kafka"));
        chat("q3", List.of("kafka"));
        note("n1", List.of("draft", "ideas"));
        note("n2", List.of("ideas"));

        var tags = get("/api/tags");
        assertThat(tags).hasStatusOk();
        assertThat(list(tags, "$[*].tag")).as("the most used first, then A to Z")
                .containsExactly("kafka", "draft", "ideas");
        assertThat(list(tags, "$[?(@.tag == 'draft')].chats")).containsExactly(1);
        assertThat(list(tags, "$[?(@.tag == 'draft')].notes")).containsExactly(1);
        assertThat(list(tags, "$[?(@.tag == 'kafka')].chats")).containsExactly(3);
        assertThat(list(tags, "$[?(@.tag == 'ideas')].notes")).containsExactly(2);
    }

    @Test
    void renamesATagEverywhereInItsPlace() {
        long a = chat("q1", List.of("k8s", "deploy"));
        long b = chat("q2", List.of("other"));
        long n = note("n1", List.of("intro", "k8s"));

        var renamed = postJson("/api/tags/rename", Map.of("from", "k8s", "to", " Kubernetes "));
        assertThat(renamed).hasStatusOk();
        assertThat(readLong(renamed, "$.chats")).isEqualTo(1);
        assertThat(readLong(renamed, "$.notes")).isEqualTo(1);
        assertThat((Boolean) read(renamed, "$.merged")).isFalse();
        assertThat(chatTags(a)).containsExactly("kubernetes", "deploy");
        assertThat(noteTags(n)).containsExactly("intro", "kubernetes");
        assertThat(chatTags(b)).containsExactly("other");
        // the tag filter and full-text search follow the new name
        assertThat(list(get("/api/prompts/search?tags=kubernetes"), "$.items[*].id")).containsExactly((int) a);
        assertThat(list(get("/api/prompts/search?tags=k8s"), "$.items")).isEmpty();
    }

    @Test
    void renamingOntoATagInUseMergesTheTwo() {
        long both = chat("q1", List.of("k8s", "kubernetes"));
        long old = chat("q2", List.of("k8s"));
        chat("q3", List.of("kubernetes"));

        var merged = postJson("/api/tags/rename", Map.of("from", "k8s", "to", "kubernetes"));
        assertThat((Boolean) read(merged, "$.merged")).isTrue();
        assertThat(readLong(merged, "$.chats")).isEqualTo(2);
        assertThat(chatTags(both)).containsExactly("kubernetes");
        assertThat(chatTags(old)).containsExactly("kubernetes");
        assertThat(list(get("/api/tags"), "$[*].tag")).containsExactly("kubernetes");
        assertThat(readLong(get("/api/tags"), "$[0].chats")).isEqualTo(3);
    }

    @Test
    void deletesATagEverywhereAndTheChatsAndNotesStay() {
        long a = chat("q1", List.of("draft", "kafka"));
        long n = note("n1", List.of("draft"));
        chat("q2", List.of("kafka"));

        var deleted = postJson("/api/tags/delete", Map.of("tag", "Draft"));
        assertThat(deleted).hasStatusOk();
        assertThat(readLong(deleted, "$.chats")).isEqualTo(1);
        assertThat(readLong(deleted, "$.notes")).isEqualTo(1);
        assertThat(chatTags(a)).containsExactly("kafka");
        assertThat(noteTags(n)).isEmpty();
        assertThat(list(get("/api/tags"), "$[*].tag")).containsExactly("kafka");
        assertThat(get("/api/prompts/{id}", a)).hasStatusOk();
    }

    @Test
    void changedChatsAndNotesAreTaggedByHandFromNowOnAndTheRestStayAsTheyWere() {
        long changed = chat("How do I retry failed Kafka messages in Spring Boot?", List.of("draft"));
        long untouched = chat("Kafka consumer lag explained", List.of());
        short before = jdbc.sql("select tagged_version from prompt_entry where id = ?").param(untouched)
                .query(Short.class).single();

        postJson("/api/tags/delete", Map.of("tag", "draft"));

        var row = jdbc.sql("select cardinality(auto_tags) as auto, tagged_version from prompt_entry where id = ?")
                .param(changed).query().singleRow();
        assertThat(((Number) row.get("auto")).intValue()).isZero();
        assertThat(((Number) row.get("tagged_version")).shortValue()).isEqualTo(Tagging.CHOSEN);
        assertThat(chatTags(changed)).as("its other tags stay, chosen now").doesNotContain("draft").isNotEmpty();
        assertThat(jdbc.sql("select tagged_version from prompt_entry where id = ?").param(untouched)
                .query(Short.class).single()).isEqualTo(before);
    }

    @Test
    void renamedTagsAreChosenByHandFromNowOn() {
        long changed = chat("How do I retry failed Kafka messages in Spring Boot?", List.of("k8s"));

        postJson("/api/tags/rename", Map.of("from", "k8s", "to", "kubernetes"));

        var row = jdbc.sql("select cardinality(auto_tags) as auto, tagged_version from prompt_entry where id = ?")
                .param(changed).query().singleRow();
        assertThat(((Number) row.get("auto")).intValue()).isZero();
        assertThat(((Number) row.get("tagged_version")).shortValue()).isEqualTo(Tagging.CHOSEN);
        assertThat(chatTags(changed)).contains("kubernetes").doesNotContain("k8s");
    }

    @Test
    void saysWhatIsWrong() {
        chat("q1", List.of("kafka"));
        assertThat(postJson("/api/tags/rename", Map.of("from", " ", "to", "x"))).hasStatus(400);
        assertThat(postJson("/api/tags/rename", Map.of("from", "kafka", "to", " "))).hasStatus(400);
        var same = postJson("/api/tags/rename", Map.of("from", "kafka", "to", "KAFKA"));
        assertThat(same).hasStatus(400);
        assertThat((String) read(same, "$.detail")).contains("already");
        var unknown = postJson("/api/tags/rename", Map.of("from", "nope", "to", "x"));
        assertThat(unknown).hasStatus(404);
        assertThat((String) read(unknown, "$.detail")).contains("\"nope\"");
        assertThat(postJson("/api/tags/delete", Map.of("tag", "nope"))).hasStatus(404);
        assertThat(postJson("/api/tags/delete", Map.of("tag", ""))).hasStatus(400);
    }
}
