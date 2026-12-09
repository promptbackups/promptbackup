package com.kvn.promptstore.suggestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * An AI tool can suggest marks too: that a passage of a chat is a decision, an open question or a dead end (mark), or
 * that decisions, open questions or dead ends no longer hold (outdated). Like every suggestion it changes nothing: it
 * waits under Suggestions until its user applies it (the page says where the words are as the chat shows them) or
 * dismisses it.
 */
class SuggestMarksApiTest extends ApiTestSupport {

    static final String ANSWER = "We weighed RabbitMQ and Kafka. **Use Kafka** with one partition per merchant. "
            + "Is a DLQ needed?";
    /** The answer as the page shows it: the markdown's stars are gone. */
    static final String SHOWN = "We weighed RabbitMQ and Kafka. Use Kafka with one partition per merchant. "
            + "Is a DLQ needed?";
    static final String DECISION = "Use Kafka with one partition per merchant.";

    private long chat(String workspace, String prompt, String response) {
        return readLong(postJson("/api/prompts", Map.of("workspace", workspace, "prompt", prompt, "response", response,
                "source", "claude-code-mcp")), "$.id");
    }

    private long retries() {
        return chat("shop-api", "Which queue for payment retries?", ANSWER);
    }

    /** A mark made in the page: the words as the chat shows them. */
    private long mark(long chat, String quote, String kind) {
        Map<String, Object> body = new HashMap<>();
        body.put("field", "response");
        body.put("quote", quote);
        body.put("prefix", "");
        body.put("suffix", "");
        body.put("position", SHOWN.indexOf(quote));
        body.put("kind", kind);
        MvcTestResult made = postJson("/api/prompts/" + chat + "/highlights", body);
        assertThat(made).hasStatus(201);
        return readLong(made, "$.id");
    }

    private static Map<String, Object> markSuggestion(long chat, String kind, String quote, String note) {
        Map<String, Object> body = new HashMap<>();
        body.put("action", "mark");
        body.put("ids", List.of(chat));
        body.put("kind", kind);
        body.put("quote", quote);
        body.put("note", note);
        body.put("why", "You settled the retry queue.");
        body.put("source", "claude-code-mcp");
        return body;
    }

    private static Map<String, Object> outdatedSuggestion(List<Long> marks) {
        Map<String, Object> body = new HashMap<>();
        body.put("action", "outdated");
        body.put("marks", marks);
        body.put("why", "You moved the retry queue to Kafka today.");
        body.put("source", "claude-code-mcp");
        return body;
    }

    private long suggested(Map<String, Object> body) {
        MvcTestResult result = postJson("/api/suggestions", body);
        assertThat(result).hasStatusOk();
        return readLong(result, "$.id");
    }

    private static String refused(MvcTestResult result) {
        assertThat(result).hasStatus(400);
        return read(result, "$.detail");
    }

    /** Applies a mark where the page found its words in the shown text. */
    private MvcTestResult applyAt(long id, String quote, int position) {
        Map<String, Object> anchor = new HashMap<>();
        anchor.put("quote", quote);
        anchor.put("prefix", SHOWN.substring(Math.max(0, position - 64), position));
        anchor.put("suffix", SHOWN.substring(position + quote.length()));
        anchor.put("position", position);
        return postJson("/api/suggestions/" + id + "/apply", Map.of("anchor", anchor));
    }

    private MvcTestResult applyExcept(long id, List<Long> except) {
        return postJson("/api/suggestions/" + id + "/apply", Map.of("except", except));
    }

    private MvcTestResult highlights(long chat) {
        return get("/api/prompts/{id}/highlights", chat);
    }

    private long waiting() {
        return readLong(get("/api/suggestions/summary"), "$.count");
    }

