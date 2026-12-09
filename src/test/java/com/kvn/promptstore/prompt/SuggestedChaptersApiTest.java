package com.kvn.promptstore.prompt;

import static com.kvn.promptstore.prompt.ChapterConversations.API;
import static com.kvn.promptstore.prompt.ChapterConversations.PHYSICS;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.prompt.ChapterConversations.Chat;

/**
 * Split into chapters: where a long conversation turns to a new topic, worked out on this PC from its words, each
 * chapter named after what it is about. Asking changes nothing: the page starts the chapters its user keeps, and
 * never where a chapter already starts or is about to.
 */
class SuggestedChaptersApiTest extends ApiTestSupport {

    private static final Instant START = Instant.parse("2026-12-01T09:00:00Z");

    @Autowired
    private PromptRepository repository;

    @Autowired
    private PromptService service;

    /** Saves the chats in order, five minutes apart; their ids. */
    private long[] save(List<Chat> chats, String conversationId) {
        long[] ids = new long[chats.size()];
        for (int i = 0; i < chats.size(); i++) {
            Map<String, Object> body = new HashMap<>();
            body.put("workspace", "shop");
            body.put("prompt", chats.get(i).question());
            body.put("response", chats.get(i).answer());
            body.put("source", "claude-code");
            body.put("conversationId", conversationId);
            body.put("capturedAt", START.plusSeconds(300L * i).toString());
            ids[i] = readLong(postJson("/api/prompts", body), "$.id");
        }
        return ids;
    }

    private org.springframework.test.web.servlet.assertj.MvcTestResult suggested(long id) {
        return get("/api/prompts/{id}/conversation/chapters/suggested", id);
    }

    private void name(long id, String title) {
        assertThat(putJson("/api/prompts/" + id + "/chapter", Map.of("title", title))).hasStatusOk();
    }

    @Test
    void aLongConversationGetsAChapterWhereEachTopicStartsAndNothingChanges() {
        long[] ids = save(API, "orders-api");

        var found = suggested(ids[9]);
        assertThat(found).hasStatusOk();
        assertThat(readLong(found, "$.questions")).isEqualTo(16);
        assertThat(readLong(found, "$.found")).isEqualTo(4);
        assertThat(list(found, "$.chapters[*].position")).containsExactly(1, 5, 9, 13);
        assertThat(list(found, "$.chapters[*].id"))
                .containsExactly((int) ids[0], (int) ids[4], (int) ids[8], (int) ids[12]);
        assertThat(list(found, "$.chapters[*].name")).containsExactly("Docker", "Tables", "Endpoints", "Kubernetes");

        assertThat(list(get("/api/prompts/{id}/conversation/outline", ids[0]), "$.items[*].chapter"))
                .as("asking starts no chapter").containsOnlyNulls();
    }

    @Test
    void noChapterIsSuggestedWhereOneStartsOrIsAboutTo() {
        long[] ids = save(API, "orders-api");
        name(ids[5], "Schema"); // question 6: next to where the split finds one (5)
        name(ids[12], "Deploying"); // question 13: where it finds one

        var found = suggested(ids[0]);
        assertThat(readLong(found, "$.found")).isEqualTo(4);
        assertThat(list(found, "$.chapters[*].position")).containsExactly(1, 9);
        assertThat(list(found, "$.chapters[*].name")).containsExactly("Docker", "Endpoints");

        name(ids[2], "Setting up"); // question 3: near the first
        assertThat(list(suggested(ids[0]), "$.chapters[*].position")).containsExactly(9);
    }

    @Test
    void aSessionIsSplitToo() {
        long[] ids = save(API, null); // no conversation: chats less than an hour apart make a session

        assertThat(list(suggested(ids[3]), "$.chapters[*].position")).containsExactly(1, 5, 9, 13);
    }

    @Test
    void onlyTheFirstQuestionsAreReadButAllAreCountedEachCut() {
        long[] ids = save(API, "orders-api");
        var seed = repository.threadSeed(ids[0]).orElseThrow();

        List<PromptRepository.TextRow> rows = repository.threadTexts(ids[7], seed, 5, 12, 20);
        assertThat(rows).extracting(PromptRepository.TextRow::position).containsExactly(1, 2, 3, 4, 5);
        assertThat(rows).extracting(PromptRepository.TextRow::id)
                .containsExactly(ids[0], ids[1], ids[2], ids[3], ids[4]);
        assertThat(rows).extracting(PromptRepository.TextRow::total).containsOnly(16);
        assertThat(rows.getFirst().prompt()).isEqualTo(API.getFirst().question().substring(0, 12));
        assertThat(rows.getFirst().response()).isEqualTo(API.getFirst().answer().substring(0, 20));

        SuggestedChapters firstEight = service.suggestChapters(ids[0], 8);
        assertThat(firstEight.questions()).as("all of them counted").isEqualTo(16);
        assertThat(firstEight.chapters()).extracting(SuggestedChapters.Chapter::position).containsExactly(1, 5);
    }

    @Test
    void oneTopicAShortConversationOrAChatAloneGetNone() {
        long[] physics = save(PHYSICS, "physics");
        var one = suggested(physics[0]);
        assertThat(readLong(one, "$.questions")).isEqualTo(8);
        assertThat(readLong(one, "$.found")).isZero();
        assertThat(list(one, "$.chapters")).isEmpty();

        long[] short5 = save(API.subList(0, 5), "short");
        assertThat(list(suggested(short5[0]), "$.chapters")).isEmpty();

        long[] alone = save(List.of(new Chat("x", "A question on its own", "An answer on its own")), "alone");
        var single = suggested(alone[0]);
        assertThat(readLong(single, "$.questions")).isEqualTo(1);
        assertThat(list(single, "$.chapters")).isEmpty();

        assertThat(suggested(999_999)).hasStatus(404);
    }
}
