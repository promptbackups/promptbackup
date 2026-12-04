package com.kvn.promptstore.notebook;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import com.kvn.promptstore.ApiTestSupport;

class NotebookApiTest extends ApiTestSupport {

    @Test
    void createListRenameDeleteNotebook() {
        var created = postJson("/api/notebooks", Map.of("workspace", "alpha", "name", "Design"));
        assertThat(created).hasStatus(201);
        long id = readLong(created, "$.id");
        assertThat((String) read(created, "$.workspace")).isEqualTo("alpha");
        long ws = readLong(created, "$.workspaceId");

        postJson("/api/notes", Map.of("notebookId", id, "title", "n1", "content", "c1"));
        var list = get("/api/notebooks?workspaceId={ws}", ws);
        assertThat((List<String>) read(list, "$[*].name")).containsExactly("Design");
        assertThat((List<Integer>) read(list, "$[*].noteCount")).containsExactly(1);

        var renamed = putJson("/api/notebooks/" + id, Map.of("name", "Architecture"));
        assertThat(renamed).hasStatusOk();
        assertThat((String) read(renamed, "$.name")).isEqualTo("Architecture");
        assertThat(readLong(renamed, "$.workspaceId")).isEqualTo(ws);

        assertThat(mvc.delete().uri("/api/notebooks/" + id).exchange()).hasStatus(204);
        assertThat(jdbc.sql("select count(*) from note").query(Long.class).single()).isZero();
        assertThat(get("/api/notebooks/{id}", id)).hasStatus(404);
    }

    @Test
    void notebookNameUniquePerWorkspace() {
        assertThat(postJson("/api/notebooks", Map.of("workspace", "alpha", "name", "General"))).hasStatus(201);
        assertThat(postJson("/api/notebooks", Map.of("workspace", "ALPHA", "name", "general"))).hasStatus(409);
        assertThat(postJson("/api/notebooks", Map.of("workspace", "beta", "name", "General"))).hasStatus(201);
        assertThat(postJson("/api/notebooks", Map.of("workspace", "alpha", "name", " "))).hasStatus(400);
        assertThat(postJson("/api/notebooks", Map.of("workspace", "alpha", "name", "n".repeat(256)))).hasStatus(400);
    }

    @Test
    void notebookRequiresWorkspace() {
        assertThat(postJson("/api/notebooks", Map.of("name", "Orphan"))).hasStatus(400);
    }
}
