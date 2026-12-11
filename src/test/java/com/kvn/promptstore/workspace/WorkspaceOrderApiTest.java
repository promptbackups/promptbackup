package com.kvn.promptstore.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Workspaces in an order of one's own (PBACKUP-7): without one they are listed by name, as before; naming some puts
 * them first and the rest follow as they were; a new workspace goes to the end; "Back to A-Z" forgets the order;
 * archiving and colours work as before; backups carry the order, and a restore never reorders the workspaces arranged
 * here.
 */
class WorkspaceOrderApiTest extends ApiTestSupport {

    private long workspace(String name) {
        MvcTestResult made = postJson("/api/workspaces", Map.of("name", name));
        assertThat(made).hasStatus(201);
        return readLong(made, "$.id");
    }

    private MvcTestResult order(Object ids) {
        Map<String, Object> body = new HashMap<>();
        body.put("order", ids);
        return putJson("/api/workspaces/order", body);
    }

    private MvcTestResult aToZ() {
        return mvc.delete().uri("/api/workspaces/order").exchange();
    }

    /** The workspaces' names, in the sidebar's order. */
    private List<String> names() {
        return list(get("/api/workspaces"), "$[*].name");
    }

    private List<Object> ranks() {
        return list(get("/api/workspaces"), "$[*].listRank");
    }

    @Test
    void withoutAnOrderOfYourOwnTheWorkspacesAreListedByNameAsBefore() {
        workspace("course 10");
        workspace("Beta");
        workspace("alpha");
        workspace("course 9");
        assertThat(names()).containsExactly("alpha", "Beta", "course 9", "course 10");
        assertThat(ranks()).containsOnlyNulls();
        workspace("Aardvark");
        assertThat(names()).as("a new one in its place by name").containsExactly("Aardvark", "alpha", "Beta",
                "course 9", "course 10");
    }

    @Test
    void theNamedWorkspacesComeFirstAndTheRestFollowAsTheyWere() {
        long apples = workspace("Apples");
        long beans = workspace("Beans");
        workspace("Carrots");
        long dill = workspace("Dill");
        long endive = workspace("Endive");

        MvcTestResult set = order(List.of(dill, beans));
        assertThat(set).hasStatusOk();
        assertThat(readLong(set, "$.total")).isEqualTo(5);
        assertThat(names()).containsExactly("Dill", "Beans", "Apples", "Carrots", "Endive");
        assertThat(ranks()).doesNotContainNull();

        assertThat(order(List.of(endive))).hasStatusOk();
        assertThat(names()).as("the rest keep the order made before").containsExactly("Endive", "Dill", "Beans",
                "Apples", "Carrots");
        assertThat(order(List.of(apples, dill, endive, beans))).hasStatusOk();
        assertThat(names()).containsExactly("Apples", "Dill", "Endive", "Beans", "Carrots");
        assertThat(get("/api/workspaces/{id}", apples)).hasStatusOk().bodyJson().extractingPath("$.listRank")
                .isEqualTo(1);
    }

    @Test
    void aNewWorkspaceGoesToTheEndOfYourOrderHoweverItIsMade() {
        long beans = workspace("Beans");
        long apples = workspace("Apples");
        order(List.of(beans, apples));
        workspace("Aardvark");
        assertThat(names()).containsExactly("Beans", "Apples", "Aardvark");

        // made by saving a chat to it, as an AI tool does: each after the last, not by name
        for (String name : List.of("Zebra", "Abacus")) {
            assertThat(postJson("/api/prompts", Map.of("workspace", name, "prompt", "Hi", "response", "Hello",
                    "source", "claude-code-mcp"))).hasStatus(201);
        }
        assertThat(names()).containsExactly("Beans", "Apples", "Aardvark", "Zebra", "Abacus");
    }

    @Test
    void aDeletedWorkspaceLeavesTheOthersInTheirOrder() {
        long apples = workspace("Apples");
        long beans = workspace("Beans");
        long carrots = workspace("Carrots");
        order(List.of(carrots, apples, beans));
        assertThat(mvc.delete().uri("/api/workspaces/{id}", apples).exchange()).hasStatus(204);
        assertThat(names()).containsExactly("Carrots", "Beans");
        workspace("Dill");
        assertThat(names()).containsExactly("Carrots", "Beans", "Dill");
    }

    @Test
    void backToAToZForgetsTheOrder() {
        long apples = workspace("Apples");
        long beans = workspace("Beans");
        order(List.of(beans, apples));
        MvcTestResult back = aToZ();
        assertThat(back).hasStatusOk();
        assertThat(readLong(back, "$.total")).isEqualTo(2);
        assertThat(names()).containsExactly("Apples", "Beans");
        assertThat(ranks()).containsOnlyNulls();
        workspace("Aardvark");
        assertThat(names()).as("a new one in its place by name again").containsExactly("Aardvark", "Apples", "Beans");
        assertThat(aToZ()).as("again: nothing to forget").hasStatusOk();
    }

