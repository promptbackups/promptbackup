package com.kvn.promptstore.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.workspace.Workspace;
import com.kvn.promptstore.workspace.WorkspaceService;

/** Known weaknesses from the two code reviews, each pinned by a test. */
class HardeningApiTest extends ApiTestSupport {

    private static Map<String, Object> exchange(String workspace, String prompt) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", "r");
        return body;
    }

    @Test
    void absurdPageNumberGivesAnEmptyPageNot500() {
        postJson("/api/prompts", exchange("alpha", "p"));
        var prompts = get("/api/prompts/search?page=2147483647&size=200");
        assertThat(prompts).hasStatusOk();
        assertThat((List<?>) read(prompts, "$.items")).isEmpty();
        assertThat(readLong(prompts, "$.total")).isEqualTo(1L);

        var notes = get("/api/notes/search?page=2147483647&size=200");
        assertThat(notes).hasStatusOk();
        assertThat((List<?>) read(notes, "$.items")).isEmpty();
    }

    @Test
    void nulCharacterInTextIsAClear400() {
        var prompt = postJson("/api/prompts", exchange("alpha", "before\u0000after"));
        assertThat(prompt).hasStatus(400);
        assertThat((String) read(prompt, "$.detail")).contains("prompt").contains("NUL");

        var note = postJson("/api/notes", Map.of("workspace", "alpha", "content", "x\u0000y"));
        assertThat(note).hasStatus(400);
        assertThat((String) read(note, "$.detail")).contains("NUL");

        // anything else that reaches PostgreSQL with a NUL (here a workspace name) is a 400 too, not a 500
        var workspace = postJson("/api/workspaces", Map.of("name", "a\u0000b"));
        assertThat(workspace).hasStatus(400);
        assertThat((String) read(workspace, "$.detail")).contains("NUL");

        // searches never fail with a 500 either (full-text parsing treats NUL as a separator; others get the 400)
        for (String mode : List.of("fulltext", "fuzzy", "exact", "regex")) {
            var search = get("/api/prompts/search?q={q}&mode={m}", "x\u0000y", mode);
            assertThat(search.getResponse().getStatus()).as(mode).isLessThan(500);
        }
    }

    @Test
    void databaseFailuresBecomeProblemDetails() {
        ApiExceptionHandler handler = getBean(ApiExceptionHandler.class);
        ProblemDetail down = handler.database(new CannotGetJdbcConnectionException("Connection refused"));
        assertThat(down.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
        assertThat(down.getTitle()).isEqualTo("Database unavailable");

        ProblemDetail busy = handler.database(new CannotAcquireLockException("lock timeout"));
        assertThat(busy.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());

        ProblemDetail broken = handler.database(new BadSqlGrammarException("search", "select", new java.sql.SQLException("boom")));
        assertThat(broken.getStatus()).isEqualTo(500);
        assertThat(broken.getTitle()).isEqualTo("Database error");
    }

    @Test
    void workspacePathCanBeClearedAndIsKeptWhenOmitted() {
        long id = readLong(postJson("/api/workspaces", Map.of("name", "alpha", "path", "C:/code/alpha")), "$.id");

        Map<String, Object> keep = new HashMap<>();
        keep.put("name", "alpha");
        keep.put("description", "d");
        assertThat(putJson("/api/workspaces/" + id, keep)).hasStatusOk();
        assertThat((String) read(get("/api/workspaces/{id}", id), "$.path")).isEqualTo("C:/code/alpha");

        assertThat(putJson("/api/workspaces/" + id, Map.of("name", "alpha", "path", ""))).hasStatusOk();
        assertThat((Object) read(get("/api/workspaces/{id}", id), "$.path")).isNull();
    }

    @Test
    void bulkImportWithUnknownWorkspaceIdNamesTheItem() {
        Map<String, Object> bad = exchange(null, "p2");
        bad.put("workspaceId", 999_999);
        var result = postJson("/api/prompts/bulk", Map.of("items", List.of(exchange("alpha", "p1"), bad)));
        assertThat(result).hasStatus(400);
        assertThat((String) read(result, "$.detail")).contains("items[1]");
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isZero();
    }

    @Test
    void resolveConvergesWhenAnotherTransactionCreatesTheSameWorkspace() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(getBean(PlatformTransactionManager.class));
        CountDownLatch inserted = new CountDownLatch(1);
        CompletableFuture<Long> other = CompletableFuture.supplyAsync(() -> tx.execute(status -> {
            long id = jdbc.sql("insert into workspace(name) values ('Race') returning id").query(Long.class).single();
            inserted.countDown();
            try {
                Thread.sleep(700); // resolve() below now blocks on the unique index until this commits
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return id;
        }));
        assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue();

        Workspace resolved = getBean(WorkspaceService.class).resolve(null, "race", null);

        assertThat(resolved.id()).isEqualTo(other.get(10, TimeUnit.SECONDS));
        assertThat(jdbc.sql("select count(*) from workspace").query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void bulkImportsInOppositeOrderDoNotDeadlock() throws Exception {
        Map<String, Object> body1 = Map.of("items", List.of(exchange("one", "a"), exchange("two", "b")));
        Map<String, Object> body2 = Map.of("items", List.of(exchange("two", "c"), exchange("one", "d")));
        for (int round = 0; round < 5; round++) {
            var f1 = CompletableFuture.supplyAsync(() -> postJson("/api/prompts/bulk", body1).getResponse().getStatus());
            var f2 = CompletableFuture.supplyAsync(() -> postJson("/api/prompts/bulk", body2).getResponse().getStatus());
            assertThat(List.of(f1.get(30, TimeUnit.SECONDS), f2.get(30, TimeUnit.SECONDS))).allMatch(s -> s < 300);
        }
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isEqualTo(4L);
    }
}
