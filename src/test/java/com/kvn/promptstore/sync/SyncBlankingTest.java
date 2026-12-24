package com.kvn.promptstore.sync;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.prompt.PromptService;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * What actually goes over the wire holds no key or password PromptBackup recognises, nor a part of one: not in a title
 * taken from the text (which loses *, _ and backticks and is cut to fit), nor in the tags taken from it. The keys here
 * are made up, and written in parts so that no scanner takes this file for a leak.
 */
class SyncBlankingTest extends ApiTestSupport {

    /** The random part of the made-up keys. */
    private static final String BODY = "Ab3dEf6hIj9kLm2nOp5qRs8tUv1wXy4zBc7d";
    private static final String GITHUB = "ghp" + "_" + BODY;
    private static final String AWS = "AKIA" + "Q7RT2MNB4VCX9ZLK";
    private static final String PASSWORD = "Zq7-Very-Long-Passw0rd-Value-99";
    private static final List<String> KEYS = List.of(GITHUB,
            "github" + "_pat_" + BODY + BODY,
            "sk" + "_live_" + BODY,
            "hf" + "_" + BODY,
            "npm" + "_" + BODY,
            "pbk" + "_" + BODY + "Q1w2E3r");

    private final List<String> bodies = Collections.synchronizedList(new ArrayList<>());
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
            if (path.equals("/api/sync")) {
                bodies.add(body);
            }
            byte[] answer = (path.equals("/api/sync/plan") ? "{}" : "{\"done\":[],\"failed\":[]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        cloud.start();
    }

    @AfterEach
    void forget() {
        if (cloud != null) {
            cloud.stop(0);
        }
        jdbc.sql("delete from sync_sent").update();
        jdbc.sql("delete from sync_setting").update();
    }

    /** Syncs everything and returns what was sent, as one piece of text. */
    private String sent() {
        bodies.clear();
        sync.configure(true, "http://127.0.0.1:" + cloud.getAddress().getPort(), "pbk_x");
        sync.syncNow();
        assertThat(bodies).as("something was sent").isNotEmpty();
        return String.join("\n", bodies);
    }

    private List<JsonNode> items() {
        var items = new ArrayList<JsonNode>();
        bodies.forEach(body -> json.readTree(body).forEach(items::add));
        return items;
    }

    private List<String> titles() {
        return items().stream().map(item -> item.path("title").asString("")).toList();
    }

    private void note(Map<String, Object> more) {
        var body = new java.util.HashMap<String, Object>(Map.of("workspace", "blanking", "notebook", "General"));
        body.putAll(more);
        assertThat(postJson("/api/notes", body).getResponse().getStatus()).isEqualTo(201);
    }

    /** A note as an earlier version of the app, or an edit of its text, may have left it: the title is as given. */
    private void storedNote(String title, String content) {
        note(Map.of("content", content, "title", "to be replaced"));
        jdbc.sql("update note set title = ? where title = 'to be replaced'").params(title).update();
    }

    /**
     * Only the question says it is a password. Once blanked out there, nothing in the chat says so any more, so no copy
     * may be left for the next run to send: not in the answer, not in a later turn, not in the conversation's name.
     */
    @Test
    void afterBlankingOutNoCopyOfThePasswordIsSent() {
        String password = "Kj7#" + "pQ2vXm9a";
        turn("Login fails for " + password, "the db password=" + password + " fails to connect",
                "Try again. " + password + " looks too short.");
        turn("Login fails for " + password, "still failing", "Is " + password + " the right one?");
        assertThat(sent()).doesNotContain(password).contains("[password removed]");

        List<Integer> found = ApiTestSupport.list(get("/api/secrets"), "$.items[*].id");
        assertThat(found).hasSize(1);
        assertThat(postJson("/api/secrets/redact", Map.of("ids", found))).hasStatusOk();

        assertThat(sent()).doesNotContain(password).contains("Is [password removed] the right one?");
    }

    private void turn(String name, String prompt, String response) {
        assertThat(postJson("/api/prompts", Map.of("workspace", "blanking", "conversationId", "c1",
                "conversationTitle", name, "prompt", prompt, "response", response))).hasStatus(201);
    }

