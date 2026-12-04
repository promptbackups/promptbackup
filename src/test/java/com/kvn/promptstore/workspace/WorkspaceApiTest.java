package com.kvn.promptstore.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.kvn.promptstore.ApiTestSupport;

class WorkspaceApiTest extends ApiTestSupport {

    @Autowired
    WorkspaceService workspaces;

    @Test
    void findOrCreateIsCaseAndWhitespaceInsensitive() {
        Workspace first = workspaces.findOrCreate(" Prompt-Store ");
        Workspace second = workspaces.findOrCreate("prompt-store");

        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.name()).isEqualTo("Prompt-Store");
        assertThat(jdbc.sql("select count(*) from workspace").query(Long.class).single()).isEqualTo(1L);
    }

    @Test
    void createReturns201AndListsIt() {
        var created = postJson("/api/workspaces", Map.of("name", "alpha", "description", "first"));
        assertThat(created).hasStatus(201);
        assertThat((String) read(created, "$.name")).isEqualTo("alpha");

        var list = get("/api/workspaces");
        assertThat(list).hasStatusOk();
        assertThat((List<String>) read(list, "$[*].name")).containsExactly("alpha");
    }

    @Test
    void createDuplicateReturns409() {
        assertThat(postJson("/api/workspaces", Map.of("name", "alpha"))).hasStatus(201);
        var dup = postJson("/api/workspaces", Map.of("name", "ALPHA"));
        assertThat(dup).hasStatus(409);
        assertThat((String) read(dup, "$.detail")).contains("already exists");
    }

    @Test
    void nameOver255Rejected() {
        assertThat(postJson("/api/workspaces", Map.of("name", "x".repeat(256)))).hasStatus(400);
        assertThat(postJson("/api/workspaces", Map.of("name", "y".repeat(255)))).hasStatus(201);
        assertThat(postJson("/api/prompts", Map.of("workspace", "z".repeat(256), "prompt", "p"))).hasStatus(400);
    }

    @Test
    void getWorkspaceById() {
        long id = readLong(postJson("/api/workspaces", Map.of("name", "alpha", "path", "/src/alpha")), "$.id");
        var got = get("/api/workspaces/{id}", id);
        assertThat(got).hasStatusOk();
        assertThat((String) read(got, "$.name")).isEqualTo("alpha");
        assertThat((String) read(got, "$.path")).isEqualTo("/src/alpha");
        assertThat(get("/api/workspaces/{id}", 9999)).hasStatus(404);
    }

    @Test
    void pathFilledWhenMissingButNeverOverwritten() {
        postJson("/api/workspaces", Map.of("name", "beta"));
        postJson("/api/prompts", Map.of("workspace", "beta", "workspacePath", "/repo/beta", "prompt", "p1"));
        postJson("/api/prompts", Map.of("workspace", "BETA", "workspacePath", "/other", "prompt", "p2"));
        assertThat((String) read(get("/api/workspaces/{id}", workspaces.findByName("beta").orElseThrow().id()), "$.path"))
                .isEqualTo("/repo/beta");
    }

    @Test
    void blankNameReturns400() {
        assertThat(postJson("/api/workspaces", Map.of("name", "   "))).hasStatus(400);
    }

    @Test
    void updateRenamesWorkspace() {
        long id = readLong(postJson("/api/workspaces", Map.of("name", "alpha")), "$.id");
        var updated = putJson("/api/workspaces/" + id, Map.of("name", "beta", "description", "renamed"));
        assertThat(updated).hasStatusOk();
        assertThat((String) read(updated, "$.name")).isEqualTo("beta");
        assertThat((String) read(updated, "$.description")).isEqualTo("renamed");
    }

    @Test
    void deleteUnknownReturns404() {
        assertThat(mvc.delete().uri("/api/workspaces/999").exchange()).hasStatus(404);
    }

    @Test
    void deleteRemovesWorkspaceAndItsContent() {
        long id = readLong(postJson("/api/workspaces", Map.of("name", "alpha")), "$.id");
        insertPromptAndNote(id);

        assertThat(mvc.delete().uri("/api/workspaces/" + id).exchange()).hasStatus(204);
        assertThat(jdbc.sql("select count(*) from prompt_entry").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from note").query(Long.class).single()).isZero();
    }

    @Test
    void listIncludesCounts() {
        long id = readLong(postJson("/api/workspaces", Map.of("name", "alpha")), "$.id");
        postJson("/api/workspaces", Map.of("name", "beta"));
        insertPromptAndNote(id);

        var list = get("/api/workspaces");
        assertThat((List<Integer>) read(list, "$[?(@.name=='alpha')].promptCount")).containsExactly(1);
        assertThat((List<Integer>) read(list, "$[?(@.name=='alpha')].noteCount")).containsExactly(1);
        assertThat((List<Integer>) read(list, "$[?(@.name=='beta')].promptCount")).containsExactly(0);
    }

    private void insertPromptAndNote(long workspaceId) {
        jdbc.sql("insert into prompt_entry(workspace_id, prompt, response, content_hash) values (?, 'p', 'r', 'h')")
                .param(workspaceId).update();
        long notebook = jdbc.sql("insert into notebook(workspace_id, name) values (?, 'General') returning id")
                .param(workspaceId).query(Long.class).single();
        jdbc.sql("insert into note(workspace_id, notebook_id, title, content) values (?, ?, 't', 'c')")
                .params(workspaceId, notebook).update();
    }
}
