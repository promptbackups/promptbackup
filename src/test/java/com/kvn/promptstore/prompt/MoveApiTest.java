package com.kvn.promptstore.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Moving chats to another workspace: the selected chats, or a whole conversation, in one go. A moved chat keeps
 * everything (its id, times, star, tags, highlights, code blocks, thread); a chat whose same question and answer are
 * already in that workspace stays where it is, so a workspace never holds the same chat twice. Moving them back is
 * the Undo.
 */
class MoveApiTest extends ApiTestSupport {

    private static final String ANSWER = "Use a retry with backoff:\n\n```java\nretry.withBackoff(5);\n```\n\nThen log it.";

    private long chat(String workspace, String prompt, String response, String conversationId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("model", "claude-opus-5-5");
        body.put("source", "claude-code");
        body.put("conversationId", conversationId);
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    private long chat(String workspace, String prompt) {
        return chat(workspace, prompt, ANSWER, null);
    }

    private MvcTestResult move(Map<String, Object> body) {
        return postJson("/api/prompts/move", body);
    }

    private MvcTestResult moved(List<Long> ids, String workspace) {
        MvcTestResult result = move(Map.of("ids", ids, "workspace", workspace));
        assertThat(result).hasStatusOk();
        return result;
    }

    private long workspaceId(String name) {
        return jdbc.sql("select id from workspace where lower(name) = lower(?)").param(name).query(Long.class).single();
    }

    private long count(String workspace, String field) {
        List<Number> found = list(get("/api/workspaces"), "$[?(@.name == '" + workspace + "')]." + field);
        assertThat(found).hasSize(1);
        return found.getFirst().longValue();
    }

    /** The reason a refused move gives (a 400). */
    private static String problem(MvcTestResult result) {
        assertThat(result).hasStatus(400);
        return read(result, "$.detail");
    }

    private static List<Long> ids(MvcTestResult result, String path) {
        List<Number> ids = list(result, path);
        return ids.stream().map(Number::longValue).toList();
    }

    @Test
    void selectedChatsMoveToAnotherWorkspaceWithEverythingTheyCarry() {
        long first = chat("alpha", "How do I retry a failed Kafka call?");
        long second = chat("alpha", "How do I log a retry?");
        long stays = chat("alpha", "What is a consumer group?", "Consumers that share the work.", null);
        assertThat(mvc.put().uri("/api/prompts/{id}/star", first).exchange()).hasStatusOk();
        Map<String, Object> mark = new HashMap<>();
        mark.put("field", "response");
        mark.put("quote", "retry with backoff");
        mark.put("position", 6);
        mark.put("note", "the fix");
        assertThat(postJson("/api/prompts/" + first + "/highlights", mark)).hasStatus(201);
        MvcTestResult before = get("/api/prompts/{id}", first);
        long alpha = workspaceId("alpha");

        MvcTestResult result = moved(List.of(first, second), "Beta");

        long beta = workspaceId("beta");
        assertThat(readLong(result, "$.workspaceId")).isEqualTo(beta);
        assertThat((String) read(result, "$.workspace")).isEqualTo("Beta");
        assertThat(ids(result, "$.moved[*].id")).containsExactly(first, second);
        assertThat(ids(result, "$.moved[*].from")).containsExactly(alpha, alpha);
        assertThat(ids(result, "$.alreadyThere")).isEmpty();
        assertThat(ids(result, "$.duplicates")).isEmpty();
        assertThat(ids(result, "$.missing")).isEmpty();

        MvcTestResult after = get("/api/prompts/{id}", first);
        assertThat(readLong(after, "$.workspaceId")).isEqualTo(beta);
        assertThat((String) read(after, "$.workspace")).isEqualTo("Beta");
        for (String field : List.of("$.prompt", "$.response", "$.createdAt", "$.updatedAt", "$.starredAt", "$.model",
                "$.source", "$.tags")) {
            assertThat(value(after, field)).as(field).isEqualTo(value(before, field));
        }
        assertThat(list(get("/api/prompts/{id}/highlights", first), "$[*].note")).containsExactly("the fix");
        assertThat(readLong(get("/api/prompts/{id}", stays), "$.workspaceId")).isEqualTo(alpha);
        assertThat(count("alpha", "promptCount")).isEqualTo(1);
        assertThat(count("Beta", "promptCount")).isEqualTo(2);
        assertThat(count("Beta", "starredCount")).isEqualTo(1);
        assertThat(count("Beta", "codeCount")).isEqualTo(2);
        assertThat(count("Beta", "highlightCount")).isEqualTo(1);
        assertThat(readLong(get("/api/prompts/search?workspaceId={id}&q=retry", beta), "$.total")).isEqualTo(2);
        assertThat(readLong(get("/api/prompts/search?workspaceId={id}&q=retry", alpha), "$.total")).isZero();
    }

    @Test
    void movingThemBackByTheWorkspaceTheyCameFromIsTheUndo() {
        long a = chat("alpha", "First question");
        long g = chat("gamma", "Second question");
        long alpha = workspaceId("alpha");
        long gamma = workspaceId("gamma");
        MvcTestResult result = moved(List.of(a, g), "beta");
        assertThat(ids(result, "$.moved[*].from")).containsExactly(alpha, gamma);

        assertThat(move(Map.of("ids", List.of(a), "workspaceId", alpha))).hasStatusOk();
        assertThat(move(Map.of("ids", List.of(g), "workspaceId", gamma))).hasStatusOk();

        assertThat(readLong(get("/api/prompts/{id}", a), "$.workspaceId")).isEqualTo(alpha);
        assertThat(readLong(get("/api/prompts/{id}", g), "$.workspaceId")).isEqualTo(gamma);
        assertThat(count("beta", "promptCount")).isZero();
    }

    @Test
    void aChatStaysWhenTheSameChatIsAlreadyThereAndEveryOtherCaseIsReported() {
        long copy = chat("alpha", "Same question");
        long original = chat("beta", "Same question");
        long there = chat("beta", "Already in beta");
        long twinA = chat("alpha", "Twin question");
        long twinG = chat("gamma", "Twin question");
        chat("alpha", "Deleted question");
        long deleted = jdbc.sql("select id from prompt_entry where prompt = 'Deleted question'").query(Long.class).single();
        assertThat(mvc.delete().uri("/api/prompts/{id}", deleted).exchange()).hasStatus(204);

        MvcTestResult result = moved(List.of(copy, there, twinG, twinA, deleted, 999_999L), "beta");

        assertThat(ids(result, "$.moved[*].id")).containsExactly(twinA);
        assertThat(ids(result, "$.duplicates")).containsExactly(copy, twinG);
        assertThat(ids(result, "$.alreadyThere")).containsExactly(there);
        assertThat(ids(result, "$.missing")).containsExactly(deleted, 999_999L);
        assertThat(readLong(get("/api/prompts/{id}", copy), "$.workspaceId")).isEqualTo(workspaceId("alpha"));
        assertThat(readLong(get("/api/prompts/{id}", original), "$.workspaceId")).isEqualTo(workspaceId("beta"));
        assertThat(readLong(get("/api/prompts/{id}", twinG), "$.workspaceId")).isEqualTo(workspaceId("gamma"));
        assertThat(readLong(get("/api/prompts/{id}", twinA), "$.workspaceId")).isEqualTo(workspaceId("beta"));
    }

    @Test
    void aWholeConversationMovesTogetherAndKeepsItsThread() {
        long one = chat("alpha", "Step one?", "One.", "conv-1");
        long two = chat("alpha", "Step two?", "Two.", "conv-1");
        long three = chat("alpha", "Step three?", "Three.", "conv-1");
        List<Long> thread = ids(get("/api/prompts/{id}/thread", two), "$.items[*].id");
        assertThat(thread).containsExactly(one, two, three);

        moved(thread, "beta");

        MvcTestResult after = get("/api/prompts/{id}/thread", two);
        assertThat((String) read(after, "$.kind")).isEqualTo("conversation");
        assertThat(ids(after, "$.items[*].id")).containsExactly(one, two, three);
        assertThat(readLong(after, "$.position")).isEqualTo(2);
    }

    @Test
    void aWholeConversationMovesEvenWhenItIsLongerThanTheConversationViewShows() {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            items.add(Map.of("workspace", "alpha", "prompt", "Step " + i + "?", "response", "Done " + i + ".",
                    "conversationId", "long-1", "source", "claude-code"));
        }
        assertThat(postJson("/api/prompts/bulk", Map.of("items", items))).hasStatusOk();
        long first = jdbc.sql("select id from prompt_entry where prompt = 'Step 0?'").query(Long.class).single();
        long other = chat("alpha", "Another conversation?", "Yes.", "short-1");
        // the conversation view only holds 250 questions on each side of the open one
        assertThat(ids(get("/api/prompts/{id}/thread", first), "$.items[*].id")).hasSize(251);

        MvcTestResult result = move(Map.of("ids", List.of(first), "workspace", "beta", "wholeThread", true));

        assertThat(result).hasStatusOk();
        assertThat(ids(result, "$.moved[*].id")).hasSize(300).first().isEqualTo(first);
        assertThat(count("beta", "promptCount")).isEqualTo(300);
        assertThat(readLong(get("/api/prompts/{id}", other), "$.workspaceId")).isEqualTo(workspaceId("alpha"));
        assertThat(readLong(get("/api/prompts/{id}/thread", first), "$.total")).isEqualTo(300);
    }

