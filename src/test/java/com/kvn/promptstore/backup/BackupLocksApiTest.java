package com.kvn.promptstore.backup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.backup.BackupDocument.ImportResult;
import com.kvn.promptstore.prompt.MoveResult;
import com.kvn.promptstore.prompt.PromptInput;
import com.kvn.promptstore.prompt.PromptMover;
import com.kvn.promptstore.prompt.PromptService;
import com.kvn.promptstore.trash.TrashService;

/**
 * Restores of any number of chats (PBACKUP-30): a restore took one PostgreSQL advisory lock per chat and held them all
 * until it ended, and PostgreSQL's lock table ran out (64 per connection by default; with its spare memory, 12,968
 * advisory locks fit in one transaction of a default postgres:17-alpine, 13,046 don't): "out of shared memory", said
 * as "the database is not reachable". It now holds one per workspace; saves, moves and other
 * restores meanwhile wait for it, never make a chat twice, and never wait for each other in a circle.
 */
class BackupLocksApiTest extends ApiTestSupport {

    /** More chats than one transaction can lock one by one in a default PostgreSQL 17. */
    private static final int MORE_THAN_LOCKS = 20_000;
    private static final int MANY = 8_000;

    /** An export of {@code chats} chats, spread over these workspaces (in this order in the file). */
    private static byte[] export(int chats, String... workspaces) throws IOException {
        return export(chats, false, workspaces);
    }