    @Test
    void aKeyInTheFirstLineOfANoteIsBlankedInTheTitleTakenFromIt() {
        for (String key : KEYS) {
            note(Map.of("content", "deploy with " + key + " today"));
            note(Map.of("content", "the answer", "sourcePrompt", "is `" + key + "` right?"));
        }
        assertThat(jdbc.sql("select title from note").query(String.class).list())
                .as("the titles here hold the keys without their _").anyMatch(t -> t.contains("ghp" + BODY));

        assertThat(sent()).doesNotContain(BODY.substring(0, 8));
        assertThat(titles()).hasSize(2 * KEYS.size())
                .allSatisfy(title -> assertThat(title).contains("removed]"));
        assertThat(titles()).contains("deploy with [GitHub token removed] today");
    }

    @Test
    void aKeyOrPasswordCutByTheTitlesLengthIsNotSentInPart() {
        note(Map.of("content", "x".repeat(100) + " " + AWS + " and more"));
        note(Map.of("content", "fine", "sourcePrompt", "y".repeat(100) + " " + AWS + " and more"));
        note(Map.of("content", "{\"service\":\"" + "z".repeat(80) + "\",\"password\":\"" + PASSWORD + "\"}"));
        assertThat(jdbc.sql("select title from note").query(String.class).list())
                .as("the titles here end in part of the value").anyMatch(t -> t.endsWith("Zq7-Very-Long…"));

        assertThat(sent()).doesNotContain("AKIAQ7", "Zq7");
    }

    @Test
    void aMysqlPasswordCutByTheTitlesLengthIsNotSentInPart() {
        note(Map.of("content", "please look at why this fails on the staging box since the upgrade of the server last "
                + "week: mysql -h db -p" + PASSWORD + " shop"));
        assertThat(jdbc.sql("select title from note").query(String.class).single())
                .as("the title here ends in part of the value").contains("-pZq7").doesNotContain(PASSWORD);

        assertThat(sent()).doesNotContain("Zq7");
    }

    @Test
    void aTitleStoredWithAKeyIsBlankedThoughTheTextNoLongerHoldsIt() {
        for (String key : KEYS) {
            storedNote("use " + key.replace("_", "") + " here", "rotated since");
        }
        storedNote("x".repeat(100) + " " + AWS.substring(0, 18) + "…", "rotated since");
        storedNote("{\"service\":\"x\",\"password\":\"Zq7-Very-Lo…", "rotated since");
        storedNote("run ghp" + BODY.substring(0, 14) + "…", "rotated since");
        storedNote("DBPASSWORD=Zq7-Very-Lo…", "rotated since");
        storedNote("postgres://app:Zq7-Very-Lo…", "rotated since");

        assertThat(sent()).doesNotContain(BODY.substring(0, 8), "AKIAQ7", "Zq7");
    }

    @Test
    void aTitleSomeoneTypedIsCheckedToo() {
        note(Map.of("title", "token " + GITHUB.replace("_", "") + " (old)", "content", "token " + GITHUB));
        note(Map.of("title", "db " + PASSWORD, "content", "DB_PASSWORD=" + PASSWORD));

        assertThat(sent()).doesNotContain(BODY.substring(0, 8), "Zq7");
        assertThat(titles()).containsExactlyInAnyOrder("token [GitHub token removed] (old)", "db [password removed]");
    }

    @Test
    void aConversationNameCutInTheMiddleOfAKeyIsNotSentInPart() {
        // named after the first question, as an import cuts it; the chat sent holds no key of its own
        postJson("/api/prompts", Map.of("workspace", "blanking", "prompt", "a later question", "response", "a",
                "conversationId", "c1"));
        String name = PromptService.cutConversationTitle("y".repeat(182) + " " + AWS + " tail");
        jdbc.sql("update prompt_entry set conversation_title = ?").params(name).update();
        assertThat(name).contains("AKIAQ7").doesNotContain(AWS).doesNotContain("…");

        assertThat(sent()).doesNotContain("AKIAQ7");
    }

    @Test
    void aConversationsNameIsCheckedAgainstTheQuestionItWasTakenFrom() {
        // only the first chat shows that this is a password; every chat of the conversation carries its name
        postJson("/api/prompts", Map.of("workspace", "blanking", "response", "a", "conversationId", "c3",
                "conversationTitle", "try " + PASSWORD + " on the db", "capturedAt", "2026-12-01T10:00:00Z",
                "prompt", "try " + PASSWORD + " on the db\nDB_PASSWORD=" + PASSWORD));
        postJson("/api/prompts", Map.of("workspace", "blanking", "response", "a", "conversationId", "c3",
                "prompt", "a later question", "capturedAt", "2026-12-01T10:05:00Z"));
        assertThat(jdbc.sql("select count(*) from prompt_entry where conversation_title like 'try %'")
                .query(Long.class).single()).isEqualTo(2);

        assertThat(sent()).doesNotContain("Zq7");
    }