    @Test
    void aSessionMovesWholeOnlyWhenAskedAndAnotherToolsChatsStay() {
        Map<String, Object> before = new HashMap<>(Map.of("workspace", "alpha", "prompt", "Earlier session?",
                "response", "E.", "source", "claude-code", "capturedAt", Instant.now().minus(Duration.ofHours(3))
                        .toString()));
        long earlier = readLong(postJson("/api/prompts", before), "$.id");
        long a = chat("alpha", "Session one?", "A.", null);
        long b = chat("alpha", "Session two?", "B.", null);
        long c = chat("alpha", "Session three?", "C.", null);
        Map<String, Object> codex = new HashMap<>(Map.of("workspace", "alpha", "prompt", "Other tool?", "response", "D.",
                "source", "codex"));
        long d = readLong(postJson("/api/prompts", codex), "$.id");

        assertThat(ids(moved(List.of(b), "beta"), "$.moved[*].id")).containsExactly(b);
        assertThat(move(Map.of("ids", List.of(b), "workspace", "alpha"))).hasStatusOk();

        MvcTestResult result = move(Map.of("ids", List.of(b, 999_999L), "workspace", "beta", "wholeThread", true));
        assertThat(result).hasStatusOk();
        assertThat(ids(result, "$.moved[*].id")).containsExactly(a, b, c);
        assertThat(ids(result, "$.missing")).containsExactly(999_999L);
        assertThat(readLong(get("/api/prompts/{id}", d), "$.workspaceId")).isEqualTo(workspaceId("alpha"));
        assertThat(readLong(get("/api/prompts/{id}", earlier), "$.workspaceId")).isEqualTo(workspaceId("alpha"));
    }

