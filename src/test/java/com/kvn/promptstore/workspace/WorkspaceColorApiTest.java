package com.kvn.promptstore.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * A workspace's colour: blue, yellow or red, or none, so that its chats and notes stand apart in a list of several
 * workspaces. The page draws it; the server keeps it, lists it and carries it in backups, and nothing else about the
 * workspace changes with it.
 */
class WorkspaceColorApiTest extends ApiTestSupport {

    private long workspace(String name) {
        return readLong(postJson("/api/workspaces", Map.of("name", name, "description", "my project")), "$.id");
    }

    private MvcTestResult color(long id, String color) {
        Map<String, Object> body = new HashMap<>();
        body.put("color", color);
        return putJson("/api/workspaces/" + id + "/color", body);
    }

    private MvcTestResult noColor(long id) {
        return mvc.delete().uri("/api/workspaces/{id}/color", id).exchange();
    }

    private long idOf(String name) {
        return ((Number) list(get("/api/workspaces"), "$[?(@.name == '" + name + "')].id").get(0)).longValue();
    }

    private Object colorOf(long id) {
        return value(get("/api/workspaces/{id}", id), "$.color");
    }

    private byte[] export() throws Exception {
        MvcTestResult result = mvc.get().uri("/api/backup/export").exchange();
        assertThat(result).hasStatusOk();
        return result.getResponse().getContentAsByteArray();
    }

    private void importBackup(byte[] gz) {
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(gz).exchange()).hasStatusOk();
    }

    @Test
    void aWorkspaceHasNoColourUntilOneIsPickedAndCanGoBackToNone() {
        long id = workspace("shop-api");
        assertThat(colorOf(id)).isNull();

        var blue = color(id, "blue");
        assertThat(blue).hasStatusOk();
        assertThat((String) read(blue, "$.color")).isEqualTo("blue");
        assertThat((String) read(blue, "$.name")).isEqualTo("shop-api");
        assertThat((String) read(blue, "$.description")).as("nothing else changes").isEqualTo("my project");
        assertThat(colorOf(id)).isEqualTo("blue");

        assertThat((String) read(color(id, "red"), "$.color")).isEqualTo("red");
        assertThat(colorOf(id)).isEqualTo("red");

        var none = noColor(id);
        assertThat(none).hasStatusOk();
        assertThat(value(none, "$.color")).isNull();
        assertThat(colorOf(id)).isNull();
        assertThat(noColor(id)).as("none again is fine").hasStatusOk();
    }

    @Test
    void theColourIsReadInAnyCaseAndWithSpacesAround() {
        long id = workspace("shop-api");
        assertThat((String) read(color(id, " Yellow "), "$.color")).isEqualTo("yellow");
    }

    @Test
    void onlyTheThreeColoursAreTaken() throws Exception {
        long id = workspace("shop-api");
        for (String odd : new String[] {"green", "#ff0000", "blue; drop table workspace"}) {
            var refused = color(id, odd);
            assertThat(refused).as(odd).hasStatus(400);
            assertThat(refused.getResponse().getContentAsString()).contains("The colour must be blue, yellow or red");
        }
        var none = color(id, null);
        assertThat(none).hasStatus(400);
        assertThat(none.getResponse().getContentAsString())
                .contains("Pick a colour: blue, yellow or red (or remove the colour)");
        var blank = color(id, " ");
        assertThat(blank).hasStatus(400);
        assertThat(blank.getResponse().getContentAsString()).as("says what to do, as for none")
                .contains("Pick a colour: blue, yellow or red (or remove the colour)");
        assertThat(colorOf(id)).as("refused: no colour set").isNull();
    }

    @Test
    void aWorkspaceThatDoesNotExistIsA404() {
        assertThat(color(9999, "blue")).hasStatus(404);
        assertThat(noColor(9999)).hasStatus(404);
    }

    @Test
    void theListSaysEachWorkspacesColour() {
        long shop = workspace("shop-api");
        workspace("notes");
        color(shop, "blue");

        var list = get("/api/workspaces");
        assertThat(list(list, "$[?(@.name == 'shop-api')].color")).containsExactly("blue");
        assertThat(list(list, "$[?(@.name == 'notes')].color")).containsExactly((Object) null);
    }

    @Test
    void aBackupKeepsTheColoursAndARestoreNeverRepaintsAColourChosenHere() throws Exception {
        long shop = workspace("shop-api");
        long health = workspace("health");
        workspace("notes");
        color(shop, "blue");
        color(health, "red");
        byte[] gz = export();

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(gz);
        var list = get("/api/workspaces");
        assertThat(list(list, "$[?(@.name == 'shop-api')].color")).containsExactly("blue");
        assertThat(list(list, "$[?(@.name == 'health')].color")).containsExactly("red");
        assertThat(list(list, "$[?(@.name == 'notes')].color")).containsExactly((Object) null);

        long shopNow = idOf("shop-api");
        long healthNow = idOf("health");
        color(shopNow, "yellow"); // chosen here since that backup
        noColor(healthNow);       // and this one taken off
        importBackup(gz);
        assertThat(colorOf(shopNow)).as("a colour chosen here stays").isEqualTo("yellow");
        assertThat(colorOf(healthNow)).as("none here: the backup's colour comes back").isEqualTo("red");
    }

    @Test
    void aBackupWithAColourThisVersionDoesNotKnowStillRestores() throws Exception {
        long shop = workspace("shop-api");
        color(shop, "blue");
        String json = new String(new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(export()))
                .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(json).contains("\"color\":\"blue\"");
        byte[] newer = gzip(json.replace("\"color\":\"blue\"", "\"color\":\"teal\""));

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(newer);
        assertThat(list(get("/api/workspaces"), "$[?(@.name == 'shop-api')].color")).containsExactly((Object) null);
    }

    private static byte[] gzip(String json) throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        try (var gz = new java.util.zip.GZIPOutputStream(out)) {
            gz.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }
}