    @Test
    void aMarkWaitsWithItsWordsAndApplyingMarksThemWithTheNote() {
        long chat = retries();
        // the AI tool quotes the answer as it wrote it, markdown and all
        MvcTestResult made = postJson("/api/suggestions", markSuggestion(chat, "decision",
                "**Use Kafka** with one partition per merchant.", "Ordering per merchant"));
        assertThat(made).hasStatusOk();
        long id = readLong(made, "$.id");
        assertThat((String) read(made, "$.action")).isEqualTo("mark");
        assertThat((String) read(made, "$.kind")).isEqualTo("decision");
        assertThat((String) read(made, "$.field")).isEqualTo("response");
        assertThat(list(highlights(chat), "$")).isEmpty(); // nothing is marked until the user applies it

        MvcTestResult listed = get("/api/suggestions");
        assertThat((String) read(listed, "$.items[0].action")).isEqualTo("mark");
        assertThat((String) read(listed, "$.items[0].kind")).isEqualTo("decision");
        assertThat((String) read(listed, "$.items[0].field")).isEqualTo("response");
        assertThat((String) read(listed, "$.items[0].quote"))
                .isEqualTo("**Use Kafka** with one partition per merchant.");
        assertThat((String) read(listed, "$.items[0].note")).isEqualTo("Ordering per merchant");
        assertThat((Integer) read(listed, "$.items[0].count")).isEqualTo(1);
        assertThat(readLong(listed, "$.items[0].chats[0].id")).isEqualTo(chat);
        assertThat((String) read(listed, "$.items[0].chats[0].prompt")).isEqualTo("Which queue for payment retries?");

        MvcTestResult applied = applyAt(id, DECISION, SHOWN.indexOf(DECISION));
        assertThat(applied).hasStatusOk();
        assertThat((String) read(applied, "$.action")).isEqualTo("mark");
        assertThat((Boolean) read(applied, "$.added")).isTrue();
        long mark = readLong(applied, "$.highlightId");

        MvcTestResult marks = highlights(chat);
        assertThat(list(marks, "$")).hasSize(1);
        assertThat(readLong(marks, "$[0].id")).isEqualTo(mark);
        assertThat((String) read(marks, "$[0].kind")).isEqualTo("decision");
        assertThat((String) read(marks, "$[0].quote")).isEqualTo(DECISION);
        assertThat((Integer) read(marks, "$[0].position")).isEqualTo(31);
        assertThat((String) read(marks, "$[0].prefix")).isEqualTo("We weighed RabbitMQ and Kafka. ");
        assertThat((String) read(marks, "$[0].note")).isEqualTo("Ordering per merchant");
        assertThat(waiting()).isZero(); // applied, it is gone
    }

    @Test
    void theWordsAreFoundInTheQuestionOrTheAnswerInAnyCaseAndMarkdown() {
        long chat = retries();
        MvcTestResult inQuestion = postJson("/api/suggestions", markSuggestion(chat, "question",
                "which queue for PAYMENT retries", null));
        assertThat(inQuestion).hasStatusOk();
        assertThat((String) read(inQuestion, "$.field")).isEqualTo("prompt");
        MvcTestResult inAnswer = postJson("/api/suggestions", markSuggestion(chat, "question", "Is a DLQ needed",
                null));
        assertThat((String) read(inAnswer, "$.field")).isEqualTo("response");
        // the words in order, whatever lies between them in the markdown
        assertThat(postJson("/api/suggestions", markSuggestion(chat, "dead_end", "RabbitMQ and Kafka. Use Kafka",
                null))).hasStatusOk();
    }

