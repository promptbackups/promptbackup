package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import com.kvn.promptstore.chatimport.CopilotSession.Problem;
import com.kvn.promptstore.chatimport.CopilotSession.Read;
import com.kvn.promptstore.chatimport.CopilotSession.Turn;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Reading one GitHub Copilot chat session file of VS Code, in both its formats (a .json snapshot, a .jsonl log), into
 * the requests a person sent and Copilot's answers. Every session here is made up.
 */
class CopilotSessionTest {

    private static final Instant MODIFIED = Instant.parse("2026-06-01T12:00:00Z");
    private static final long T0 = Instant.parse("2026-03-01T09:00:00Z").toEpochMilli();

    private static Read read(String name, String text) {
        return CopilotSession.read(text.getBytes(StandardCharsets.UTF_8), name, MODIFIED);
    }

    private static Read ok(String name, String text) {
        Read read = read(name, text);
        assertThat(read.problem()).as("problem").isNull();
        return read;
    }

    /** One request as VS Code writes it: an id, the message, the answer's parts, the model and the times. */
    private static String request(String id, String message, String parts, String extra) {
        return """
                {"requestId":"%s","timestamp":%d,"message":{"text":"%s","parts":[{"kind":"text","text":"%s"}]},\
                "variableData":{"variables":[{"kind":"file","name":"auth.ts","value":{"$mid":1,"path":"/c:/p/auth.ts"}}]},\
                "response":[%s],"modelState":{"value":1,"completedAt":%d}%s}"""
                .formatted(id, T0 + 1000, message, message, parts, T0 + 9000, extra.isEmpty() ? "" : "," + extra)
                .strip();
    }

    private static String markdown(String text) {
        return "{\"value\":\"" + text + "\",\"supportThemeIcons\":false}";
    }

    private static final String TOOL_CALL = """
            {"kind":"toolInvocationSerialized","toolId":"copilot_readFile","invocationMessage":"Reading auth.ts",\
            "pastTenseMessage":{"value":"Read auth.ts"},"isComplete":true,\
            "resultDetails":{"input":"auth.ts","output":[{"value":"FILE CONTENTS: const secret = 1;"}]},\
            "toolSpecificData":{"kind":"input","rawInput":{"content":"FILE CONTENTS AGAIN"}}}""";

    // ---------------------------------------------------------------- .json snapshots

    @Test
    void aVersion3SnapshotKeepsEachRequestAndCopilotsAnswerWithoutToolCallsOrFiles() {
        String file = """
                {"version":3,"requesterUsername":"someone","responderUsername":"GitHub Copilot",
                 "initialLocation":"panel","sessionId":"5b2c0000-0000-4000-8000-000000000001","creationDate":%d,
                 "customTitle":"Login redirect bug",
                 "inputState":{"inputText":"an unsent draft","attachments":[{"value":{"$base64":"AAAA"}}]},
                 "requests":[%s,%s]}"""
                .formatted(T0, request("request_a1", "why does login fail?",
                        markdown("The redirect URL comes from ") + ","
                                + "{\"kind\":\"inlineReference\",\"inlineReference\":{\"uri\":{\"$mid\":1,\"scheme\":"
                                + "\"file\",\"path\":\"/c:/proj/auth.ts\"},\"range\":{\"startLineNumber\":12,"
                                + "\"startColumn\":1,\"endLineNumber\":12,\"endColumn\":9}}}," + markdown(".") + ","
                                + TOOL_CALL + "," + markdown("Fixed it."),
                        "\"result\":{\"details\":\"GPT-4.1 • 1x\",\"metadata\":{\"resolvedModel\":\"gpt-4.1-2025-04-14\","
                                + "\"toolCallRounds\":[{\"response\":\"FILE CONTENTS\"}]}},\"modelId\":\"copilot/auto\""),
                        request("request_a2", "and the tests?", markdown("Run `mvn test`."),
                                "\"modelId\":\"copilot/claude-sonnet-4\""));

        Read read = ok("5b2c0000-0000-4000-8000-000000000001.json", file);

        assertThat(read.session().id()).isEqualTo("5b2c0000-0000-4000-8000-000000000001");
        assertThat(read.session().title()).isEqualTo("Login redirect bug");
        assertThat(read.session().turns()).extracting(Turn::requestId, Turn::prompt, Turn::response, Turn::model)
                .containsExactly(
                        tuple("request_a1", "why does login fail?", "The redirect URL comes from `auth.ts:12`.\n\n"
                                + "Fixed it.", "gpt-4.1-2025-04-14"),
                        tuple("request_a2", "and the tests?", "Run `mvn test`.", "claude-sonnet-4"));
        Turn first = read.session().turns().getFirst();
        assertThat(first.at()).isEqualTo(Instant.ofEpochMilli(T0 + 1000));
        assertThat(first.end()).isEqualTo(Instant.ofEpochMilli(T0 + 9000));
        assertThat(first.inProgress()).isFalse();
        assertThat(read.session().turns()).noneMatch(t -> t.response().contains("FILE CONTENTS"));
        assertThat(read.session().unknownParts()).isZero();
    }

