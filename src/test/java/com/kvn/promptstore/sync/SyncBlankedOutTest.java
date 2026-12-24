package com.kvn.promptstore.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.secret.BlankedMemory;
import com.kvn.promptstore.support.Text;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Once a key or password is blanked out on this PC, Sync to cloud masks its other copies in all it sends, whichever
 * chat or note they are in, and nothing else on this PC is rewritten. Of the value only a SHA-256 and a length are
 * kept. The values here are made up, and written in parts so that no scanner takes this file for a leak.
 */
class SyncBlankedOutTest extends ApiTestSupport {

    private static final String VALUE = "Kj7#pQ2v" + "Xm9a";
    private static final String PART = "Kj7#pQ2v";

    private final List<String> bodies = Collections.synchronizedList(new ArrayList<>());
    private volatile Runnable whileUploading;
    private HttpServer cloud;

    @Autowired
    SyncService sync;

    @BeforeEach
    void cloud() throws IOException {
        forget();
        cloud = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        cloud.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String reply = "{\"done\":[],\"failed\":[]}";
            if (path.equals("/api/sync/plan")) {
                reply = "{}";
            } else if (path.equals("/api/sync")) {
                bodies.add(body);
                Runnable meanwhile = whileUploading;
                whileUploading = null;
                if (meanwhile != null) {
                    meanwhile.run();
                }
                // everything is taken
                List<String> ids = json.readTree(body).valueStream().map(item -> item.path("id").asString()).toList();
                reply = json.writeValueAsString(Map.of("done", ids, "failed", List.of()));
            }
            byte[] answer = reply.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        cloud.start();
        sync.configure(true, "http://127.0.0.1:" + cloud.getAddress().getPort(), "pbk_x");
    }

    @AfterEach
    void forget() {
        whileUploading = null;
        if (cloud != null) {
            cloud.stop(0);
        }
        jdbc.sql("delete from sync_sent").update();
        jdbc.sql("delete from sync_setting").update();
    }

    /** One run of sync: the chats and notes it posted. */
    private List<JsonNode> run() {
        bodies.clear();
        sync.syncNow();
        return bodies.stream().flatMap(body -> json.readTree(body).valueStream()).toList();
    }

    private void chat(String conversationId, String name, String prompt, String response) {
        var body = new HashMap<String, Object>(Map.of("workspace", "echo", "prompt", prompt, "response", response));
        if (conversationId != null) {
            body.put("conversationId", conversationId);
        }
        if (name != null) {
            body.put("conversationTitle", name);
        }
        assertThat(postJson("/api/prompts", body).getResponse().getStatus()).isEqualTo(201);
    }

    private void note(String content) {
        assertThat(postJson("/api/notes", Map.of("workspace", "echo", "notebook", "General", "content", content))
                .getResponse().getStatus()).isEqualTo(201);
    }

    /** Blanks out every key and password the app lists. */
    private void blankOutAll() {
        List<Integer> ids = list(get("/api/secrets"), "$.items[*].id");
        assertThat(ids).as("something is listed").isNotEmpty();
        assertThat(postJson("/api/secrets/redact", Map.of("ids", ids))).hasStatusOk();
    }

    private List<String> stored(String column, String table) {
        return jdbc.sql("select coalesce(" + column + ", '') from " + table + " order by id").query(String.class).list();
    }

    private static List<String> field(List<JsonNode> items, String name) {
        return items.stream().map(item -> item.path(name).asString("")).toList();
    }

    @Test
    void copiesOfAValueBlankedOutAreMaskedWhereverTheyStand() {
        chat("echo-1", "DB login", "the db password=" + VALUE + " fails to connect",
                "Try again. " + VALUE + " looks too short.");
        chat("echo-2", "DB login again", "password=" + VALUE + "x1", "Try again. " + VALUE + "x1 looks too short.");
        chat("echo-3", "Login fails for " + VALUE + "z2", "the password is " + VALUE + "z2 ok", "ok");
        run();
        List<String> responses = stored("response", "prompt_entry");
        List<String> names = stored("conversation_title", "prompt_entry");

        blankOutAll();
        List<JsonNode> again = run();

        assertThat(again).hasSize(3);
        assertThat(again.toString()).doesNotContain(PART);
        assertThat(field(again, "response")).containsExactlyInAnyOrder(
                "Try again. [secret removed] looks too short.", "Try again. [secret removed] looks too short.", "ok");
        assertThat(field(again, "conversationTitle")).contains("Login fails for [secret removed]");
        assertThat(stored("response", "prompt_entry")).as("not rewritten on this PC").isEqualTo(responses);
        assertThat(stored("conversation_title", "prompt_entry")).isEqualTo(names);
        assertThat(run()).as("nothing more to send").isEmpty();
    }