    @Test
    void aMarkThatCannotBeMadeIsRefusedWithWhatToDo() {
        long chat = retries();
        long other = chat("shop-api", "And the timeouts?", "Ten seconds.");
        assertThat(refused(postJson("/api/suggestions", markSuggestion(chat, null, DECISION, null))))
                .isEqualTo("Say what to mark it as: kind decision, question or dead_end");
        assertThat(refused(postJson("/api/suggestions", markSuggestion(chat, "fact", DECISION, null))))
                .isEqualTo("Say what to mark it as: kind decision, question or dead_end");
        assertThat(refused(postJson("/api/suggestions", markSuggestion(chat, "decision", "  ", null))))
                .isEqualTo("Give the words to mark: quote, copied from the chat's question or answer");
        assertThat(refused(postJson("/api/suggestions", markSuggestion(chat, "decision", "…", null))))
                .isEqualTo("Give the words to mark: quote, copied from the chat's question or answer");
        assertThat(refused(postJson("/api/suggestions", markSuggestion(chat, "decision", "Use Kafka everywhere",
                null)))).isEqualTo("Those words are not in chat #" + chat + ": copy them from its question or answer");
        assertThat(refused(postJson("/api/suggestions", markSuggestion(chat, "decision", "x".repeat(2_001), null))))
                .isEqualTo("Quote one passage: at most 2,000 characters");
        assertThat(refused(postJson("/api/suggestions", markSuggestion(chat, "decision", DECISION, "n".repeat(1_001)))))
                .isEqualTo("Keep the note to 1,000 characters");
        assertThat(refused(postJson("/api/suggestions", markSuggestion(chat, "decision", "merchant per partition one",
                null)))).isEqualTo("Those words are not in chat #" + chat + ": copy them from its question or answer");
        long retry = chat("shop-api", "How often?", "Retry 3 times, then give up.");
        assertThat(refused(postJson("/api/suggestions", markSuggestion(retry, "decision", "Retry 4 times", null))))
                .startsWith("Those words are not in chat #" + retry); // numbers are words too
        Map<String, Object> two = markSuggestion(chat, "decision", DECISION, null);
        two.put("ids", List.of(chat, other));
        assertThat(refused(postJson("/api/suggestions", two))).isEqualTo("A mark is in one chat: give its id alone");

        long marked = mark(chat, DECISION, "decision");
        assertThat(refused(postJson("/api/suggestions", markSuggestion(chat, "decision", "use kafka with one "
                + "partition per merchant", null)))).isEqualTo("Those words are marked as a decision already");
        assertThat(putJson("/api/highlights/" + marked + "/outdated", Map.of("outdated", true))).hasStatusOk();
        assertThat(refused(postJson("/api/suggestions", markSuggestion(chat, "decision", DECISION, null))))
                .isEqualTo("Those words are marked as a decision already, one that no longer holds: the user can say "
                        + "it holds again");
        assertThat(waiting()).isZero();
    }

    @Test
    void applyingAMarkNeedsTheWordsWhereThePageFoundThem() {
        long chat = retries();
        long id = suggested(markSuggestion(chat, "decision", DECISION, null));
        assertThat(refused(postJson("/api/suggestions/" + id + "/apply", Map.of())))
                .isEqualTo("Say where the words are as the chat shows them: anchor (quote, prefix, suffix, position)");
        assertThat(refused(applyAt(id, "Is a DLQ needed?", SHOWN.indexOf("Is a DLQ needed?"))))
                .isEqualTo("Those aren't the words suggested: mark them as the chat shows them");
        assertThat(list(highlights(chat), "$")).isEmpty();
        assertThat(waiting()).isEqualTo(1); // still waiting

        assertThat(mvc.delete().uri("/api/prompts/{id}", chat).exchange()).hasStatus2xxSuccessful();
        MvcTestResult listed = get("/api/suggestions");
        assertThat((Integer) read(listed, "$.items[0].count")).isZero(); // its chat is gone: only Dismiss is left
        assertThat(refused(applyAt(id, DECISION, SHOWN.indexOf(DECISION))))
                .isEqualTo("The chat was deleted meanwhile: dismiss the suggestion");
    }

