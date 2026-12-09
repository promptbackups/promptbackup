package com.kvn.promptstore.notebook;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * The order of the notes in a notebook: the last edited first (as always, and the best match first when searching for
 * words), the newest or the oldest written first, or by title with the numbers in a title in number order ("Chapter 2"
 * before "Chapter 10"), so that editing a note no longer moves it. Each notebook keeps its own; a list of several
 * notebooks takes one for the moment. Names elsewhere (notebooks, workspaces, conversations by name) put their numbers
 * in number order too.
 */
class NoteOrderApiTest extends ApiTestSupport {

    private long notebook(String workspace, String name) {
        return readLong(postJson("/api/notebooks", Map.of("workspace", workspace, "name", name)), "$.id");
    }

    private long note(long notebookId, String title, String content) {
        var created = postJson("/api/notes", Map.of("notebookId", notebookId, "title", title, "content", content));
        assertThat(created).hasStatus(201);
        return readLong(created, "$.id");
    }

    private MvcTestResult order(long notebookId, String order) {
        Map<String, Object> body = new HashMap<>();
        body.put("order", order);
        return putJson("/api/notebooks/" + notebookId + "/note-order", body);
    }

    private List<String> titles(String... params) {
        var request = mvc.get().uri("/api/notes/search");
        for (int i = 0; i < params.length; i += 2) {
            request = request.param(params[i], params[i + 1]);
        }
        var result = request.exchange();
        assertThat(result).hasStatusOk();
        return list(result, "$.items[*].title");
    }

    private String orderOf(String notebook) {
        return (String) list(get("/api/notebooks"), "$[?(@.name == '" + notebook + "')].noteOrder").get(0);
    }

    private long idOf(String notebook) {
        return ((Number) list(get("/api/notebooks"), "$[?(@.name == '" + notebook + "')].id").get(0)).longValue();
    }

    private long chat(String title, String conversationId) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", "study");
        body.put("prompt", "question of " + title);
        body.put("response", "answer");
        body.put("conversationId", conversationId);
        body.put("conversationTitle", title);
        return readLong(postJson("/api/prompts", body), "$.id");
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
    void aNotebookShowsTheLastEditedFirstUntilAnotherOrderIsPicked() {
        long id = notebook("study", "Kafka");
        assertThat((String) read(get("/api/notebooks/{id}", id), "$.noteOrder")).isEqualTo("edited");

        var title = order(id, "title");
        assertThat(title).hasStatusOk();
        assertThat((String) read(title, "$.noteOrder")).isEqualTo("title");
        assertThat((String) read(title, "$.name")).as("nothing else changes").isEqualTo("Kafka");
        assertThat(list(get("/api/notebooks"), "$[*].noteOrder")).containsExactly("title");

        assertThat((String) read(order(id, "newest"), "$.noteOrder")).isEqualTo("newest");
        assertThat((String) read(order(id, " Oldest "), "$.noteOrder")).as("any case").isEqualTo("oldest");
        assertThat((String) read(order(id, "edited"), "$.noteOrder")).isEqualTo("edited");
        assertThat(jdbc.sql("select count(*) from notebook where id = ? and note_order is null").param(id)
                .query(Long.class).single()).as("the usual order is kept as none").isEqualTo(1);
    }

    @Test
    void onlyTheFourOrdersAreTaken() throws Exception {
        long id = notebook("study", "Kafka");
        for (String odd : new String[] {"random", "title; drop table note", "a-z"}) {
            var refused = order(id, odd);
            assertThat(refused).as(odd).hasStatus(400);
            assertThat(refused.getResponse().getContentAsString())
                    .contains("The order must be edited, newest, oldest or title");
        }
        for (String none : new String[] {null, " "}) {
            var refused = order(id, none);
            assertThat(refused).hasStatus(400);
            assertThat(refused.getResponse().getContentAsString())
                    .contains("Pick an order: edited, newest, oldest or title");
        }
        assertThat((String) read(get("/api/notebooks/{id}", id), "$.noteOrder")).isEqualTo("edited");
        assertThat(order(9999, "title")).hasStatus(404);
        assertThat(order(9999, "random")).as("not there, whatever the order").hasStatus(404);
    }

    @Test
    void byTitlePutsTheNumbersInATitleInNumberOrder() {
        long story = notebook("study", "Story");
        note(story, "Chapter 10", "end");
        note(story, "chapter 2", "middle");
        note(story, "Part 8", "later");
        note(story, "Chapter 1", "start");
        note(story, "Appendix", "more");
        note(story, "Chapter 2b", "aside");
        note(story, "Part 007", "spy");
        note(story, "Chapter 100", "far");
        String nb = Long.toString(story);

        List<String> byTitle = List.of("Appendix", "Chapter 1", "chapter 2", "Chapter 2b", "Chapter 10", "Chapter 100",
                "Part 007", "Part 8");
        assertThat(titles("notebookId", nb, "order", "title")).isEqualTo(byTitle);
        assertThat(titles("notebookId", nb, "order", "title", "sort", "oldest")).as("the order wins")
                .isEqualTo(byTitle);

        // a list of several notebooks takes an order for the moment
        long ideas = notebook("study", "Ideas");
        note(ideas, "Chapter 3 idea", "x");
        long ws = readLong(get("/api/notebooks/{id}", ideas), "$.workspaceId");
        assertThat(titles("workspaceId", Long.toString(ws), "order", "title"))
                .containsSubsequence("chapter 2", "Chapter 2b", "Chapter 3 idea", "Chapter 10");
    }

