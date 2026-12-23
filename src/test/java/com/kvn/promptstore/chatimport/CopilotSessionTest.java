package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import com.kvn.promptstore.chatimport.CopilotSession.Problem;
import com.kvn.promptstore.chatimport.CopilotSession.Read;
import com.kvn.promptstore.chatimport.CopilotSession.Turn;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
        assertThat(first.running()).isFalse();
        assertThat(first.needsInput()).isFalse();
        assertThat(first.typed()).isTrue();
        assertThat(first.truncated()).isFalse();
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
        assertThat(v1.session().title()).as("no title: the first message's first line").isEqualTo("what is a monad?");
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
        assertThat(read("a.json", "{\"version\":3,\"requests\":[{]},\"more\":true}").problem()).isEqualTo(Problem.DAMAGED);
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

    // ---------------------------------------------------------------- files cut short

    /**
     * Wherever a file holding {@code requests} is cut, exactly the requests whose closing brace came before the cut are
     * read, question and answer as in the whole file; with none, the file is damaged.
     */
    private static void assertEveryCutKeepsWhatWasComplete(String name, String file, List<String> requests) {
        List<Turn> whole = ok(name, file).session().turns();
        assertThat(whole).hasSameSizeAs(requests);
        List<Integer> ends = requests.stream().map(request -> file.substring(0, file.indexOf(request) + request.length())
                .getBytes(StandardCharsets.UTF_8).length).toList();
        byte[] bytes = file.getBytes(StandardCharsets.UTF_8);
        for (int at = 1; at < bytes.length; at++) {
            if (bytes[at] == '\n') {
                continue; // exactly a whole line: nothing is cut
            }
            int cut = at;
            int complete = (int) ends.stream().filter(end -> end <= cut).count();
            Read read = CopilotSession.read(Arrays.copyOf(bytes, at), name, MODIFIED);
            if (complete == 0) {
                assertThat(read.problem()).as("cut at %d", at).isEqualTo(Problem.DAMAGED);
                continue;
            }
            assertThat(read.problem()).as("cut at %d", at).isNull();
            assertThat(read.session().turns()).as("cut at %d", at)
                    .extracting(Turn::requestId, Turn::prompt, Turn::response)
                    .containsExactlyElementsOf(whole.stream().limit(complete)
                            .map(t -> tuple(t.requestId(), t.prompt(), t.response())).toList());
            assertThat(read.session().cutShort()).as("cut at %d", at).isTrue();
            assertThat(read.session().partial()).as("cut at %d", at).isTrue();
        }
    }

    @Test
    void aSnapshotCutShortAnywhereKeepsItsCompleteRequests() {
        String first = request("r1", "first \uD83D\uDE00", markdown("One \u00e9."), "");
        String second = request("r2", "second", markdown("Two.") + "," + TOOL_CALL,
                "\"isHidden\":false,\"n\":-1.5e+3,\"z\":null,\"t\":true,\"u\":\"\\u00e9\\n\"");
        String third = request("r3", "third", markdown("Three."), "");
        String file = "{\"version\":3,\"sessionId\":\"s\",\"requests\":[" + first + "," + second + "," + third
                + "],\"customTitle\":\"T\"}";

        assertEveryCutKeepsWhatWasComplete("s.json", file, List.of(first, second, third));
    }

    @Test
    void aLogCutShortAnywhereInItsFirstLineKeepsItsCompleteRequests() {
        String first = request("r1", "first \uD83D\uDE00", markdown("One \u00e9."), "");
        String second = request("r2", "second", markdown("Two."), "");

        assertEveryCutKeepsWhatWasComplete("l.jsonl", lines(kind0(first + "," + second)), List.of(first, second));
    }

    @Test
    void aLogCutInItsFirstLineOrInARequestBeingAddedKeepsTheCompleteRequests() {
        String two = request("r1", "first", markdown("One."), "") + "," + request("r2", "second", markdown("Two."), "");
        String first = kind0(two);
        Read inSnapshot = ok("l.jsonl", first.substring(0, first.indexOf("\"requestId\":\"r2\"") + 30));
        assertThat(inSnapshot.session().cutShort()).isTrue();
        assertThat(inSnapshot.session().partial()).isTrue();
        assertThat(inSnapshot.session().turns()).extracting(Turn::prompt, Turn::response)
                .containsExactly(tuple("first", "One."));

        String push = "{\"kind\":2,\"k\":[\"requests\"],\"v\":[" + request("r3", "third", markdown("Three."), "") + ","
                + request("r4", "fourth", markdown("Four."), "") + "]}";
        String log = lines(first) + push.substring(0, push.indexOf("\"requestId\":\"r4\"") + 30);
        Read inPush = ok("l.jsonl", log);
        assertThat(inPush.session().cutShort()).isTrue();
        assertThat(inPush.session().partial()).as("a log cut after its first line: VS Code's session as it was").isFalse();
        assertThat(inPush.session().turns()).extracting(Turn::prompt).containsExactly("first", "second", "third");
    }

    @Test
    void aRequestWhoseAnswerWasBeingWrittenWhenTheFileWasCutCountsAsStillRunning() {
        String log = lines(kind0(""), newTurn("r1", "hi", T0), done(0, T0 + 5), newTurn("r2", "more", T0 + 10))
                + "{\"kind\":2,\"k\":[\"requests\",1,\"response\"],\"v\":[{\"value\":\"Hel";

        assertThat(ok("l.jsonl", log).session().turns()).extracting(Turn::prompt, Turn::running)
                .containsExactly(tuple("hi", false), tuple("more", true));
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
        // a request VS Code or an extension sent is kept with the answer VS Code shows, marked as not typed
        String file = """
                {"version":3,"sessionId":"s","creationDate":%d,"requests":[%s,%s,%s,%s,%s,%s]}""".formatted(T0,
                request("r1", "kept", markdown("Yes."), ""),
                request("r2", "undone", markdown("Gone."), "\"shouldBeRemovedOnSend\":{\"requestId\":\"r2\"}"),
                request("r3", "hidden, the old way", markdown("Gone."), "\"isHidden\":true"),
                request("r4", "hidden from the transcript", markdown("Gone."), "\"hiddenFromTranscript\":true"),
                request("r5", "sent by VS Code itself", markdown("Shown."), "\"requestHiddenFromTranscript\":true"),
                request("r6", "edit two files", markdown("Editing the first.") + ","
                        + "{\"kind\":\"undoStop\",\"id\":\"stop-1\"}," + markdown("Now the second.") + ","
                        + "{\"kind\":\"undoStop\",\"id\":\"stop-2\"}," + markdown("Both done."),
                        "\"shouldBeRemovedOnSend\":{\"requestId\":\"r6\",\"afterUndoStop\":\"stop-2\"}"));

        assertThat(ok("s.json", file).session().turns()).extracting(Turn::prompt, Turn::response, Turn::typed)
                .containsExactly(tuple("kept", "Yes.", true), tuple("sent by VS Code itself", "Shown.", false),
                        tuple("edit two files", "Editing the first.Now the second.", true));
    }

    @Test
    void aTurnStillRunningIsMarkedAndATurnWithoutAMessageIsLeftOut() {
        String file = """
                {"version":3,"sessionId":"s","requests":[%s,%s,%s,{"requestId":"r4"},"not a request"]}""".formatted(
                request("r1", "still running", markdown("Partly"), "").replace("\"value\":1,", "\"value\":0,"),
                request("r2", "waiting for a yes", markdown("May I?"), "").replace("\"value\":1,", "\"value\":4,"),
                request("r3", " ", markdown("Nothing asked"), ""));

        assertThat(ok("s.json", file).session().turns()).extracting(Turn::prompt, Turn::running, Turn::needsInput)
                .containsExactly(tuple("still running", true, false), tuple("waiting for a yes", false, true));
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

    // ---------------------------------------------------------------- odd data, read without failing

    @Test
    void numbersBeyondWhatALongHoldsAreLeftOutNotFatal() {
        String huge = "99999999999999999999999";
        String request = "{\"requestId\":\"r1\",\"timestamp\":1e300,\"message\":{\"text\":\"hi\"},\"response\":[{\"kind\":"
                + "\"inlineReference\",\"inlineReference\":{\"uri\":{\"path\":\"/a.ts\"},\"range\":{\"startLineNumber\":"
                + huge + ",\"endLineNumber\":-0.5}}}],\"modelState\":{\"value\":" + huge + ",\"completedAt\":" + huge + "}}";
        String session = "{\"version\":3,\"sessionId\":\"s\",\"creationDate\":" + huge + ",\"requests\":[" + request + "]}";

        for (Read read : new Read[] {ok("s.json", session), ok("s.jsonl", lines("{\"kind\":0,\"v\":" + session + "}"))}) {
            assertThat(read.session().turns()).extracting(Turn::prompt, Turn::response, Turn::at, Turn::end,
                    Turn::running).containsExactly(tuple("hi", "`a.ts`", MODIFIED, null, false));
        }
        assertThat(read("s.jsonl", lines("{\"kind\":0,\"v\":{\"version\":" + huge + ",\"requests\":[]}}")).problem())
                .isEqualTo(Problem.UNKNOWN_FORMAT);
        assertThat(read("s.json", "{\"version\":3.0,\"requests\":[]}").problem()).isEqualTo(Problem.UNKNOWN_FORMAT);
    }

    @Test
    void aCancelledAnswerFinishedAboutWhenTheFileWasWrittenMayStillBeRunning() {
        // VS Code before 1.109 wrote a request still running as cancelled, finished at the time it wrote the file
        long written = MODIFIED.toEpochMilli();
        String file = """
                {"version":3,"sessionId":"s","requests":[%s,%s,%s]}""".formatted(
                request("r1", "cancelled long ago", markdown("Part"), "").replace("\"value\":1,", "\"value\":2,"),
                request("r2", "cancelled as the file was written", markdown("Part"), "")
                        .replace("\"value\":1,\"completedAt\":" + (T0 + 9000), "\"value\":2,\"completedAt\":" + (written - 60_000)),
                request("r3", "failed", markdown("Oops"), "").replace("\"value\":1,", "\"value\":3,"));

        assertThat(ok("s.json", file).session().turns()).extracting(Turn::prompt, Turn::running, Turn::needsInput)
                .containsExactly(tuple("cancelled long ago", false, false),
                        tuple("cancelled as the file was written", true, false), tuple("failed", false, false));
    }

    @Test
    void autoIsNotAModelSoTheModelAutoChoseIsTaken() {
        String file = """
                {"version":3,"sessionId":"s","requests":[%s,%s,%s,%s]}""".formatted(
                request("r1", "a", markdown("A"), "\"modelId\":\"copilot/auto\",\"result\":{\"details\":\"Claude Sonnet 4 • 1x\"}"),
                request("r2", "b", "{\"kind\":\"autoModeResolution\",\"resolved\":{\"id\":\"gpt-5-mini\",\"name\":\"GPT-5 mini\"}},"
                        + "{\"kind\":\"autoModeResolution\",\"resolved\":{\"id\":\"claude-haiku-4.5\",\"name\":\"Haiku\"}},"
                        + markdown("B"), "\"modelId\":\"copilot/auto\",\"result\":{\"details\":\"Auto • 0.9x\"}"),
                request("r3", "c", "{\"kind\":\"autoModeResolution\"}," + markdown("C"), "\"modelId\":\"copilot/Auto\""),
                request("r4", "d", markdown("D"), "\"modelId\":\"copilot/gpt-4.1\""));

        assertThat(ok("s.json", file).session().turns()).extracting(Turn::response, Turn::model).containsExactly(
                tuple("A", "Claude Sonnet 4"), tuple("B", "claude-haiku-4.5"), tuple("C", null), tuple("D", "gpt-4.1"));
    }

    @Test
    void aResolvedModelOfAutoIsNoModelEither() {
        String file = """
                {"version":3,"sessionId":"s","requests":[%s,%s,%s]}""".formatted(
                request("r1", "a", markdown("A"), "\"result\":{\"metadata\":{\"resolvedModel\":\"copilot/auto\"},"
                        + "\"details\":\"Claude Sonnet 4 • 1x\"},\"modelId\":\"copilot/auto\""),
                request("r2", "b", markdown("B"), "\"result\":{\"metadata\":{\"resolvedModel\":\"Auto\"}}"),
                request("r3", "c", markdown("C"), "\"result\":{\"metadata\":{\"resolvedModel\":\"copilot/gpt-4.1\"}}"));

        assertThat(ok("s.json", file).session().turns()).extracting(Turn::response, Turn::model).containsExactly(
                tuple("A", "Claude Sonnet 4"), tuple("B", null), tuple("C", "gpt-4.1"));
    }

    @Test
    void aRequestVsCodeOrAnExtensionSentIsKeptAndMarked() {
        String file = """
                {"version":3,"sessionId":"s","customTitle":"Merge","requests":[%s,%s]}""".formatted(
                request("r1", "merge the agent's changes", markdown("Merged."), "\"isSystemInitiated\":true"),
                request("r2", "thanks", markdown("Welcome."), ""));

        Read read = ok("s.json", file);

        assertThat(read.session().turns()).extracting(Turn::prompt, Turn::typed)
                .containsExactly(tuple("merge the agent's changes", false), tuple("thanks", true));
        assertThat(read.session().title()).isEqualTo("Merge");
    }

    @Test
    void withoutATitleTheFirstLineOfTheFirstTypedMessageIsOne() {
        String long_ = "word ".repeat(60);
        String file = """
                {"version":3,"sessionId":"s","requests":[%s,%s]}""".formatted(
                request("r1", "sent by VS Code", markdown("Ok."), "\"isSystemInitiated\":true"),
                request("r2", "\\n  \\r\\n  " + long_ + "\\nsecond line", markdown("Ok."), ""));

        String title = ok("s.json", file).session().title();

        assertThat(title).hasSize(CopilotSession.TITLE_MOST).endsWith("\u2026").startsWith("word word");
        assertThat(CopilotSession.firstLine("  Fix the login\nmore")).isEqualTo("Fix the login");
        assertThat(CopilotSession.firstLine(" \n\t")).isNull();
        assertThat(CopilotSession.firstLine("x".repeat(198) + "\uD83D\uDE00\uD83D\uDE00")).hasSize(199)
                .as("never half an emoji").endsWith("x\u2026");
    }

    @Test
    void aMessageWithANullCharacterNeverNamesTheSession() {
        // that message can't be saved; the session's name mustn't keep its other chats from being saved
        String file = """
                {"version":3,"sessionId":"s","requests":[%s,%s]}""".formatted(
                request("r1", "Why does \\u0000 break it?", markdown("Ok."), ""),
                request("r2", "Fix the parser", markdown("Ok."), ""));

        assertThat(ok("s.json", file).session().title()).isEqualTo("Fix the parser");
    }

    @Test
    void aNullCharacterInADetailLeavesOutThatDetailOnly() {
        // PostgreSQL keeps no U+0000 in a text: the title falls back, the model or folder is left out, the id is the
        // file's name; the chats themselves stay
        String file = """
                {"version":3,"sessionId":"s-\\u0000x","customTitle":"Login \\u0000 bug",
                 "workingDirectory":"file:///c%%3A/work/odd\\u0000","requests":[%s,%s]}""".formatted(
                request("r1", "Fix the parser", markdown("Ok."), "\"result\":{\"metadata\":{\"resolvedModel\":"
                        + "\"gpt\\u0000\"},\"details\":\"GPT-4.1 \\u0000\"},\"modelId\":\"copilot/claude-sonnet-4\""),
                request("r2", "And now?", markdown("Done."), "\"modelId\":\"copilot/gpt-\\u0000\""));

        Read read = ok("s-file.json", file);

        assertThat(read.session().id()).isEqualTo("s-file");
        assertThat(read.session().title()).isEqualTo("Fix the parser");
        assertThat(read.session().workingDirectory()).isNull();
        assertThat(read.session().turns()).extracting(Turn::prompt, Turn::model)
                .containsExactly(tuple("Fix the parser", "claude-sonnet-4"), tuple("And now?", null));
    }

    @Test
    void textVsCodeShortenedWhenSavingIsMarked() {
        String marker = "[VS Code: value truncated for persistence; original 2097152 chars]";
        String file = """
                {"version":3,"sessionId":"s","requests":[%s,%s,%s]}""".formatted(
                request("r1", "paste", markdown(marker), ""),
                request("r2", marker, markdown("Too long to read."), ""),
                request("r3", "fine", markdown("Fine."), ""));

        assertThat(ok("s.json", file).session().turns()).extracting(Turn::prompt, Turn::truncated)
                .containsExactly(tuple("paste", true), tuple(marker, true), tuple("fine", false));
    }

    // ---------------------------------------------------------------- what is read, and how far

    @Test
    void onlyTheFieldsTheImportUsesAreKeptSoLongSkippedTextsCostNothing() {
        // a text over the longest one read, in data the import skips: a tool's output, a field it doesn't know
        String long_ = "x".repeat(CopilotSession.MOST_CHARS + 10);
        String parts = "{\"kind\":\"toolInvocationSerialized\",\"toolSpecificData\":{\"output\":\"" + long_ + "\"}},"
                + "{\"kind\":\"somethingNew\",\"payload\":\"" + long_ + "\"}," + markdown("Done.");
        String json = "{\"version\":3,\"sessionId\":\"s\",\"aNewSessionField\":\"" + long_ + "\",\"requests\":["
                + request("r1", "hi", parts, "\"aNewRequestField\":\"" + long_ + "\"") + "]}";
        assertThat(ok("s.json", json).session().turns()).extracting(Turn::response).containsExactly("Done.");

        String log = lines(kind0(""), newTurn("r1", "hi", T0),
                "{\"kind\":1,\"k\":[\"requests\",0,\"aNewRequestField\"],\"v\":\"" + long_ + "\"}",
                "{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"v\":[{\"kind\":\"toolInvocationSerialized\","
                        + "\"resultDetails\":{\"output\":\"" + long_ + "\"}}," + markdown("Done.") + "]}");
        assertThat(ok("s.jsonl", log).session().turns()).extracting(Turn::response).containsExactly("Done.");

        // the same text in the answer itself: too large for now, said so
        Read tooLong = read("s.json", "{\"version\":3,\"requests\":[" + request("r1", "hi", markdown(long_), "") + "]}");
        assertThat(tooLong.problem()).isEqualTo(Problem.TOO_LARGE);
        assertThat(tooLong.why()).isEqualTo("a text in it is longer than 50,000,000 characters");
    }

    @Test
    void deeplyNestedDataIsReadWhereItIsSkippedAndSaidToBeDamagedWhereItIsKept() {
        String deep = "[".repeat(3000) + "]".repeat(3000);
        String skipped = "{\"version\":3,\"sessionId\":\"s\",\"requests\":[" + request("r1", "hi",
                "{\"kind\":\"toolInvocationSerialized\",\"resultDetails\":" + deep + "}," + markdown("Ok."), "") + "]}";
        assertThat(ok("s.json", skipped).session().turns()).extracting(Turn::response).containsExactly("Ok.");

        String kept = "{\"version\":3,\"sessionId\":\"s\",\"requests\":[" + request("r1", "hi",
                "{\"kind\":\"inlineReference\",\"inlineReference\":" + deep + "}", "") + "]}";
        Read keptDeep = read("s.json", kept);
        assertThat(keptDeep.problem()).isEqualTo(Problem.DAMAGED);
        assertThat(keptDeep.why()).isEqualTo("its data is nested more than 500 levels deep");

        String deeper = "[".repeat(CopilotSession.MOST_NESTING + 1) + "]".repeat(CopilotSession.MOST_NESTING + 1);
        Read tooDeep = read("s.jsonl", lines(kind0(""), "{\"kind\":1,\"k\":[\"requests\",0,\"x\"],\"v\":" + deeper + "}"));
        assertThat(tooDeep.problem()).isEqualTo(Problem.DAMAGED);
        assertThat(tooDeep.why()).isEqualTo("its data is nested more than 100,000 levels deep");
    }

    @Test
    void aFileOnDiskWithAByteOrderMarkAndALastLineCutShortIsRead(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("log.jsonl");
        Files.write(file, ("\uFEFF" + lines(kind0(""), newTurn("r1", "hi", T0), done(0, T0 + 5))
                + "{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"v\":[{\"value\":\"Hel")
                .getBytes(StandardCharsets.UTF_8));

        Read read = CopilotSession.read(file, "log.jsonl", MODIFIED);

        assertThat(read.problem()).isNull();
        assertThat(read.session().cutShort()).isTrue();
        assertThat(read.session().turns()).extracting(Turn::prompt).containsExactly("hi");

        Files.write(file, "\uFEFF".getBytes(StandardCharsets.UTF_8));
        assertThat(CopilotSession.read(file, "log.jsonl", MODIFIED).problem()).isEqualTo(Problem.EMPTY);
    }

    @Test
    void aSessionWithMoreTextInAllThanIsTakenIsTooLargeAndOneWithinItIsRead() {
        String two = request("r1", "hi", markdown("x".repeat(900)), "") + ","
                + request("r2", "hi", markdown("y".repeat(900)), "");
        byte[] json = ("{\"version\":3,\"requests\":[" + two + "]}").getBytes(StandardCharsets.UTF_8);
        byte[] log = lines(kind0(two)).getBytes(StandardCharsets.UTF_8);
        for (byte[] file : List.of(json, log)) {
            String name = file == json ? "s.json" : "s.jsonl";

            assertThat(CopilotSession.read(file, name, MODIFIED, 20_000).session().turns()).hasSize(2);
            Read tooMuch = CopilotSession.read(file, name, MODIFIED, 1_800);
            assertThat(tooMuch.problem()).isEqualTo(Problem.TOO_LARGE);
            assertThat(tooMuch.why()).isEqualTo("its requests and answers hold more than 1,800 characters in all");
        }
    }

    @Test
    void aTurnWhosePromptAndAnswerTogetherPassTheLongestTextIsTooLarge() {
        // each piece is within the longest text read; VS Code joins them into one answer, a blank line between
        String half = "x".repeat(CopilotSession.MOST_CHARS / 2 - 2);
        String within = "{\"version\":3,\"requests\":[" + request("r1", "hi", markdown(half) + "," + TOOL_CALL + ","
                + markdown(half), "") + "]}";
        assertThat(ok("s.json", within).session().turns().getFirst().response().length())
                .isEqualTo(CopilotSession.MOST_CHARS - 2);

        String more = "{\"version\":3,\"requests\":[" + request("r1", "hi!", markdown(half) + "," + TOOL_CALL + ","
                + markdown(half), "") + "]}";
        Read tooLong = read("s.json", more);
        assertThat(tooLong.problem()).isEqualTo(Problem.TOO_LARGE);
        assertThat(tooLong.why()).isEqualTo("a request and its answer hold more than 50,000,000 characters");
    }

    @Test
    void whatALogReplacesDoesntCountTowardsTheMostAndWhatItAddsDoes() {
        String rewrite = "{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"i\":0,\"v\":[" + markdown("z".repeat(900))
                + "]}";
        List<String> grown = new ArrayList<>(List.of(kind0(""), newTurn("r1", "hi", T0)));
        for (int i = 0; i < 50; i++) {
            grown.add(rewrite);
        }
        byte[] rewritten = lines(grown.toArray(String[]::new)).getBytes(StandardCharsets.UTF_8);
        assertThat(CopilotSession.read(rewritten, "l.jsonl", MODIFIED, 5_000).session().turns())
                .extracting(Turn::response).containsExactly("z".repeat(900));

        for (int i = 0; i < 10; i++) {
            grown.add("{\"kind\":2,\"k\":[\"requests\",0,\"response\"],\"v\":[" + markdown("w".repeat(900)) + "]}");
        }
        byte[] added = lines(grown.toArray(String[]::new)).getBytes(StandardCharsets.UTF_8);
        assertThat(CopilotSession.read(added, "l.jsonl", MODIFIED, 5_000).problem()).isEqualTo(Problem.TOO_LARGE);
    }

    @Test
    void theTextOfThinkingAndOtherPartsThatArentTheAnswerIsNeverKept() {
        String long_ = "t".repeat(5_000);
        String parts = "{\"kind\":\"markdownContent\",\"content\":\"Kept.\"},{\"kind\":\"thinking\",\"value\":\"" + long_
                + "\"},{\"content\":\"" + long_ + "\",\"kind\":\"progressTaskSerialized\"}," + markdown("Too.");
        String file = "{\"version\":3,\"requests\":[" + request("r1", "hi", parts, "") + "]}";

        Read read = CopilotSession.read(file.getBytes(StandardCharsets.UTF_8), "s.json", MODIFIED, 9_000);

        assertThat(read.session().turns()).extracting(Turn::response).containsExactly("Kept.\n\nToo.");
    }

    @Test
    void aPathOfManySlashesIsQuickToName() {
        String slashes = "/".repeat(200_000);
        String file = "{\"version\":3,\"sessionId\":\"s\",\"requests\":[" + request("r1", "hi",
                "{\"kind\":\"inlineReference\",\"inlineReference\":{\"scheme\":\"file\",\"path\":\"" + slashes + "x"
                        + slashes + "\"}}", "") + "]}";
        long start = System.nanoTime();
        assertThat(ok("s.json", file).session().turns()).extracting(Turn::response).containsExactly("`x`");
        assertThat((System.nanoTime() - start) / 1_000_000).as("milliseconds").isLessThan(2_000);
    }
}