    @Test
    void olderSnapshotsAreRead() {
        // version 1: no version, the message and the answer as plain strings, no times of the turns
        Read v1 = ok("old.json", """
                {"sessionId":"old","creationDate":%d,"requests":[
                 {"requestId":"r1","message":"what is a monad?","response":"A monoid in the category of endofunctors.",
                  "isCanceled":false}]}""".formatted(T0));
        assertThat(v1.session().title()).isNull();
        assertThat(v1.session().turns()).extracting(Turn::prompt, Turn::response, Turn::at, Turn::model)
                .containsExactly(tuple("what is a monad?", "A monoid in the category of endofunctors.",
                        Instant.ofEpochMilli(T0), null));
        // version 2: the title VS Code worked out
        Read v2 = ok("v2.json", """
                {"version":2,"sessionId":"v2","creationDate":%d,"computedTitle":"Monads",
                 "requests":[%s]}""".formatted(T0, request("r1", "hi", markdown("Hello"),
                "\"result\":{\"details\":\"Claude Sonnet 4 • 1x\"}")));
        assertThat(v2.session().title()).isEqualTo("Monads");
        assertThat(v2.session().turns()).extracting(Turn::model).containsExactly("Claude Sonnet 4");
    }

    @Test
    void aSessionIdFallsBackToTheFileNameAndATimeToTheFilesDate() {
        Read read = ok("abc.json", """
                {"version":3,"requests":[{"requestId":"r1","message":{"text":"hi"},"response":[]}]}""");

        assertThat(read.session().id()).isEqualTo("abc");
        assertThat(read.session().turns()).extracting(Turn::at, Turn::response)
                .containsExactly(tuple(MODIFIED, null));
    }

    @Test
    void aSnapshotOfAnUnknownShapeOrANewerVersionIsNeverGuessedAt() {
        assertThat(read("a.json", "{\"version\":4,\"requests\":[]}").problem()).isEqualTo(Problem.UNKNOWN_FORMAT);
        assertThat(read("a.json", "{\"version\":\"3\",\"requests\":[]}").problem()).isEqualTo(Problem.UNKNOWN_FORMAT);
        assertThat(read("a.json", "{\"version\":3,\"requests\":{}}").problem()).isEqualTo(Problem.UNKNOWN_FORMAT);
        assertThat(read("a.json", "{\"version\":3}").problem()).isEqualTo(Problem.UNKNOWN_FORMAT);
        assertThat(read("a.json", "[1,2]").problem()).isEqualTo(Problem.UNKNOWN_FORMAT);
    }