    @Test
    void newestAndOldestGoByWhenANoteWasWrittenNotByItsLastEdit() {
        long id = notebook("study", "Log");
        long first = note(id, "first", "one");
        note(id, "second", "two");
        note(id, "third", "three");
        assertThat(putJson("/api/notes/" + first, Map.of("content", "one, edited"))).hasStatusOk();
        String nb = Long.toString(id);

        assertThat(titles("notebookId", nb)).as("the usual order: the last edited first")
                .containsExactly("first", "third", "second");
        assertThat(titles("notebookId", nb, "order", "edited")).containsExactly("first", "third", "second");
        assertThat(titles("notebookId", nb, "order", "newest")).containsExactly("third", "second", "first");
        assertThat(titles("notebookId", nb, "order", "oldest")).containsExactly("first", "second", "third");
    }

    @Test
    void wordsFindTheBestMatchFirstUnlessAnOrderIsPicked() {
        long id = notebook("study", "Kafka");
        note(id, "Zookeeper and Kafka", "kafka brokers, kafka topics and kafka retries");
        note(id, "Apache notes", "one line on kafka");
        String nb = Long.toString(id);

        assertThat(titles("notebookId", nb)).containsExactly("Apache notes", "Zookeeper and Kafka");
        assertThat(titles("notebookId", nb, "q", "kafka")).as("best match first")
                .containsExactly("Zookeeper and Kafka", "Apache notes");
        assertThat(titles("notebookId", nb, "q", "kafka", "order", "edited")).as("the usual order")
                .containsExactly("Zookeeper and Kafka", "Apache notes");
        assertThat(titles("notebookId", nb, "q", "kafka", "order", "title"))
                .containsExactly("Apache notes", "Zookeeper and Kafka");
        assertThat(titles("notebookId", nb, "q", "kafka", "order", "newest"))
                .containsExactly("Apache notes", "Zookeeper and Kafka");
    }

    @Test
    void aSearchWithAnOrderItDoesNotKnowIsRefused() {
        var refused = mvc.get().uri("/api/notes/search").param("order", "random").exchange();
        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail"))
                .isEqualTo("Unknown order \"random\" (use edited, newest, oldest or title)");
    }

    @Test
    void notebooksWorkspacesAndConversationsByNamePutTheirNumbersInNumberOrder() {
        notebook("course 10", "Week 10");
        notebook("course 10", "Week 2");
        notebook("course 10", "week 1");
        notebook("course 9", "General");
        long ws = readLong(get("/api/notebooks/{id}", idOf("Week 2")), "$.workspaceId");

        assertThat(list(get("/api/notebooks?workspaceId={ws}", ws), "$[*].name"))
                .containsExactly("week 1", "Week 2", "Week 10");
        assertThat(list(get("/api/notebooks"), "$[*].name")).containsExactly("General", "week 1", "Week 2", "Week 10");
        assertThat(list(get("/api/workspaces"), "$[*].name")).containsExactly("course 9", "course 10");

        long ten = chat("Kafka part 10", "c10");
        long two = chat("Kafka part 2", "c2");
        long one = chat("kafka part 1", "c1");
        assertThat(list(get("/api/conversations?sort=name"), "$.items[*].firstId"))
                .containsExactly((int) one, (int) two, (int) ten);
    }

    @Test
    void aBackupKeepsEachNotebooksOrderAndARestoreNeverChangesOneChosenHere() throws Exception {
        order(notebook("study", "Story"), "title");
        order(notebook("study", "Log"), "newest");
        notebook("study", "Ideas");
        byte[] gz = export();

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(gz);
        assertThat(orderOf("Story")).isEqualTo("title");
        assertThat(orderOf("Log")).isEqualTo("newest");
        assertThat(orderOf("Ideas")).isEqualTo("edited");

        order(idOf("Story"), "oldest"); // chosen here since that backup
        order(idOf("Log"), "edited");   // and this one back to the usual order
        importBackup(gz);
        assertThat(orderOf("Story")).as("an order chosen here stays").isEqualTo("oldest");
        assertThat(orderOf("Log")).as("the usual order here: the backup's comes back").isEqualTo("newest");
    }

    @Test
    void aBackupWithAnOrderThisVersionDoesNotKnowStillRestores() throws Exception {
        order(notebook("study", "Story"), "title");
        order(notebook("study", "Log"), "newest");
        String json = new String(new GZIPInputStream(new ByteArrayInputStream(export())).readAllBytes(),
                StandardCharsets.UTF_8);
        assertThat(json).contains("\"noteOrder\":\"title\"", "\"noteOrder\":\"newest\"");
        // a newer version's order, and the usual one written out (this version writes none for it)
        byte[] newer = gzip(json.replace("\"noteOrder\":\"title\"", "\"noteOrder\":\"shuffle\"")
                .replace("\"noteOrder\":\"newest\"", "\"noteOrder\":\"edited\""));

        jdbc.sql("TRUNCATE workspace CASCADE").update();
        importBackup(newer);
        assertThat(orderOf("Story")).isEqualTo("edited");
        assertThat(orderOf("Log")).isEqualTo("edited");
    }

    private static byte[] gzip(String json) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var gz = new GZIPOutputStream(out)) {
            gz.write(json.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }
}