    @Test
    void aMoveSaysWhatIsWrongWithIt() {
        long id = chat("alpha", "A question");
        assertThat(problem(move(Map.of("ids", List.of(), "workspace", "beta")))).contains("Pick at least one chat");
        assertThat(problem(move(Map.of("ids", List.of(id))))).contains("which workspace");
        assertThat(move(Map.of("ids", List.of(id), "workspace", "  "))).hasStatus(400);
        assertThat(move(Map.of("ids", List.of(id), "workspace", "x".repeat(256)))).hasStatus(400);
        assertThat(move(Map.of("ids", List.of(id), "workspaceId", 999_999))).hasStatus(404);
        List<Long> tooMany = new ArrayList<>(LongStream.rangeClosed(1, PromptMover.MAX_CHATS + 1).boxed().toList());
        assertThat(problem(move(Map.of("ids", tooMany, "workspace", "beta"))))
                .contains(String.format(Locale.ROOT, "%,d", PromptMover.MAX_CHATS));
        List<Object> withNull = new ArrayList<>();
        withNull.add(null);
        withNull.add(id);
        withNull.add(id);
        MvcTestResult result = move(Map.of("ids", withNull, "workspace", "beta"));
        assertThat(result).hasStatusOk();
        assertThat(ids(result, "$.moved[*].id")).containsExactly(id);
    }