    @Test
    void anOrderNamesEachWorkspaceOnce() {
        long apples = workspace("Apples");
        long beans = workspace("Beans");
        assertThat(order(List.of(apples, 999_999))).hasStatus(404);
        assertThat(order(List.of(apples, beans, apples))).hasStatus(400);
        assertThat(order(List.of())).hasStatus(400);
        assertThat(putJson("/api/workspaces/order", Map.of())).hasStatus(400);
        assertThat(order(LongStream.rangeClosed(1, 10_001).boxed().toList())).hasStatus(400);
        assertThat(names()).as("nothing changed").containsExactly("Apples", "Beans");
        assertThat(ranks()).containsOnlyNulls();
    }

    @Test
    void archivedWorkspacesAndColoursWorkAsBefore() {
        long apples = workspace("Apples");
        long beans = workspace("Beans");
        long carrots = workspace("Carrots");
        assertThat(putJson("/api/workspaces/" + beans + "/color", Map.of("color", "red"))).hasStatusOk();
        assertThat(mvc.put().uri("/api/workspaces/{id}/archive", apples).exchange()).hasStatusOk();
        order(List.of(carrots, beans));
        assertThat(names()).as("an archived one keeps a place too").containsExactly("Carrots", "Beans", "Apples");
        assertThat(mvc.delete().uri("/api/workspaces/{id}/archive", apples).exchange()).hasStatusOk();
        assertThat(names()).containsExactly("Carrots", "Beans", "Apples");
        assertThat(list(get("/api/workspaces"), "$[*].color")).containsExactly(null, "red", null);
        assertThat(list(get("/api/workspaces"), "$[*].archivedAt")).containsOnlyNulls();
    }

    @Test
    void aBackupKeepsTheOrderAndARestoreNeverReordersOneMadeHere() {
        long apples = workspace("Apples");
        long beans = workspace("Beans");
        long carrots = workspace("Carrots");
        order(List.of(carrots, apples, beans));
        workspace("Dill");
        byte[] gz = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(gz);
        assertThat(names()).as("into an empty database").containsExactly("Carrots", "Apples", "Beans", "Dill");

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        workspace("Zucchini");
        workspace("Asparagus");
        importBackup(gz);
        assertThat(names()).as("into a database without an order: the file's, then the others by name")
                .containsExactly("Carrots", "Apples", "Beans", "Dill", "Asparagus", "Zucchini");

        Map<String, Long> ids = new HashMap<>();
        List<Object> listed = list(get("/api/workspaces"), "$[*].id");
        List<String> named = names();
        for (int i = 0; i < named.size(); i++) {
            ids.put(named.get(i), ((Number) listed.get(i)).longValue());
        }
        // Carrots and Apples come back: Carrots was made after Apples (the file lists them so) but placed before it
        for (String gone : List.of("Apples", "Carrots")) {
            assertThat(mvc.delete().uri("/api/workspaces/{id}", ids.get(gone)).exchange()).hasStatus(204);
        }
        order(List.of(ids.get("Zucchini"), ids.get("Beans"), ids.get("Dill")));
        assertThat(names()).containsExactly("Zucchini", "Beans", "Dill", "Asparagus");
        importBackup(gz);
        assertThat(names()).as("the order made here stays; the ones the file brings back follow, in the file's order")
                .containsExactly("Zucchini", "Beans", "Dill", "Asparagus", "Carrots", "Apples");
    }

    @Test
    void anOlderBackupWithoutAnOrderChangesNothingHere() {
        long apples = workspace("Apples");
        long beans = workspace("Beans");
        byte[] gz = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();
        order(List.of(beans, apples));
        workspace("Carrots");
        jdbc.sql("delete from workspace where name = 'Apples'").update();

        importBackup(gz); // made before there was an order: no listRank in it
        assertThat(names()).containsExactly("Beans", "Carrots", "Apples");
    }

    @Test
    void aiToolsListTheWorkspacesInTheSameOrder() {
        long apples = workspace("Apples");
        long beans = workspace("Beans");
        order(List.of(beans, apples));
        WorkspaceService service = getBean(WorkspaceService.class);
        assertThat(service.list()).extracting(Workspace::name).containsExactly("Beans", "Apples");
    }

    @Test
    void fiveHundredWorkspacesAreOrderedQuickly() {
        jdbc.sql("insert into workspace(name) select 'ws ' || n from generate_series(1, 500) n").update();
        List<Object> ids = new ArrayList<>(list(get("/api/workspaces"), "$[*].id"));
        java.util.Collections.reverse(ids);
        long best = Long.MAX_VALUE;
        for (int round = 0; round < 3; round++) {
            if (round > 0) {
                java.util.Collections.reverse(ids); // a new order each round: reversed, as listed, reversed
            }
            long start = System.nanoTime();
            assertThat(order(ids)).hasStatusOk();
            best = Math.min(best, (System.nanoTime() - start) / 1_000_000);
        }
        assertThat(names().getFirst()).isEqualTo("ws 500");
        assertThat(best).as("ms to put 500 workspaces in order").isLessThan(1000);
    }

    private void importBackup(byte[] gz) {
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange()).hasStatusOk();
    }
}