    @Test
    void wordsHighlightedAlreadyBecomeTheKindInsteadOfASecondMark() {
        long chat = retries();
        long plain = mark(chat, DECISION, null);
        long id = suggested(markSuggestion(chat, "decision", DECISION, "Ordering per merchant"));

        MvcTestResult applied = applyAt(id, DECISION, SHOWN.indexOf(DECISION));
        assertThat(applied).hasStatusOk();
        assertThat((Boolean) read(applied, "$.added")).isFalse();
        assertThat(readLong(applied, "$.highlightId")).isEqualTo(plain);
        assertThat(value(applied, "$.previousKind")).isNull(); // Undo makes it plain again

        MvcTestResult marks = highlights(chat);
        assertThat(list(marks, "$")).hasSize(1);
        assertThat((String) read(marks, "$[0].kind")).isEqualTo("decision");
    }

    @Test
    void outdatedWaitsAndApplyingSaysTheTickedMarksNoLongerHold() {
        long chat = retries();
        long rabbit = mark(chat, "We weighed RabbitMQ and Kafka.", "decision");
        long dlq = mark(chat, "Is a DLQ needed?", "question");
        long kafka = mark(chat, DECISION, "decision");

        MvcTestResult made = postJson("/api/suggestions", outdatedSuggestion(List.of(dlq, rabbit)));
        assertThat(made).hasStatusOk();
        long id = readLong(made, "$.id");
        assertThat((String) read(made, "$.action")).isEqualTo("outdated");
        assertThat((Integer) read(made, "$.marks")).isEqualTo(2);
        assertThat(value(highlights(chat), "$[0].outdatedAt")).isNull(); // nothing changes until it is applied

        MvcTestResult listed = get("/api/suggestions");
        assertThat((String) read(listed, "$.items[0].action")).isEqualTo("outdated");
        assertThat((Integer) read(listed, "$.items[0].count")).isEqualTo(2);
        assertThat(list(listed, "$.items[0].marks[*].id")).containsExactly((int) rabbit, (int) dlq);
        assertThat(list(listed, "$.items[0].marks[*].kind")).containsExactly("decision", "question");
        assertThat((String) read(listed, "$.items[0].marks[1].quote")).isEqualTo("Is a DLQ needed?");
        assertThat((String) read(listed, "$.items[0].marks[1].prompt")).isEqualTo("Which queue for payment retries?");
        assertThat((String) read(listed, "$.items[0].marks[1].workspace")).isEqualTo("shop-api");
        assertThat(readLong(listed, "$.items[0].marks[1].promptId")).isEqualTo(chat);

        MvcTestResult applied = applyExcept(id, List.of(dlq));
        assertThat(applied).hasStatusOk();
        assertThat(list(applied, "$.marks")).containsExactly((int) rabbit); // what Undo says holds again
        MvcTestResult marks = highlights(chat);
        assertThat(read(marks, "$[?(@.id == " + rabbit + ")].outdatedAt").toString()).contains("T");
        assertThat(list(marks, "$[?(@.id == " + dlq + ")].outdatedAt")).containsExactly((Object) null);
        assertThat(list(marks, "$[?(@.id == " + kafka + ")].outdatedAt")).containsExactly((Object) null);
        assertThat(waiting()).isZero();
    }

    @Test
    void aMarkThatStoppedHoldingMeanwhileIsListedButLeftAsItIs() {
        long chat = retries();
        long rabbit = mark(chat, "We weighed RabbitMQ and Kafka.", "decision");
        long dlq = mark(chat, "Is a DLQ needed?", "question");
        long id = suggested(outdatedSuggestion(List.of(rabbit, dlq)));
        assertThat(putJson("/api/highlights/" + dlq + "/outdated", Map.of("outdated", true))).hasStatusOk();
        String since = read(highlights(chat), "$[?(@.id == " + dlq + ")].outdatedAt").toString();

        MvcTestResult listed = get("/api/suggestions");
        assertThat((Integer) read(listed, "$.items[0].count")).isEqualTo(1); // what is left to say
        assertThat(list(listed, "$.items[0].marks[*].id")).hasSize(2); // listed: no longer holding already
        MvcTestResult applied = applyExcept(id, List.of());
        assertThat(list(applied, "$.marks")).containsExactly((int) rabbit); // so Undo leaves the other as it was
        assertThat(read(highlights(chat), "$[?(@.id == " + dlq + ")].outdatedAt").toString()).isEqualTo(since);
    }