    @Test
    void aValueWithABracketAfterItIsMaskedWithoutItToo() {
        String value = "Kj7abc" + "123def";
        chat("a", null, "(see https://db.example.com/x?u=1&password=" + value + ") now", "noted");
        chat("b", null, "why does it fail?", "Because " + value + " is too short.");

        blankOutAll();
        List<JsonNode> sent = run();

        assertThat(sent.toString()).doesNotContain(value);
        assertThat(field(sent, "response")).contains("Because [secret removed] is too short.");
    }

    @Test
    void chatsGroupedOnlyByTimeAndNotesAreCoveredAndGoAgainMasked() {
        chat(null, null, "DB_PASSWORD=" + VALUE, "noted");
        chat(null, null, "why does it fail?", "Because " + VALUE + " is too short.");
        note("Rotate " + VALUE + " next week.\n\n`" + VALUE + "` is in the vault.");
        chat(null, null, "an unrelated question", "an unrelated answer");
        assertThat(run().toString()).as("the copies went in clear before anything was blanked out").contains(VALUE);
        List<String> contents = stored("content", "note");

        blankOutAll();
        List<JsonNode> again = run();

        assertThat(again).as("what holds a copy, and the chat blanked out").hasSize(3);
        assertThat(again.toString()).doesNotContain(PART);
        assertThat(field(again, "response")).contains("Because [secret removed] is too short.");
        assertThat(field(again, "content"))
                .contains("Rotate [secret removed] next week.\n\n`[secret removed]` is in the vault.");
        assertThat(field(again, "title")).contains("Rotate [secret removed] next week.");
        assertThat(stored("response", "prompt_entry")).contains("Because " + VALUE + " is too short.");
        assertThat(stored("content", "note")).isEqualTo(contents);
        assertThat(run()).isEmpty();
    }

    @Test
    void aCopySavedAfterwardsIsMaskedToo() {
        chat("a", null, "DB_PASSWORD=" + VALUE, "noted");
        blankOutAll();
        run();

        chat("b", "about " + VALUE, "what was " + VALUE + " again?", "It was " + VALUE + ".");

        assertThat(run().toString()).doesNotContain(PART).contains("It was [secret removed].");
    }

    @Test
    void aBlankOutWhileARunIsUnderWayIsAppliedByTheNextOne() {
        chat("a", null, "DB_PASSWORD=" + VALUE, "noted");
        chat("b", null, "why does it fail?", "Because " + VALUE + " is too short.");
        whileUploading = this::blankOutAll;
        assertThat(run().toString()).contains(VALUE); // on its way when the button was pressed

        List<JsonNode> next = run();

        assertThat(next).isNotEmpty();
        assertThat(next.toString()).doesNotContain(PART).contains("Because [secret removed] is too short.");
        assertThat(run()).isEmpty();
    }

    /** The list of what was blanked out grows with use: a run reads it once, not once for every chat and note. */
    @Test
    void whatWasBlankedOutIsReadOnceInARun() {
        chat("a", null, "DB_PASSWORD=" + VALUE, "noted");
        chat("b", null, "why does it fail?", "Because " + VALUE + " is too short.");
        note("Rotate " + VALUE + " next week.");
        blankOutAll();
        BlankedMemory memory = sync.memory;
        BlankedMemory watched = spy(memory);
        sync.memory = watched;
        try {
            assertThat(run()).hasSize(3);
        } finally {
            sync.memory = memory;
        }

        verify(watched, times(1)).all();
    }

    /** 54 chats go in two requests; the button is pressed while the first is on its way. */
    @Test
    void moreBlankedOutDuringARunIsReadAgainForWhatIsStillToBeRead() {
        chat("key", null, "DB_PASSWORD=" + VALUE, "noted");
        for (int i = 0; i < 53; i++) {
            chat("c" + i, null, "question " + i, "Because " + VALUE + " is too short.");
        }
        whileUploading = this::blankOutAll;

        run();

        assertThat(bodies).hasSize(2);
        // the fifty-first was read before the first request went; those after it, afterwards
        assertThat(json.readTree(bodies.get(1)).valueStream().filter(item -> item.toString().contains(PART)).count())
                .isLessThanOrEqualTo(1);
    }