    @Test
    void aMoveWaitsForABackupOfTheSameChatIntoThatWorkspaceAndLeavesItsChatWhereItIs() throws Exception {
        long copy = chat("alpha", "Twin question");
        chat("beta", "Something else");
        long beta = workspaceId("beta");
        PromptService prompts = getBean(PromptService.class);
        TransactionTemplate backup = new TransactionTemplate(getBean(PlatformTransactionManager.class));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            List<Future<MvcTestResult>> moving = new ArrayList<>();
            backup.executeWithoutResult(status -> {
                prompts.backup(new PromptInput("beta", null, "Twin question", ANSWER, null, null, null, null, null,
                        null, null));
                // the move starts while this backup's transaction is still open
                moving.add(pool.submit(() -> move(Map.of("ids", List.of(copy), "workspaceId", beta))));
                try {
                    Thread.sleep(700);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            MvcTestResult result = moving.getFirst().get(30, TimeUnit.SECONDS);
            assertThat(result).hasStatusOk();
            assertThat(ids(result, "$.moved[*].id")).isEmpty();
            assertThat(ids(result, "$.duplicates")).containsExactly(copy);
        } finally {
            pool.shutdownNow();
        }
        assertThat(readLong(get("/api/prompts/{id}", copy), "$.workspaceId")).isEqualTo(workspaceId("alpha"));
    }

    @Test
    void aChatTakenElsewhereWhileAMoveWaitsIsMovedOnlyOnceItsNewWorkspaceIsHeldToo() throws Exception {
        // re-review: a move reads where its chats are, then holds those workspaces; a chat another writer took to a
        // third workspace in between was moved out of it without holding it, so a save there didn't wait for it
        long chat = chat("alpha", "Wandering question");
        chat("beta", "Something else");
        chat("gamma", "Something more");
        long alpha = workspaceId("alpha");
        long beta = workspaceId("beta");
        long gamma = workspaceId("gamma");
        com.kvn.promptstore.support.AdvisoryLocks locks = getBean(com.kvn.promptstore.support.AdvisoryLocks.class);
        TransactionTemplate tx = new TransactionTemplate(getBean(PlatformTransactionManager.class));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch gammaHeld = new CountDownLatch(1);
        CountDownLatch letGammaGo = new CountDownLatch(1);
        try {
            Future<?> holder = pool.submit(() -> tx.executeWithoutResult(status -> { // gamma's chats, held by another
                locks.chatsOf(List.of(gamma));
                gammaHeld.countDown();
                awaitQuietly(letGammaGo);
            }));
            assertThat(gammaHeld.await(10, TimeUnit.SECONDS)).isTrue();
            List<Future<MvcTestResult>> moving = new ArrayList<>();
            tx.executeWithoutResult(status -> { // another writer holds alpha and takes the chat to gamma
                locks.chatsOf(List.of(alpha));
                moving.add(pool.submit(() -> move(Map.of("ids", List.of(chat), "workspaceId", beta))));
                waitForALock();
                jdbc.sql("update prompt_entry set workspace_id = ? where id = ?").params(gamma, chat).update();
            });
            Thread.sleep(700);
            assertThat(moving.getFirst()).as("the move waits for gamma, where its chat is now").isNotDone();
            letGammaGo.countDown();
            MvcTestResult result = moving.getFirst().get(30, TimeUnit.SECONDS);
            assertThat(result).hasStatusOk();
            assertThat(ids(result, "$.moved[*].id")).containsExactly(chat);
            assertThat(readLong(result, "$.moved[0].from")).isEqualTo(gamma);
            holder.get(10, TimeUnit.SECONDS);
        } finally {
            letGammaGo.countDown();
            pool.shutdownNow();
        }
        assertThat(readLong(get("/api/prompts/{id}", chat), "$.workspaceId")).isEqualTo(beta);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Until a transaction waits for an advisory lock (10 seconds at most). */
    private void waitForALock() {
        Instant until = Instant.now().plusSeconds(10);
        while (jdbc.sql("select count(*) from pg_locks where locktype = 'advisory' and not granted")
                .query(Long.class).single() == 0) {
            assertThat(Instant.now()).as("a transaction waits for a lock").isBefore(until);
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Test
    void twoMovesAtOnceStillLeaveOneCopyOfAChatInAWorkspace() throws Exception {
        int writers = 4;
        List<Long> copies = new ArrayList<>();
        for (int i = 0; i < writers; i++) {
            copies.add(chat("from-" + i, "Twin question"));
        }
        ExecutorService pool = Executors.newFixedThreadPool(writers + 1);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<MvcTestResult>> moves = new ArrayList<>();
            for (long id : copies) {
                moves.add(pool.submit(() -> {
                    start.await();
                    return move(Map.of("ids", List.of(id), "workspace", "target"));
                }));
            }
            Future<MvcTestResult> save = pool.submit(() -> {
                start.await();
                return postJson("/api/prompts", Map.of("workspace", "target", "prompt", "Twin question",
                        "response", ANSWER));
            });
            start.countDown();
            int moved = 0;
            for (Future<MvcTestResult> f : moves) {
                MvcTestResult result = f.get();
                assertThat(result).hasStatusOk();
                moved += ids(result, "$.moved[*].id").size();
            }
            int saved = save.get().getResponse().getStatus();
            assertThat(saved).isIn(200, 201);
            // either the save came first (and every move left its chat where it was) or one move did (and the save
            // found the chat already there)
            assertThat(moved + (saved == 201 ? 1 : 0)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.sql("select count(*) from prompt_entry where workspace_id = ?").param(workspaceId("target"))
                .query(Long.class).single()).isEqualTo(1);
    }
}