    /** The same; {@code highlighted}: each chat with a highlight in its answer. */
    private static byte[] export(int chats, boolean highlighted, String... workspaces) throws IOException {
        StringBuilder doc = new StringBuilder("{\"format\":\"promptbackup-export\",\"version\":2,\"workspaces\":[");
        for (int w = 0; w < workspaces.length; w++) {
            doc.append(w == 0 ? "" : ",").append("{\"id\":").append(w + 1).append(",\"name\":\"").append(workspaces[w])
                    .append("\"}");
        }
        doc.append("],\"prompts\":[");
        for (int i = 0; i < chats; i++) {
            doc.append(i == 0 ? "" : ",").append("{\"id\":").append(i + 1).append(",\"workspaceId\":")
                    .append(i % workspaces.length + 1).append(",\"prompt\":\"question ").append(i)
                    .append("\",\"response\":\"answer ").append(i).append("\"}");
        }
        doc.append("]");
        if (highlighted) {
            doc.append(",\"highlights\":[");
            for (int i = 0; i < chats; i++) {
                doc.append(i == 0 ? "" : ",").append("{\"id\":").append(i + 1).append(",\"promptId\":").append(i + 1)
                        .append(",\"field\":\"response\",\"quote\":\"answer\",\"position\":0}");
            }
            doc.append("]");
        }
        doc.append("}");
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(packed)) {
            gz.write(doc.toString().getBytes(StandardCharsets.UTF_8));
        }
        return packed.toByteArray();
    }

    private MvcTestResult importBytes(byte[] body) {
        return mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(body).exchange();
    }

    private ImportResult restore(byte[] backup) {
        return getBean(BackupService.class).restore(() -> new ByteArrayInputStream(backup), Long.MAX_VALUE,
                getBean(BackupFiles.class).scratch());
    }

    private long chats() {
        return jdbc.sql("select count(*) from prompt_entry").query(Long.class).single();
    }

    @Test
    void aBackupOfMoreChatsThanPostgresCanLockIsRestoredAndRestoredAgain() throws Exception {
        byte[] backup = export(MORE_THAN_LOCKS, "first", "second", "third");

        MvcTestResult restored = importBytes(backup);

        assertThat(restored).as("the database said \"out of shared memory\" (503)").hasStatusOk();
        assertThat(readLong(restored, "$.promptsImported")).isEqualTo(MORE_THAN_LOCKS);
        assertThat(chats()).isEqualTo(MORE_THAN_LOCKS);
        MvcTestResult again = importBytes(backup); // every chat there already: merged into, not added
        assertThat(again).hasStatusOk();
        assertThat(readLong(again, "$.promptsSkipped")).isEqualTo(MORE_THAN_LOCKS);
        assertThat(chats()).isEqualTo(MORE_THAN_LOCKS);
    }

    /** The advisory locks this transaction holds once {@code work} is done, just before it commits. */
    private long locksHeldBy(Runnable work) {
        return new TransactionTemplate(getBean(PlatformTransactionManager.class)).execute(status -> {
            work.run();
            return jdbc.sql("select count(*) from pg_locks where locktype = 'advisory' and pid = pg_backend_pid()")
                    .query(Long.class).single();
        });
    }

    @Test
    void everyWriterOfManyChatsTakesALockPerWorkspaceNeverOnePerChat() throws Exception {
        int chats = 300;
        List<PromptInput> items = new ArrayList<>();
        for (int i = 0; i < chats; i++) {
            items.add(new PromptInput("one", null, "question " + i, "answer " + i, null, null, List.of(), null, null,
                    null, null));
        }
        PromptService prompts = getBean(PromptService.class);
        assertThat(locksHeldBy(() -> prompts.bulkImport(items))).as("a bulk import").isLessThan(5);
        List<Long> ids = jdbc.sql("select id from prompt_entry order by id").query(Long.class).list();
        assertThat(ids).hasSize(chats);
        assertThat(locksHeldBy(() -> getBean(PromptMover.class).move(ids, null, "two", false))).as("a move")
                .isLessThan(5);
        assertThat(locksHeldBy(() -> prompts.bulkDelete(ids))).as("a delete").isLessThan(5);
        assertThat(locksHeldBy(() -> getBean(TrashService.class).restore(ids))).as("Recently deleted")
                .isLessThan(5);
        jdbc.sql("TRUNCATE workspace CASCADE").update();
        // each chat with a highlight: those took a lock per chat too (re-review)
        assertThat(locksHeldBy(() -> restore(uncheckedExport(chats)))).as("a restore").isLessThan(5);
        assertThat(chats()).isEqualTo(chats);
        assertThat(jdbc.sql("select count(*) from highlight").query(Long.class).single()).isEqualTo(chats);
    }

    private static byte[] uncheckedExport(int chats) {
        try {
            return export(chats, true, "three");
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Test
    void chatsSavedIntoTheWorkspacesOfARestoreWhileItRunsAreNeverMadeTwice() throws Exception {
        byte[] backup = export(MANY, "busy");
        PromptService prompts = getBean(PromptService.class);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        AtomicBoolean restoring = new AtomicBoolean(true);
        CountDownLatch saving = new CountDownLatch(1);
        try {
            // the same chats as the backup's last ones, saved again and again while it is restored
            Future<Integer> saves = pool.submit(() -> {
                int n = 0;
                while (restoring.get() || n < 50) {
                    int i = MANY - 1 - n % 50;
                    prompts.backup(new PromptInput("busy", null, "question " + i, "answer " + i, null, null,
                            List.of(), null, null, null, null));
                    n++;
                    saving.countDown();
                }
                return n;
            });
            assertThat(saving.await(30, TimeUnit.SECONDS)).isTrue();
            ImportResult result = restore(backup);
            restoring.set(false);
            assertThat(saves.get(60, TimeUnit.SECONDS)).isGreaterThanOrEqualTo(50);
            assertThat(result.promptsImported() + result.promptsSkipped()).isEqualTo(MANY);
        } finally {
            pool.shutdownNow();
        }
        assertThat(chats()).as("each chat once").isEqualTo(MANY);
        assertThat(jdbc.sql("select count(*) from (select 1 from prompt_entry group by workspace_id, content_hash"
                + " having count(*) > 1) twins").query(Long.class).single()).isZero();
    }

    @Test
    void aMoveIntoARestoresWorkspaceAndTwoRestoresOfTheSameWorkspacesNeverWaitForEachOtherInACircle()
            throws Exception {
        // chats in "elsewhere" that the backup also has in "target": moved there while the backup is restored
        PromptService prompts = getBean(PromptService.class);
        List<Long> elsewhere = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            elsewhere.add(prompts.backup(new PromptInput("elsewhere", null, "question " + i, "answer " + i, null, null,
                    List.of(), null, null, null, null)).id());
        }
        byte[] forwards = export(MANY, "target", "other");
        byte[] backwards = export(MANY / 2, "other", "target"); // the same workspaces the other way round
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            CountDownLatch go = new CountDownLatch(1);
            Future<ImportResult> one = pool.submit(() -> {
                go.await();
                return restore(forwards);
            });
            Future<ImportResult> two = pool.submit(() -> {
                go.await();
                return restore(backwards);
            });
            Future<MoveResult> move = pool.submit(() -> {
                go.await();
                return getBean(PromptMover.class).move(elsewhere, null, "target", false);
            });
            go.countDown();
            ImportResult a = one.get(120, TimeUnit.SECONDS); // a deadlock is an error in one of them
            ImportResult b = two.get(120, TimeUnit.SECONDS);
            MoveResult moved = move.get(120, TimeUnit.SECONDS);
            assertThat(a.promptsImported() + a.promptsSkipped()).isEqualTo(MANY);
            assertThat(b.promptsImported() + b.promptsSkipped()).isEqualTo(MANY / 2);
            assertThat(moved.moved().size() + moved.duplicates().size()).isEqualTo(elsewhere.size());
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.sql("select count(*) from (select 1 from prompt_entry group by workspace_id, content_hash"
                + " having count(*) > 1) twins").query(Long.class).single()).isZero();
        // both files' chats once each (the moved ones are among them: moved first, or left as twins)
        assertThat(jdbc.sql("select count(*) from prompt_entry p join workspace w on w.id = p.workspace_id"
                + " where w.name in ('target', 'other')").query(Long.class).single()).isEqualTo(MANY + MANY / 2);
    }

    @Test
    void aChatGptImportFillingInAChatWaitsForARestoreOfItsWorkspace() throws Exception {
        // PBACKUP-15 puts the pictures into a chat it imported before; PBACKUP-30's restore holds the workspace's chats
        PromptService prompts = getBean(PromptService.class);
        java.time.Instant at = java.time.Instant.parse("2026-01-01T00:00:00Z");
        prompts.backup(new PromptInput("ChatGPT", null, "[image not imported]", "This.", "gpt-4o", "chatgpt-export",
                List.of(), "c-1", at, null, null), "chatgpt-export");
        PromptService.Imported earlier = new PromptService.Imported("chatgpt-export", "c-1", "[image not imported]",
                "This.");
        long id = prompts.findImported("ChatGPT", earlier).orElseThrow();
        long workspace = jdbc.sql("select workspace_id from prompt_entry where id = ?").param(id).query(Long.class)
                .single();
        com.kvn.promptstore.support.AdvisoryLocks locks = getBean(com.kvn.promptstore.support.AdvisoryLocks.class);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> restore = pool.submit(() -> new TransactionTemplate(getBean(PlatformTransactionManager.class))
                    .executeWithoutResult(status -> {
                        locks.chatsOf(List.of(workspace)); // as a restore into the workspace holds it
                        held.countDown();
                        try {
                            release.await(60, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
            Future<Boolean> fill = pool.submit(() -> prompts.fillInImported(id, earlier, "A picture", "This."));
            Thread.sleep(1_000);
            assertThat(fill.isDone()).as("filled in while the restore held the workspace").isFalse();
            release.countDown();
            restore.get(30, TimeUnit.SECONDS);
            assertThat(fill.get(30, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(jdbc.sql("select prompt from prompt_entry where id = ?").param(id).query(String.class).single())
                .isEqualTo("A picture");
    }

    @Test
    void aChatGptImportFillingInAChatHoldsTheWorkspaceItWasTakenToMeanwhile() throws Exception {
        // as a move does (0cdda1b): the fill-in reads where its chat is, then holds that workspace; a chat another
        // writer took elsewhere in between was filled in without holding the workspace it is in now
        PromptService prompts = getBean(PromptService.class);
        java.time.Instant at = java.time.Instant.parse("2026-01-01T00:00:00Z");
        prompts.backup(new PromptInput("ChatGPT", null, "[image not imported]", "This.", "gpt-4o", "chatgpt-export",
                List.of(), "c-1", at, null, null), "chatgpt-export");
        prompts.backup(new PromptInput("elsewhere", null, "Something else", "Yes.", null, null, List.of(), null, null,
                null, null));
        PromptService.Imported earlier = new PromptService.Imported("chatgpt-export", "c-1", "[image not imported]",
                "This.");
        long id = prompts.findImported("ChatGPT", earlier).orElseThrow();
        long from = jdbc.sql("select workspace_id from prompt_entry where id = ?").param(id).query(Long.class).single();
        long to = jdbc.sql("select id from workspace where name = 'elsewhere'").query(Long.class).single();
        com.kvn.promptstore.support.AdvisoryLocks locks = getBean(com.kvn.promptstore.support.AdvisoryLocks.class);
        TransactionTemplate tx = new TransactionTemplate(getBean(PlatformTransactionManager.class));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch toHeld = new CountDownLatch(1);
        CountDownLatch letToGo = new CountDownLatch(1);
        try {
            Future<?> holder = pool.submit(() -> tx.executeWithoutResult(status -> { // as a restore into "elsewhere"
                locks.chatsOf(List.of(to));
                toHeld.countDown();
                awaitQuietly(letToGo);
            }));
            assertThat(toHeld.await(10, TimeUnit.SECONDS)).isTrue();
            List<Future<Boolean>> filling = new ArrayList<>();
            tx.executeWithoutResult(status -> { // another writer holds "ChatGPT" and takes the chat to "elsewhere"
                locks.chatsOf(List.of(from));
                filling.add(pool.submit(() -> prompts.fillInImported(id, earlier, "A picture", "This.")));
                waitForALock();
                jdbc.sql("update prompt_entry set workspace_id = ? where id = ?").params(to, id).update();
            });
            Thread.sleep(1_000);
            assertThat(filling.getFirst()).as("filled in while the workspace it is in now was held").isNotDone();
            letToGo.countDown();
            assertThat(filling.getFirst().get(30, TimeUnit.SECONDS)).isTrue();
            holder.get(10, TimeUnit.SECONDS);
        } finally {
            letToGo.countDown();
            pool.shutdownNow();
        }
        assertThat(jdbc.sql("select prompt from prompt_entry where id = ?").param(id).query(String.class).single())
                .isEqualTo("A picture");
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
        java.time.Instant until = java.time.Instant.now().plusSeconds(10);
        while (jdbc.sql("select count(*) from pg_locks where locktype = 'advisory' and not granted")
                .query(Long.class).single() == 0) {
            assertThat(java.time.Instant.now()).as("a transaction waits for a lock").isBefore(until);
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