    @Test
    void aNameCutInTheMiddleOfAValueIsMaskedToo() {
        String start = VALUE.substring(0, 10);
        String longName = "word ".repeat(38) + start; // 200 characters, as an import cuts a name, with no "…"
        assertThat(longName).hasSize(200);
        chat("a", null, "DB_PASSWORD=" + VALUE, "noted");
        chat("b", "Login fails with " + start + "…", "a question", "an answer");
        chat("c", longName, "another question", "another answer");
        note("about nothing");
        jdbc.sql("update note set title = ?").params("Rotate " + VALUE.substring(0, 9) + "…").update();

        blankOutAll();
        List<JsonNode> sent = run();

        assertThat(sent.toString()).doesNotContain(PART);
        assertThat(field(sent, "conversationTitle")).contains("Login fails with [secret removed]…",
                "word ".repeat(38) + "[secret removed]");
        assertThat(field(sent, "title")).contains("Rotate [secret removed]…");
    }

    @Test
    void anOrdinaryWordANameHappensToEndWithIsNotTakenForTheBeginningOfAValue() {
        chat("a", null, "DB_PASSWORD=password-rotation-" + "2024", "noted");
        chat("b", "How do I reset my password…", "how is the password reset?", "Ask for a new password.");
        chat("c", "About password-rotation…", "what is it?", "A password-rotation- job.");

        blankOutAll();

        assertThat(field(run(), "response")).contains("Ask for a new password.", "A password-rotation- job.");
    }

    @Test
    void anOrdinaryWordOrANameInCodeThatWasBlankedOutStaysInTheOtherChats() {
        chat("a", null, "DATABASE_URL=postgres://postgres:postgres@db:5432/app", "noted");
        chat("b", null, "const password = input1.value;", "noted");
        chat("c", "about postgres", "image: postgres:17-alpine", "Read input1.value once; postgres starts.");

        blankOutAll();
        List<JsonNode> sent = run();

        assertThat(jdbc.sql("select count(*) from secret_blanked").query(Long.class).single()).isZero();
        assertThat(field(sent, "prompt")).contains("image: postgres:17-alpine", "const password = [password removed];",
                "DATABASE_URL=postgres://postgres:[password removed]@db:5432/app");
        assertThat(field(sent, "response")).contains("Read input1.value once; postgres starts.");
        assertThat(field(sent, "conversationTitle")).contains("about postgres");
    }

    @Test
    void aTagMadeOfTheValueIsNotSent() {
        chat("a", null, "DB_PASSWORD=" + VALUE, "noted");
        assertThat(postJson("/api/prompts", Map.of("workspace", "echo", "conversationId", "b", "prompt", "a question",
                "response", "an answer", "tags", List.of("chosen", VALUE))).getResponse().getStatus()).isEqualTo(201);

        blankOutAll();
        List<JsonNode> sent = run();

        assertThat(sent.toString().toLowerCase()).doesNotContain(PART.toLowerCase());
        assertThat(sent.stream().map(item -> item.path("tags").toString()).toList()).contains("[\"chosen\"]");
    }

    @Test
    void namesOfWorkspacesAndNotebooksAreMaskedToo() {
        chat("a", null, "DB_PASSWORD=" + VALUE, "noted");
        assertThat(postJson("/api/notes", Map.of("workspace", "ws " + VALUE, "notebook", "nb " + VALUE, "content",
                "x", "model", "m " + VALUE)).getResponse().getStatus()).isEqualTo(201);

        blankOutAll();

        assertThat(run().toString()).doesNotContain(PART).contains("ws [secret removed]", "nb [secret removed]",
                "m [secret removed]");
    }

    @Test
    void onlyAHashAndALengthAreKeptAndNothingForAShortValue() {
        chat("m", null, "mysql -u root -p" + "Ab3$x9" + " shop", "ok");
        chat("n", null, "DB_PASSWORD=" + VALUE, "ok");
        assertThat(list(get("/api/secrets"), "$.items[*].id")).hasSize(2);

        blankOutAll();

        assertThat(jdbc.sql("select fingerprint || ' ' || length from secret_blanked").query(String.class).list())
                .containsExactly(Text.sha256(VALUE) + " " + VALUE.length());
        assertThat(jdbc.sql("select column_name from information_schema.columns where table_name = 'secret_blanked'"
                + " order by column_name").query(String.class).list()).containsExactly("fingerprint", "length");
    }