    @Test
    void aDamagedOrEmptySnapshotSaysSo() {
        assertThat(read("a.json", "{\"version\":3,\"requests\":[{\"requestId\"").problem())
                .isEqualTo(Problem.DAMAGED);
        assertThat(read("a.json", "{\"version\":3,\"requests\":[]} trailing").problem()).isEqualTo(Problem.DAMAGED);
        assertThat(read("a.json", "").problem()).isEqualTo(Problem.EMPTY);
        assertThat(read("a.json", " \n").problem()).isEqualTo(Problem.EMPTY);
        assertThat(read("a.txt", "{}").problem()).isEqualTo(Problem.UNKNOWN_FORMAT);
    }

    // ---------------------------------------------------------------- .jsonl logs

    private static String kind0(String requests) {
        return "{\"kind\":0,\"v\":{\"version\":3,\"creationDate\":" + T0 + ",\"initialLocation\":\"panel\","
                + "\"responderUsername\":\"GitHub Copilot\",\"sessionId\":\"log-1\",\"requests\":[" + requests
                + "],\"pendingRequests\":[],\"inputState\":{\"inputText\":\"\"}}}";
    }

    /** A request just sent: no answer yet, still running. */
    private static String sent(String id, String message, long at) {
        return "{\"requestId\":\"" + id + "\",\"timestamp\":" + at + ",\"message\":{\"text\":\"" + message
                + "\",\"parts\":[]},\"variableData\":{\"variables\":[]},\"modelId\":\"copilot/gpt-4.1\","
                + "\"response\":[],\"modelState\":{\"value\":0}}";
    }

    private static String newTurn(String id, String message, long at) {
        return "{\"kind\":2,\"k\":[\"requests\"],\"v\":[" + sent(id, message, at) + "]}";
    }

    private static String done(int turn, long at) {
        return "{\"kind\":1,\"k\":[\"requests\"," + turn + ",\"modelState\"],\"v\":{\"value\":1,\"completedAt\":"
                + at + "}}";
    }