    @Test
    void aPasswordRecognisedInOnePlaceIsBlankedWhereverElseItStands() {
        postJson("/api/prompts", Map.of("workspace", "blanking", "prompt", "DB_PASSWORD=" + PASSWORD,
                "response", "Change " + PASSWORD + " soon.", "conversationId", "c2",
                "conversationTitle", "about " + PASSWORD));
        note(Map.of("content", "password = '" + PASSWORD + "'\nthat is, " + PASSWORD));

        assertThat(sent()).doesNotContain(PASSWORD);
    }

    @Test
    void aPasswordGivenInPassingIsSentNeitherInTheTextNorInTheNameTakenFromIt() {
        String password = "Zq7kT9mP2xLw4";
        List<String> forms = List.of("the db password=%s fails", "host=db user=app password=%s dbname=app",
                "I set password = %s", "the password is %s", "send api_key=%s in the query",
                "curl -u admin:%s https://db.internal", "mysql -p%s", "login: admin / password: %s", "the pw: %s",
                "net use \\\\files\\share %s /user:corp\\alice");
        for (int i = 0; i < forms.size(); i++) {
            String question = forms.get(i).formatted(password);
            postJson("/api/prompts", Map.of("workspace", "blanking", "prompt", question, "response", "a",
                    "conversationId", "f" + i, "conversationTitle", question));
        }

        assertThat(sent()).doesNotContain("Zq7");
        assertThat(items()).hasSize(forms.size()).allSatisfy(item -> {
            assertThat(item.path("prompt").asString()).contains("[", "removed]");
            assertThat(item.path("conversationTitle").asString()).contains("[", "removed]");
        });
    }

    @Test
    void tagsTakenFromTheTextAreNotSentWhenSomethingWasBlanked() {
        String password = "Zebra7quartz";
        postJson("/api/prompts", Map.of("workspace", "blanking", "tags", List.of("chosen"), "response", "a",
                "prompt", "DB_PASSWORD=" + password + "\nwhy does " + password + " fail? " + password));
        assertThat(jdbc.sql("select array_to_string(tags, ',') from prompt_entry").query(String.class).single())
                .as("tagged here with the password").contains("zebra7quartz");

        assertThat(sent().toLowerCase()).doesNotContain("zebra7quartz");
        assertThat(items()).singleElement()
                .satisfies(item -> assertThat(item.path("tags").toString()).isEqualTo("[\"chosen\"]"));
    }

    @Test
    void aPasswordThatIsAnOrdinaryWordLeavesTheWordAndItsTagAlone() {
        postJson("/api/prompts", Map.of("workspace", "blanking", "tags", List.of("postgres"), "conversationId", "c5",
                "conversationTitle", "postgres in compose",
                "prompt", "DATABASE_URL=postgres://postgres:postgres@db:5432/app",
                "response", "image: postgres:17-alpine"));

        sent();

        assertThat(items()).singleElement().satisfies(item -> {
            assertThat(item.path("prompt").asString())
                    .isEqualTo("DATABASE_URL=postgres://postgres:[password removed]@db:5432/app");
            assertThat(item.path("response").asString()).isEqualTo("image: postgres:17-alpine");
            assertThat(item.path("conversationTitle").asString()).isEqualTo("postgres in compose");
            assertThat(item.path("tags").toString()).isEqualTo("[\"postgres\"]");
        });
    }

    @Test
    void whatHoldsNoKeyGoesAsItIs() {
        String longLine = "A long first line about wombats and their burrows, " + "and more of the same, ".repeat(6);
        note(Map.of("content", longLine));
        note(Map.of("content", "# Wombat notes\nThe token: see the vault."));
        String title = jdbc.sql("select title from note order by id limit 1").query(String.class).single();
        List<String> tags = jdbc.sql("select unnest(tags) from note").query(String.class).list();

        sent();

        assertThat(titles()).containsExactlyInAnyOrder(title, "Wombat notes");
        assertThat(items().stream().flatMap(item -> item.path("tags").valueStream()).map(JsonNode::asString).toList())
                .containsExactlyInAnyOrderElementsOf(tags);
    }
}