    /** What a detector's false positive costs: the value listed is blanked; nothing else on this PC changes. */
    @Test
    void blankingOutAFalsePositiveRewritesNothingElseOnThisPc() {
        chat("fp", "the login form", "const password = input1.value;",
                "Use input1.value only once; input1.value is the box.");
        chat("fp", "the login form", "and the handler?", "password = e.target.value reads e.target.value.");
        chat(null, null, "const user = input1.value;", "secret_name: projects/123/secrets/db-password");
        note("form code: input1.value and e.target.value");
        List<Integer> listed = list(get("/api/secrets"), "$.items[*].promptId");
        assertThat(listed).isNotEmpty();
        Map<Long, String> prompts = new HashMap<>();
        Map<Long, String> answers = new HashMap<>();
        jdbc.sql("select id, prompt, response from prompt_entry").query(rs -> {
            prompts.put(rs.getLong(1), rs.getString(2));
            answers.put(rs.getLong(1), rs.getString(3));
        });
        List<String> contents = stored("content", "note");
        List<String> titles = stored("title", "note");

        blankOutAll();

        jdbc.sql("select id, prompt, response from prompt_entry").query(rs -> {
            long id = rs.getLong(1);
            if (!listed.contains((int) id)) {
                assertThat(rs.getString(2)).isEqualTo(prompts.get(id));
                assertThat(rs.getString(3)).isEqualTo(answers.get(id));
            }
        });
        assertThat(jdbc.sql("select prompt from prompt_entry order by id limit 1").query(String.class).single())
                .isEqualTo("const password = [password removed];");
        assertThat(jdbc.sql("select response from prompt_entry order by id limit 1").query(String.class).single())
                .isEqualTo("Use input1.value only once; input1.value is the box.");
        assertThat(stored("content", "note")).isEqualTo(contents);
        assertThat(stored("title", "note")).isEqualTo(titles);
    }

    @Test
    void whatWasBlankedOutTravelsWithABackupAndTheValueDoesNot() throws IOException {
        chat("a", null, "DB_PASSWORD=" + VALUE, "noted");
        chat("b", null, "why does it fail?", "Because " + VALUE + " is too short.");
        blankOutAll();
        MvcTestResult export = get("/api/backup/export");
        assertThat(export).hasStatusOk();
        byte[] file = export.getResponse().getContentAsByteArray();
        JsonNode kept = json.readTree(new GZIPInputStream(new ByteArrayInputStream(file)).readAllBytes())
                .path("blankedSecrets");
        assertThat(kept.toString())
                .isEqualTo("[{\"sha256\":\"" + Text.sha256(VALUE) + "\",\"length\":" + VALUE.length() + "}]");

        jdbc.sql("TRUNCATE workspace, secret_blanked CASCADE").update(); // as on a new PC
        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.parseMediaType("application/gzip"))
                .content(file).exchange()).hasStatusOk();

        assertThat(run().toString()).doesNotContain(PART).contains("Because [secret removed] is too short.");
    }

    @Test
    void aBackupsEntriesThatCannotBeRightAreLeftOut() {
        String file = """
                {"format":"promptbackup-export","version":2,"workspaces":[],"notebooks":[],"prompts":[],"notes":[],
                 "blankedSecrets":[{"sha256":"nope","length":12},{"sha256":"%s","length":3},
                   {"sha256":"%s","length":2000000000},{"sha256":null,"length":12},null,
                   {"sha256":"%s","length":12}]}""".formatted("a".repeat(64), "b".repeat(64), "c".repeat(64));

        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.APPLICATION_JSON)
                .content(file.getBytes(StandardCharsets.UTF_8)).exchange()).hasStatusOk();

        assertThat(jdbc.sql("select fingerprint from secret_blanked").query(String.class).list())
                .containsExactly("c".repeat(64));
    }

    /**
     * Sync hashes a stretch of every kept length at every word of every chat: a made-up file must not make that endless.
     * What is already kept counts towards the most there may be.
     */
    @Test
    void aBackupAddsNoMoreThanSyncCanLookForAndRestoresEverythingElse() throws IOException {
        chat("a", null, "a restored question", "a restored answer");
        ObjectNode file = (ObjectNode) json.readTree(new GZIPInputStream(new ByteArrayInputStream(
                get("/api/backup/export").getResponse().getContentAsByteArray())).readAllBytes());
        ArrayNode entries = file.putArray("blankedSecrets");
        // 300 lengths, then far more values of the first of them
        for (int i = 0; i < 11_000; i++) {
            entries.addObject().put("sha256", "%064x".formatted(i)).put("length", i < 300 ? 10 + i : 10);
        }
        jdbc.sql("TRUNCATE workspace, secret_blanked CASCADE").update();
        jdbc.sql("insert into secret_blanked (fingerprint, length) values (?, 9)").params("f".repeat(64)).update();

        assertThat(mvc.post().uri("/api/backup/import").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(file)).exchange()).hasStatusOk();

        assertThat(jdbc.sql("select count(*) from secret_blanked").query(Long.class).single()).isEqualTo(10_000);
        assertThat(jdbc.sql("select count(distinct length) from secret_blanked").query(Long.class).single())
                .isEqualTo(200);
        // the first 199 lengths are new, the one that was there is the 200th: the 101 after them are refused
        assertThat(jdbc.sql("select max(length) from secret_blanked").query(Integer.class).single()).isEqualTo(208);
        assertThat(stored("response", "prompt_entry")).containsExactly("a restored answer");
    }
}