    @Test
    void outdatedIsRefusedForMarksThatAreNotThereOrPlainOrNoLongerHoldAlready() {
        long chat = retries();
        long plain = mark(chat, "We weighed RabbitMQ and Kafka.", null);
        long kafka = mark(chat, DECISION, "decision");
        assertThat(refused(postJson("/api/suggestions", outdatedSuggestion(List.of()))))
                .isEqualTo("Give the ids of the marks that no longer hold, from search_highlights or a chat's marks");
        assertThat(refused(postJson("/api/suggestions", outdatedSuggestion(List.of(kafka, 999_999L)))))
                .isEqualTo("There is no mark #999999: take the ids from search_highlights or a chat's marks");
        assertThat(refused(postJson("/api/suggestions", outdatedSuggestion(List.of(plain)))))
                .isEqualTo("#" + plain + " is a plain highlight: only a decision, an open question or a dead end can "
                        + "stop holding");
        assertThat(putJson("/api/highlights/" + kafka + "/outdated", Map.of("outdated", true))).hasStatusOk();
        assertThat(refused(postJson("/api/suggestions", outdatedSuggestion(List.of(kafka)))))
                .isEqualTo("It no longer holds already");
        assertThat(waiting()).isZero();

        assertThat(putJson("/api/highlights/" + kafka + "/outdated", Map.of("outdated", false))).hasStatusOk();
        long id = suggested(outdatedSuggestion(List.of(kafka)));
        assertThat(refused(applyExcept(id, List.of(kafka)))).isEqualTo("Tick at least one mark to apply it to");
        assertThat(putJson("/api/highlights/" + kafka + "/kind", Map.of("kind", ""))).hasStatusOk();
        MvcTestResult plainSince = get("/api/suggestions");
        assertThat(list(plainSince, "$.items[0].marks")).isEmpty(); // a plain highlight now: nothing to stop holding
        assertThat((Integer) read(plainSince, "$.items[0].count")).isZero();
        assertThat(mvc.delete().uri("/api/highlights/{id}", kafka).exchange()).hasStatus2xxSuccessful();
        MvcTestResult listed = get("/api/suggestions");
        assertThat((Integer) read(listed, "$.items[0].count")).isZero();
        assertThat((Integer) read(listed, "$.items[0].missing")).isEqualTo(1); // removed since: only Dismiss is left
    }

    @Test
    void theSameMarkSuggestionTwiceWaitsOnce() {
        long chat = retries();
        long rabbit = mark(chat, "We weighed RabbitMQ and Kafka.", "decision");
        long dlq = mark(chat, "Is a DLQ needed?", "question");
        long first = suggested(markSuggestion(chat, "decision", DECISION, null));
        MvcTestResult again = postJson("/api/suggestions", markSuggestion(chat, "decision", DECISION, null));
        assertThat(readLong(again, "$.id")).isEqualTo(first);
        assertThat((Boolean) read(again, "$.duplicate")).isTrue();
        assertThat(suggested(markSuggestion(chat, "question", DECISION, null))).isNotEqualTo(first); // another kind

        long outdated = suggested(outdatedSuggestion(List.of(rabbit, dlq)));
        assertThat(suggested(outdatedSuggestion(List.of(dlq, rabbit)))).isEqualTo(outdated);
        assertThat(waiting()).isEqualTo(3);
    }

    @Test
    void theWordsOfAMarkAndItsNoteFindTheSuggestion() {
        long chat = retries();
        suggested(markSuggestion(chat, "decision", DECISION, "Ordering per merchant"));
        assertThat(list(get("/api/suggestions?q={q}", "partition"), "$.items")).hasSize(1);
        assertThat(list(get("/api/suggestions?q={q}", "ordering"), "$.items")).hasSize(1);
        assertThat(list(get("/api/suggestions?q={q}", "zookeeper"), "$.items")).isEmpty();
    }
}