    private static String lines(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    @Test
    void aLogIsReplayedIntoTheChatAsVsCodeLastShowedIt() {
        String log = lines(
                kind0(""),
                newTurn("request_a1", "why does login fail?", T0 + 1000),
                // the answer streams in: a push, then the same part again from index 0 (i), longer
                "{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"v\":[" + markdown("The redirect URL is built") + "]}",
                "{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"i\":0,\"v\":["
                        + markdown("The redirect URL is built from BASE_URL.") + "," + TOOL_CALL + "]}",
                "{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"v\":[" + markdown("Fixed.") + "]}",
                done(0, T0 + 9000),
                "{\"kind\":1,\"k\":[\"requests\",0,\"result\"],\"v\":{\"metadata\":{\"resolvedModel\":\"gpt-4.1-0414\","
                        + "\"toolCallResults\":{\"x\":\"FILE CONTENTS\"}}}}",
                "{\"kind\":1,\"k\":[\"customTitle\"],\"v\":\"Login bug\"}",
                "{\"kind\":1,\"k\":[\"inputState\",\"inputText\"],\"v\":\"a draft\"}",
                newTurn("request_a2", "thanks", T0 + 20_000),
                "{\"kind\":2,\"k\":[\"requests\",1,\"response\"],\"v\":[" + markdown("You're welcome.") + "]}",
                done(1, T0 + 21_000),
                "{\"kind\":3,\"k\":[\"customTitle\"]}",
                "{\"kind\":1,\"k\":[\"customTitle\"],\"v\":\"Login redirect bug\"}");

        Read read = ok("log-1.jsonl", log);

        assertThat(read.session().title()).isEqualTo("Login redirect bug");
        assertThat(read.session().cutShort()).isFalse();
        assertThat(read.session().turns()).extracting(Turn::prompt, Turn::response, Turn::model, Turn::end)
                .containsExactly(
                        tuple("why does login fail?", "The redirect URL is built from BASE_URL.\n\nFixed.", "gpt-4.1-0414",
                                Instant.ofEpochMilli(T0 + 9000)),
                        tuple("thanks", "You're welcome.", "gpt-4.1", Instant.ofEpochMilli(T0 + 21_000)));
    }

    @Test
    void anEditedRequestReplacesTheTurnsItWasSentAgainOverAndAnUndoCutsThem() {
        String log = lines(
                kind0(""),
                newTurn("r1", "first", T0), done(0, T0 + 1),
                newTurn("r2", "second, with a typo", T0 + 10), done(1, T0 + 11),
                newTurn("r3", "third", T0 + 20), done(2, T0 + 21),
                // the second request was edited and sent again: everything from index 1 replaced
                "{\"kind\":2,\"k\":[\"requests\"],\"i\":1,\"v\":[" + sent("r4", "second", T0 + 30) + "]}",
                done(1, T0 + 31),
                newTurn("r5", "fourth", T0 + 40), done(2, T0 + 41),
                // and the last one taken back: only cut, nothing pushed
                "{\"kind\":2,\"k\":[\"requests\"],\"i\":2}");

        Read read = ok("log.jsonl", log);

        assertThat(read.session().turns()).extracting(Turn::requestId, Turn::prompt)
                .containsExactly(tuple("r1", "first"), tuple("r4", "second"));
    }

    @Test
    void aLaterSnapshotStartsTheLogAgain() {
        String log = lines(
                kind0(""), newTurn("r1", "before the compaction", T0), done(0, T0 + 1),
                kind0(request("r9", "after it", markdown("Only this."), "")));

        assertThat(ok("log.jsonl", log).session().turns()).extracting(Turn::prompt, Turn::response)
                .containsExactly(tuple("after it", "Only this."));
    }

    @Test
    void aByteOrderMarkAndALastLineCutShortAreForgiven() {
        String log = "\uFEFF" + lines(kind0(""), newTurn("r1", "hi", T0), done(0, T0 + 5))
                + "{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"v\":[{\"value\":\"Hel";

        Read read = ok("log.jsonl", log);

        assertThat(read.session().cutShort()).isTrue();
        assertThat(read.session().turns()).extracting(Turn::prompt, Turn::response).containsExactly(tuple("hi", null));
    }

    @Test
    void aLogThatCantBeReplayedIsDamaged() {
        // no snapshot to start from
        assertThat(read("a.jsonl", lines(newTurn("r1", "hi", T0))).problem()).isEqualTo(Problem.DAMAGED);
        // a line in the middle that isn't JSON
        assertThat(read("a.jsonl", lines(kind0(""), "{\"kind\":1,", newTurn("r1", "hi", T0))).problem())
                .isEqualTo(Problem.DAMAGED);
        // a broken last line that ends with a line break was written whole: damaged, not cut short
        assertThat(read("a.jsonl", lines(kind0(""), "{\"kind\":1,")).problem()).isEqualTo(Problem.DAMAGED);
        // a path that leads nowhere
        assertThat(read("a.jsonl", lines(kind0(""), done(4, T0))).problem()).isEqualTo(Problem.DAMAGED);
        // a push onto something that isn't a list
        assertThat(read("a.jsonl", lines(kind0(""), "{\"kind\":2,\"k\":[\"sessionId\"],\"v\":[1]}")).problem())
                .isEqualTo(Problem.DAMAGED);
        // a record that isn't an object, or has no kind
        assertThat(read("a.jsonl", lines(kind0(""), "42")).problem()).isEqualTo(Problem.DAMAGED);
        assertThat(read("a.jsonl", lines(kind0(""), "{\"k\":[\"x\"],\"v\":1}")).problem()).isEqualTo(Problem.DAMAGED);
        assertThat(read("a.jsonl", "").problem()).isEqualTo(Problem.EMPTY);
        assertThat(read("a.jsonl", "\n\n").problem()).isEqualTo(Problem.EMPTY);
    }

    @Test
    void aLogInAFormatPromptBackupDoesntKnowIsReportedNotGuessedAt() {
        assertThat(read("a.jsonl", lines(kind0(""), "{\"kind\":7,\"k\":[\"x\"],\"v\":1}")).problem())
                .isEqualTo(Problem.UNKNOWN_FORMAT);
        assertThat(read("a.jsonl", lines("{\"kind\":0,\"v\":{\"version\":9,\"requests\":[]}}")).problem())
                .isEqualTo(Problem.UNKNOWN_FORMAT);
        assertThat(read("a.jsonl", lines("{\"kind\":0,\"v\":[]}")).problem()).isEqualTo(Problem.UNKNOWN_FORMAT);
    }

    // ---------------------------------------------------------------- which turns, which parts

    @Test
    void undoneAndHiddenTurnsAreLeftOutAndAPartlyUndoneOneKeepsWhatVsCodeStillShows() {
        String file = """
                {"version":3,"sessionId":"s","creationDate":%d,"requests":[%s,%s,%s,%s,%s,%s]}""".formatted(T0,
                request("r1", "kept", markdown("Yes."), ""),
                request("r2", "undone", markdown("Gone."), "\"shouldBeRemovedOnSend\":{\"requestId\":\"r2\"}"),
                request("r3", "hidden, the old way", markdown("Gone."), "\"isHidden\":true"),
                request("r4", "hidden from the transcript", markdown("Gone."), "\"hiddenFromTranscript\":true"),
                request("r5", "sent by VS Code itself", markdown("Gone."), "\"requestHiddenFromTranscript\":true"),
                request("r6", "edit two files", markdown("Editing the first.") + ","
                        + "{\"kind\":\"undoStop\",\"id\":\"stop-1\"}," + markdown("Now the second.") + ","
                        + "{\"kind\":\"undoStop\",\"id\":\"stop-2\"}," + markdown("Both done."),
                        "\"shouldBeRemovedOnSend\":{\"requestId\":\"r6\",\"afterUndoStop\":\"stop-2\"}"));

        assertThat(ok("s.json", file).session().turns()).extracting(Turn::prompt, Turn::response)
                .containsExactly(tuple("kept", "Yes."), tuple("edit two files", "Editing the first.Now the second."));
    }

    @Test
    void aTurnStillRunningIsMarkedAndATurnWithoutAMessageIsLeftOut() {
        String file = """
                {"version":3,"sessionId":"s","requests":[%s,%s,%s,{"requestId":"r4"},"not a request"]}""".formatted(
                request("r1", "still running", markdown("Partly"), "").replace("\"value\":1,", "\"value\":0,"),
                request("r2", "waiting for a yes", markdown("May I?"), "").replace("\"value\":1,", "\"value\":4,"),
                request("r3", " ", markdown("Nothing asked"), ""));

        assertThat(ok("s.json", file).session().turns()).extracting(Turn::prompt, Turn::inProgress)
                .containsExactly(tuple("still running", true), tuple("waiting for a yes", true));
    }

    @Test
    void partsPromptBackupDoesntKnowAreCountedAndLeftOut() {
        String file = """
                {"version":3,"sessionId":"s","requests":[%s]}""".formatted(request("r1", "hi",
                markdown("Before") + ",{\"kind\":\"somethingNew\",\"value\":\"not shown\"}," + markdown("after") + ","
                        + "{\"kind\":\"thinking\",\"value\":\"private thoughts\"},{\"kind\":\"anotherNewOne\"}",
                ""));

        Read read = ok("s.json", file);

        assertThat(read.session().turns()).extracting(Turn::response).containsExactly("Before\n\nafter");
        assertThat(read.session().unknownParts()).isEqualTo(2);
    }

    @Test
    void theTextOfAnAnswerFollowsVsCodesOwnRules() {
        String parts = String.join(",",
                markdown("Thrown away"),
                "{\"kind\":\"clearToPreviousToolInvocation\"}",
                markdown("See "),
                "{\"kind\":\"inlineReference\",\"inlineReference\":{\"$mid\":1,\"scheme\":\"https\",\"authority\":"
                        + "\"example.com\",\"path\":\"/docs\",\"external\":\"https://example.com/docs\"}}",
                markdown(", "),
                "{\"kind\":\"inlineReference\",\"inlineReference\":{\"$mid\":1,\"scheme\":\"file\",\"path\":"
                        + "\"/c:/proj/we`ird.ts\"}}",
                markdown(", "),
                "{\"kind\":\"inlineReference\",\"inlineReference\":{\"uri\":{\"scheme\":\"file\",\"path\":"
                        + "\"/c:/proj/a.ts\"},\"range\":{\"startLineNumber\":3,\"endLineNumber\":7}}}",
                markdown(" and "),
                "{\"kind\":\"inlineReference\",\"inlineReference\":{\"name\":\"AuthService\",\"kind\":5,"
                        + "\"location\":{\"uri\":{\"path\":\"/c:/proj/a.ts\"}}}}",
                markdown(".\\n\\n```ts\\n"),
                "{\"kind\":\"codeblockUri\",\"uri\":{\"path\":\"/c:/proj/a.ts\"}}",
                "{\"kind\":\"textEditGroup\",\"uri\":{\"path\":\"/c:/proj/a.ts\"},\"edits\":[[{\"text\":\"CODE\"}]]}",
                markdown("```\\n"),
                "{\"kind\":\"markdownVuln\",\"content\":{\"value\":\"x\"},\"vulnerabilities\":[]}",
                "\"a plain string part\"");

        Read read = ok("s.json", "{\"version\":3,\"sessionId\":\"s\",\"requests\":[" + request("r1", "hi", parts, "")
                + "]}");

        assertThat(read.session().turns().getFirst().response()).isEqualTo("See https://example.com/docs, "
                + "``we`ird.ts``, `a.ts:3-7` and `AuthService`.\n\n```ts\n```\nxa plain string part");
    }

    @Test
    void theModelAndTheTimeComeFromTheBestPlaceThereIs() {
        String file = """
                {"version":3,"sessionId":"s","creationDate":%d,"requests":[
                 {"requestId":"r1","message":{"text":"a"},"responseTimestamp":%d,"modelState":{"value":1,"completedAt":%d},
                  "result":{"details":"GPT-4o"}},
                 {"requestId":"r2","message":{"text":"b"},"modelState":{"value":1,"completedAt":%d},
                  "modelId":"ollama/llama3"},
                 {"requestId":"r3","message":{"text":"c"}}]}""".formatted(T0, T0 + 5, T0 + 9, T0 + 20);

        assertThat(ok("s.json", file).session().turns()).extracting(Turn::model, Turn::at)
                .containsExactly(tuple("GPT-4o", Instant.ofEpochMilli(T0 + 5)),
                        tuple("ollama/llama3", Instant.ofEpochMilli(T0 + 20)),
                        tuple(null, Instant.ofEpochMilli(T0)));
    }

    @Test
    void whatTheImportNeverUsesIsNotKept() {
        // a set inside the draft, which isn't read: no error although it isn't there to set
        String log = lines("{\"kind\":0,\"v\":{\"version\":3,\"sessionId\":\"s\",\"requests\":[]}}",
                "{\"kind\":1,\"k\":[\"inputState\",\"attachments\",0],\"v\":{\"$base64\":\"AAAA\"}}",
                newTurn("r1", "hi", T0),
                "{\"kind\":1,\"k\":[\"requests\",0,\"variableData\",\"variables\",0],\"v\":{\"name\":\"x\"}}",
                "{\"kind\":1,\"k\":[\"requests\",0,\"result\",\"metadata\",\"toolCallRounds\",0],\"v\":{}}",
                done(0, T0 + 1));

        assertThat(ok("s.jsonl", log).session().turns()).extracting(Turn::prompt).containsExactly("hi");
    }
}
