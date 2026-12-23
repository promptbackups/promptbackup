package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class ChatGptExportTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final double T0 = 1_700_000_000.25;

    /** A conversation whose mapping holds a root plus the given nodes, each hung under its parent. */
    private static ObjectNode conversation(String currentNode, ObjectNode... nodes) {
        ObjectNode c = JSON.createObjectNode();
        c.put("id", "conv-1");
        c.put("title", "Kafka retries");
        c.put("create_time", T0 - 60);
        c.put("default_model_slug", "auto");
        ObjectNode mapping = c.putObject("mapping");
        ObjectNode root = mapping.putObject("root");
        root.put("id", "root");
        root.putNull("message");
        root.putNull("parent");
        root.putArray("children");
        for (ObjectNode n : nodes) {
            String id = n.get("id").stringValue();
            mapping.set(id, n);
            ((ArrayNode) mapping.get(n.get("parent").stringValue()).get("children")).add(id);
        }
        if (currentNode != null) {
            c.put("current_node", currentNode);
        }
        return c;
    }

    private static ObjectNode node(String id, String parent, String role, String contentType, Object... parts) {
        ObjectNode n = JSON.createObjectNode();
        n.put("id", id);
        n.put("parent", parent);
        n.putArray("children");
        ObjectNode m = n.putObject("message");
        m.put("id", id);
        m.putObject("author").put("role", role);
        m.put("create_time", T0 + id.hashCode() % 100);
        ObjectNode content = m.putObject("content");
        content.put("content_type", contentType);
        ArrayNode ps = content.putArray("parts");
        for (Object p : parts) {
            if (p instanceof String s) {
                ps.add(s);
            } else {
                ps.add((ObjectNode) p);
            }
        }
        m.put("recipient", "all");
        m.put("weight", 1.0);
        m.putObject("metadata");
        return n;
    }

    private static ObjectNode text(String id, String parent, String role, String text) {
        return node(id, parent, role, "text", text);
    }

    private static ObjectNode image() {
        ObjectNode p = JSON.createObjectNode();
        p.put("content_type", "image_asset_pointer");
        p.put("asset_pointer", "file-service://file-8Vk2");
        p.put("width", 715);
        return p;
    }

    private static ObjectNode meta(ObjectNode node) {
        return (ObjectNode) node.get("message").get("metadata");
    }

    private static ObjectNode message(ObjectNode node) {
        return (ObjectNode) node.get("message");
    }

    @Test
    void recognisesAChatGptConversation() {
        assertThat(ChatGptExport.matches(conversation(null))).isTrue();
        assertThat(ChatGptExport.matches(JSON.createObjectNode().put("uuid", "x"))).isFalse();
    }

    @Test
    void followsTheVisibleBranch() {
        ObjectNode q = text("q1", "root", "user", "How do I retry in Kafka?");
        ObjectNode old = text("a-old", "q1", "assistant", "old answer");
        ObjectNode answer = text("a-new", "q1", "assistant", "Use a retry topic.");
        meta(answer).put("model_slug", "gpt-4o");
        message(q).put("create_time", T0);

        List<ChatExchange> exchanges = ChatGptExport.exchanges(conversation("a-new", q, old, answer));

        assertThat(exchanges).singleElement().satisfies(e -> {
            assertThat(e.prompt()).isEqualTo("How do I retry in Kafka?");
            assertThat(e.response()).isEqualTo("Use a retry topic.");
            assertThat(e.model()).isEqualTo("gpt-4o");
            assertThat(e.at()).isEqualTo(Instant.ofEpochSecond(1_700_000_000L, 250_000_000L));
            assertThat(e.conversationId()).isEqualTo("conv-1");
            assertThat(e.title()).isEqualTo("Kafka retries");
        });
    }

    @Test
    void anEditedQuestionKeepsOnlyTheVersionShown() {
        ObjectNode first = text("q-first", "root", "user", "first wording");
        ObjectNode firstAnswer = text("a-first", "q-first", "assistant", "first answer");
        ObjectNode edited = text("q-edit", "root", "user", "edited wording");
        ObjectNode editedAnswer = text("a-edit", "q-edit", "assistant", "edited answer");

        List<ChatExchange> exchanges = ChatGptExport.exchanges(
                conversation("a-edit", first, firstAnswer, edited, editedAnswer));

        assertThat(exchanges).extracting(ChatExchange::prompt).containsExactly("edited wording");
    }

    @Test
    void skipsHiddenSystemToolAndReasoning() {
        ObjectNode system = text("sys", "root", "system", "You are ChatGPT");
        ObjectNode custom = node("ctx", "sys", "user", "user_editable_context", "I like Java");
        ObjectNode hidden = text("hid", "ctx", "user", "hidden instructions");
        meta(hidden).put("is_visually_hidden_from_conversation", true);
        ObjectNode q = text("q", "hid", "user", "Plot the data");
        ObjectNode thoughts = node("th", "q", "assistant", "thoughts");
        ObjectNode recap = node("rc", "th", "assistant", "reasoning_recap", "Thought for 4s");
        ObjectNode code = node("code", "rc", "assistant", "code");
        message(code).put("recipient", "python");
        ((ObjectNode) message(code).get("content")).put("text", "plt.plot(x)");
        ObjectNode output = node("out", "code", "tool", "execution_output");
        ((ObjectNode) message(output).get("content")).put("text", "<Figure>");
        ObjectNode zeroWeight = text("w0", "out", "assistant", "invisible");
        message(zeroWeight).put("weight", 0.0);
        ObjectNode answer = text("a", "w0", "assistant", "Here is the chart.");

        List<ChatExchange> exchanges = ChatGptExport.exchanges(conversation("a", system, custom, hidden, q, thoughts,
                recap, code, output, zeroWeight, answer));

        assertThat(exchanges).singleElement().satisfies(e -> {
            assertThat(e.prompt()).isEqualTo("Plot the data");
            assertThat(e.response()).isEqualTo("Here is the chart.");
        });
    }

    @Test
    void joinsAMultiPartAnswer() {
        ObjectNode q = text("q", "root", "user", "Search and summarise");
        ObjectNode first = text("a1", "q", "assistant", "Searching first.");
        ObjectNode second = text("a2", "a1", "assistant", "Summary: done.");

        assertThat(ChatGptExport.exchanges(conversation("a2", q, first, second)))
                .singleElement().extracting(ChatExchange::response).isEqualTo("Searching first.\n\nSummary: done.");
    }

    @Test
    void commentaryIsUsedOnlyWhenThereIsNothingElse() {
        ObjectNode q1 = text("q1", "root", "user", "one");
        ObjectNode preamble = text("p1", "q1", "assistant", "Let me look.");
        message(preamble).put("channel", "commentary");
        ObjectNode final1 = text("f1", "p1", "assistant", "Found it.");
        message(final1).put("channel", "final");
        ObjectNode q2 = text("q2", "f1", "user", "two");
        ObjectNode only = text("c2", "q2", "assistant", "Only commentary.");
        message(only).put("channel", "commentary");

        assertThat(ChatGptExport.exchanges(conversation("c2", q1, preamble, final1, q2, only)))
                .extracting(ChatExchange::response).containsExactly("Found it.", "Only commentary.");
    }

    @Test
    void marksImages() {
        ObjectNode q = node("q", "root", "user", "multimodal_text", "look", image());
        ObjectNode call = text("call", "q", "assistant", "{\"prompt\":\"a cat\"}");
        message(call).put("recipient", "dalle.text2im");
        ObjectNode picture = node("pic", "call", "tool", "multimodal_text", image());
        ObjectNode answer = text("a", "pic", "assistant", "Here it is.");

        assertThat(ChatGptExport.exchanges(conversation("a", q, call, picture, answer))).singleElement()
                .satisfies(e -> {
                    assertThat(e.prompt()).isEqualTo("look\n[image not imported]");
                    assertThat(e.response()).isEqualTo("[image not imported]\n\nHere it is.");
                });
    }

    @Test
    void keepsAQuestionWithoutAnswer() {
        ObjectNode q = text("q", "root", "user", "Are you there?");
        assertThat(ChatGptExport.exchanges(conversation("q", q))).singleElement().satisfies(e -> {
            assertThat(e.prompt()).isEqualTo("Are you there?");
            assertThat(e.response()).isNull();
            assertThat(e.model()).isEqualTo("auto");
        });
    }

    @Test
    void withoutCurrentNodeItFollowsTheLastChild() {
        ObjectNode q = text("q", "root", "user", "question");
        ObjectNode a1 = text("a1", "q", "assistant", "first try");
        ObjectNode a2 = text("a2", "q", "assistant", "second try");

        assertThat(ChatGptExport.exchanges(conversation(null, q, a1, a2)))
                .singleElement().extracting(ChatExchange::response).isEqualTo("second try");
    }

    @Test
    void textIsKeptExactly() {
        ObjectNode q = text("q", "root", "user", "  indented\n\ttabs  \n");
        ObjectNode a = text("a", "q", "assistant", "```java\n  int x;\n```\n");
        assertThat(ChatGptExport.exchanges(conversation("a", q, a))).singleElement().satisfies(e -> {
            assertThat(e.prompt()).isEqualTo("  indented\n\ttabs  \n");
            assertThat(e.response()).isEqualTo("```java\n  int x;\n```\n");
        });
    }

    @Test
    void unknownShapesAreIgnoredNotFatal() {
        ObjectNode q = text("q", "root", "user", "question");
        ObjectNode odd = node("odd", "q", "assistant", "something_new");
        ((ArrayNode) message(odd).get("content").get("parts")).addNull().add(42);
        ObjectNode noContent = text("nc", "odd", "assistant", "x");
        message(noContent).remove("content");
        ObjectNode a = text("a", "nc", "assistant", "answer");
        ObjectNode broken = conversation("a", q, odd, noContent, a);
        ((ObjectNode) broken.get("mapping")).putObject("dangling").put("parent", "missing");

        assertThat(ChatGptExport.exchanges(broken)).singleElement().extracting(ChatExchange::response)
                .isEqualTo("answer");
        assertThat(ChatGptExport.exchanges(JSON.createObjectNode().putObject("mapping"))).isEmpty();
        assertThat(ChatGptExport.exchanges(conversation("nowhere", q))).extracting(ChatExchange::prompt)
                .containsExactly("question");
    }

    // ------------------------------------------------------------------ pictures, voice clips and other files

    /** Shows every picture and voice clip as "{kind id alt}", the way a test can read. */
    private static final Function<ChatGptExport.Media, String> ALL = m -> "{" + m.kind() + " " + m.id() + " " + m.alt()
            + "}";
    private static final Function<ChatGptExport.Media, String> NONE = m -> null;

    private static ObjectNode part(String contentType, String pointer) {
        ObjectNode p = JSON.createObjectNode();
        p.put("content_type", contentType);
        p.put("asset_pointer", pointer);
        return p;
    }

    private static ObjectNode attachment(ObjectNode node, String id, String name, String mime) {
        ArrayNode list = meta(node).has("attachments") ? (ArrayNode) meta(node).get("attachments")
                : meta(node).putArray("attachments");
        ObjectNode a = list.addObject();
        a.put("id", id);
        a.put("name", name);
        a.put("mime_type", mime);
        return a;
    }

    private static ChatGptExport.Exchange only(ObjectNode conversation) {
        List<ChatGptExport.Exchange> exchanges = ChatGptExport.read(conversation, ChatGptFiles.NONE);
        assertThat(exchanges).hasSize(1);
        return exchanges.getFirst();
    }

    @Test
    void anUploadedPictureKeepsItsPlaceAndItsNameAndOtherFilesAreListedByName() {
        ObjectNode q = node("q", "root", "user", "multimodal_text",
                part("image_asset_pointer", "sediment://file_00000000aad871f49969859f2bccd6cb"), "what is this?");
        attachment(q, "file_00000000aad871f49969859f2bccd6cb", "IMG_7897.JPG", "image/jpeg");
        attachment(q, "file-Pdf1", "report.pdf", "application/pdf");
        ObjectNode a = text("a", "q", "assistant", "A kite.");

        ChatGptExport.Exchange e = only(conversation("a", q, a));

        assertThat(e.media()).singleElement().satisfies(m -> {
            assertThat(m.kind()).isEqualTo(ChatGptExport.Kind.PICTURE);
            assertThat(m.id()).isEqualTo("file_00000000aad871f49969859f2bccd6cb");
            assertThat(m.alt()).isEqualTo("IMG_7897.JPG");
            assertThat(m.name()).isEqualTo("IMG_7897.JPG");
            assertThat(m.type()).isEqualTo("image/jpeg");
        });
        assertThat(e.pointsAtFiles()).isTrue();
        String id = "file_00000000aad871f49969859f2bccd6cb";
        assertThat(e.render(ChatGptExport.Version.FULL, ALL).prompt())
                .isEqualTo("{PICTURE " + id + " IMG_7897.JPG}\n\nwhat is this?\n[file not imported: report.pdf]");
        assertThat(e.render(ChatGptExport.Version.FILLED_IN, ALL).prompt())
                .isEqualTo("{PICTURE " + id + " IMG_7897.JPG}\n\nwhat is this?");
        assertThat(e.render(ChatGptExport.Version.EARLIER, ALL).prompt())
                .isEqualTo("[image not imported]\nwhat is this?");
        assertThat(e.render(ChatGptExport.Version.FULL, NONE).prompt())
                .isEqualTo("[image not imported]\nwhat is this?\n[file not imported: report.pdf]");
        assertThat(e.render(ChatGptExport.Version.FULL, ALL).response()).isEqualTo("A kite.");
    }

    @Test
    void theEarlierVersionIsWhatImportsWroteBeforePicturesWereKept() {
        ObjectNode q = node("q", "root", "user", "multimodal_text", "look", image());
        ObjectNode call = text("call", "q", "assistant", "{\"prompt\":\"a cat\"}");
        message(call).put("recipient", "dalle.text2im");
        ObjectNode picture = node("pic", "call", "tool", "multimodal_text", image());
        ObjectNode answer = text("a", "pic", "assistant", "Here it is.");

        ChatGptExport.Exchange e = only(conversation("a", q, call, picture, answer));

        ChatExchange earlier = e.render(ChatGptExport.Version.EARLIER, ALL);
        ChatExchange before = ChatGptExport.exchanges(conversation("a", q, call, picture, answer)).getFirst();
        assertThat(earlier.prompt()).isEqualTo(before.prompt()).isEqualTo("look\n[image not imported]");
        assertThat(earlier.response()).isEqualTo(before.response()).isEqualTo("[image not imported]\n\nHere it is.");
    }

    @Test
    void aGeneratedPictureIsDescribedByItsPrompt() {
        ObjectNode q = text("q", "root", "user", "Draw a kite");
        ObjectNode call = text("call", "q", "assistant", "{\"prompt\": \"a red kite\", \"size\": \"1024x1024\"}");
        message(call).put("recipient", "dalle.text2im");
        ObjectNode drawn = part("image_asset_pointer", "file-service://file-K1");
        drawn.putObject("metadata").putObject("dalle").put("prompt", "A red kite\nover [green] hills");
        ObjectNode picture = node("pic", "call", "tool", "multimodal_text", drawn);
        ObjectNode second = part("image_asset_pointer", "file-service://file-K2");
        second.putObject("metadata").putObject("generation").put("prompt", "A blue kite");
        ObjectNode third = part("image_asset_pointer", "sediment://file_k3");
        ObjectNode more = node("more", "pic", "tool", "multimodal_text", second, third);
        ObjectNode answer = text("a", "more", "assistant", "Here they are.");

        ChatGptExport.Exchange e = only(conversation("a", q, call, picture, more, answer));

        assertThat(e.media()).extracting(ChatGptExport.Media::id, ChatGptExport.Media::alt).containsExactly(
                org.assertj.core.groups.Tuple.tuple("file-K1", "A red kite\nover [green] hills"),
                org.assertj.core.groups.Tuple.tuple("file-K2", "A blue kite"),
                org.assertj.core.groups.Tuple.tuple("file_k3", "a red kite")); // the prompt the tool was sent
        assertThat(e.render(ChatGptExport.Version.FULL, m -> "{" + m.id() + "}").response())
                .isEqualTo("{file-K1}\n\n{file-K2}\n\n{file_k3}\n\nHere they are.");
    }

    @Test
    void voiceClipsAreKeptBesideWhatWasSaid() {
        ObjectNode said = JSON.createObjectNode().put("content_type", "audio_transcription").put("text", "hello there");
        ObjectNode recording = JSON.createObjectNode().put("content_type", "real_time_user_audio_video_asset_pointer");
        recording.putObject("audio_asset_pointer").put("content_type", "audio_asset_pointer")
                .put("asset_pointer", "sediment://file_v1").put("format", "wav");
        ObjectNode q = node("q", "root", "user", "multimodal_text", said, recording);
        ObjectNode reply = JSON.createObjectNode().put("content_type", "audio_transcription").put("text", "hi");
        ObjectNode a = node("a", "q", "assistant", "multimodal_text", reply,
                part("audio_asset_pointer", "sediment://file_v2"));

        ChatGptExport.Exchange e = only(conversation("a", q, a));

        assertThat(e.media()).extracting(ChatGptExport.Media::kind, ChatGptExport.Media::id).containsExactly(
                org.assertj.core.groups.Tuple.tuple(ChatGptExport.Kind.VOICE, "file_v1"),
                org.assertj.core.groups.Tuple.tuple(ChatGptExport.Kind.VOICE, "file_v2"));
        ChatExchange full = e.render(ChatGptExport.Version.FULL, ALL);
        assertThat(full.prompt()).isEqualTo("hello there\n\n{VOICE file_v1 Your voice message}");
        assertThat(full.response()).isEqualTo("hi\n\n{VOICE file_v2 ChatGPT's spoken answer}");
        assertThat(e.render(ChatGptExport.Version.FILLED_IN, ALL).prompt()).isEqualTo(full.prompt());
        ChatExchange earlier = e.render(ChatGptExport.Version.EARLIER, ALL);
        assertThat(earlier.prompt()).isEqualTo("hello there");
        assertThat(earlier.response()).isEqualTo("hi");
        assertThat(e.render(ChatGptExport.Version.FULL, NONE).prompt()).isEqualTo("hello there"); // not in the download
    }

    @Test
    void aChartFromCodeIsAPicture() {
        ObjectNode q = text("q", "root", "user", "Plot it");
        ObjectNode code = node("code", "q", "assistant", "code");
        message(code).put("recipient", "python");
        ObjectNode output = node("out", "code", "tool", "execution_output");
        meta(output).putObject("aggregate_result").putArray("messages").addObject().put("message_type", "image")
                .put("image_url", "file-service://file-Chart1");
        ObjectNode a = text("a", "out", "assistant", "Here is the chart.");

        ChatGptExport.Exchange e = only(conversation("a", q, code, output, a));

        assertThat(e.media()).singleElement().extracting(ChatGptExport.Media::id, ChatGptExport.Media::alt)
                .containsExactly("file-Chart1", "Picture made by ChatGPT");
        assertThat(e.render(ChatGptExport.Version.FULL, m -> "{chart}").response())
                .isEqualTo("{chart}\n\nHere is the chart.");
        assertThat(e.render(ChatGptExport.Version.FULL, NONE).response())
                .isEqualTo("[image not imported]\n\nHere is the chart.");
        assertThat(e.render(ChatGptExport.Version.FILLED_IN, NONE).response()).isEqualTo("Here is the chart.");
        assertThat(e.render(ChatGptExport.Version.EARLIER, ALL).response()).isEqualTo("Here is the chart.");
    }

    @Test
    void anAddedPictureNeverHidesTheCommentaryThatWasTheWholeAnswer() {
        ObjectNode q = text("q", "root", "user", "Plot it");
        ObjectNode output = node("out", "q", "tool", "execution_output");
        meta(output).putObject("aggregate_result").putArray("messages").addObject().put("message_type", "image")
                .put("image_url", "file-service://file-Chart1");
        ObjectNode only = text("c", "out", "assistant", "Only commentary.");
        message(only).put("channel", "commentary");

        ChatGptExport.Exchange e = only(conversation("c", q, output, only));

        assertThat(e.render(ChatGptExport.Version.EARLIER, ALL).response()).isEqualTo("Only commentary.");
        assertThat(e.render(ChatGptExport.Version.FILLED_IN, ALL).response()).isEqualTo("{PICTURE file-Chart1 "
                + "Picture made by ChatGPT}\n\nOnly commentary.");
    }

    @Test
    void picturesFromTheLibraryGoWithTheMessageThatMadeThemOrByTheirDate() {
        // a 2026 download: no "children", no tool messages; the pictures ChatGPT made are listed in library_files.json
        ObjectNode q1 = text("q1", "root", "user", "Draw a fox");
        message(q1).put("create_time", 1_000.0);
        ObjectNode a1 = text("a1", "q1", "assistant", "Here is a fox.");
        ObjectNode q2 = node("q2", "a1", "user", "multimodal_text", part("image_asset_pointer",
                "sediment://file_upload"), "And this one?");
        message(q2).put("create_time", 2_000.0);
        ObjectNode a2 = text("a2", "q2", "assistant", "A cat.");
        ObjectNode a1b = text("a1b", "q1", "assistant", "A wolf, the answer not shown."); // another branch
        ObjectNode conversation = conversation("a2", q1, a1, q2, a2, a1b);
        for (JsonNode n : conversation.get("mapping").values()) {
            ((ObjectNode) n).remove("children");
        }
        ChatGptFiles files = ChatGptFiles.of(Map.of(), Map.of("file_gen1", "Fox.png", "file_gen3", "Early.png"),
                List.of(new ChatGptFiles.Generated("conv-1", "file_gen1", "image/png", "a1", Instant.ofEpochSecond(1_500)),
                        new ChatGptFiles.Generated("conv-1", "file_wolf", "image/png", "a1b", Instant.ofEpochSecond(1_600)),
                        new ChatGptFiles.Generated("conv-1", "file_gen2", "image/webp", "gone", Instant.ofEpochSecond(2_500)),
                        new ChatGptFiles.Generated("conv-1", "file_gen3", "image/png", null, Instant.ofEpochSecond(10)),
                        new ChatGptFiles.Generated("conv-1", "file_upload", "image/png", null, Instant.ofEpochSecond(10)),
                        new ChatGptFiles.Generated("conv-2", "file_other", "image/png", null, Instant.ofEpochSecond(10))));

        List<ChatGptExport.Exchange> exchanges = ChatGptExport.read(conversation, files);

        Function<ChatGptExport.Media, String> ids = m -> "{" + m.id() + " " + m.alt() + "}";
        assertThat(exchanges).hasSize(2);
        assertThat(exchanges.get(0).render(ChatGptExport.Version.FULL, ids).response())
                .isEqualTo("Here is a fox.\n\n{file_gen1 Fox.png}\n\n{file_gen3 Early.png}");
        assertThat(exchanges.get(1).render(ChatGptExport.Version.FULL, ids).response())
                .isEqualTo("A cat.\n\n{file_gen2 Picture made by ChatGPT}");
        assertThat(exchanges.get(1).render(ChatGptExport.Version.FULL, ids).prompt())
                .isEqualTo("{file_upload Picture you added}\n\nAnd this one?"); // listed in the library too: once
        assertThat(exchanges.get(0).render(ChatGptExport.Version.EARLIER, ids).response()).isEqualTo("Here is a fox.");
        assertThat(exchanges.get(1).render(ChatGptExport.Version.FULL, NONE).response())
                .isEqualTo("A cat.\n\n[image not imported]");
        assertThat(exchanges.get(1).render(ChatGptExport.Version.FILLED_IN, NONE).response()).isEqualTo("A cat.");
    }

    @Test
    void withoutChildrenOrCurrentNodeItWalksByParent() {
        ObjectNode q = text("q", "root", "user", "question");
        ObjectNode a1 = text("a1", "q", "assistant", "first try");
        ObjectNode a2 = text("a2", "q", "assistant", "second try");
        ObjectNode conversation = conversation(null, q, a1, a2);
        for (JsonNode n : conversation.get("mapping").values()) {
            ((ObjectNode) n).remove("children");
        }

        assertThat(ChatGptExport.exchanges(conversation)).singleElement().satisfies(e -> {
            assertThat(e.prompt()).isEqualTo("question");
            assertThat(e.response()).isEqualTo("second try");
        });
    }

    @Test
    void aPointerOfAnotherKindCannotBeFound() {
        ObjectNode q = node("q", "root", "user", "multimodal_text", part("image_asset_pointer", "https://x/y.png"),
                "?");
        assertThat(only(conversation("q", q)).media()).singleElement().extracting(ChatGptExport.Media::id).isNull();
    }

    @Test
    void aPictureByDateGoesToTheExchangeAskedLastBeforeItInTheChatsOrder() {
        Instant t10 = Instant.ofEpochSecond(10);
        Instant t20 = Instant.ofEpochSecond(20);
        Instant t30 = Instant.ofEpochSecond(30);
        List<Instant> asked = Arrays.asList(t10, t30, t20, null, Instant.ofEpochSecond(40));
        assertThat(ChatGptExport.placeByDate(asked, Arrays.asList(Instant.ofEpochSecond(5), Instant.ofEpochSecond(25),
                Instant.ofEpochSecond(35), null, Instant.ofEpochSecond(45), t20))).containsExactly(0, 2, 2, 0, 4, 2);
        assertThat(ChatGptExport.placeByDate(List.of(), List.of(t10))).containsExactly(0);

        // the same as asking every exchange for every picture, on chats of any shape
        java.util.Random random = new java.util.Random(15);
        for (int run = 0; run < 300; run++) {
            List<Instant> times = new ArrayList<>();
            for (int i = random.nextInt(1, 30); i > 0; i--) {
                times.add(random.nextInt(8) == 0 ? null : Instant.ofEpochSecond(random.nextInt(50)));
            }
            List<Instant> pictures = new ArrayList<>();
            for (int i = random.nextInt(30); i > 0; i--) {
                pictures.add(random.nextInt(8) == 0 ? null : Instant.ofEpochSecond(random.nextInt(50)));
            }
            int[] expected = new int[pictures.size()];
            for (int p = 0; p < pictures.size(); p++) {
                for (int e = 0; e < times.size(); e++) {
                    if (pictures.get(p) != null && times.get(e) != null && !times.get(e).isAfter(pictures.get(p))) {
                        expected[p] = e;
                    }
                }
            }
            assertThat(ChatGptExport.placeByDate(times, pictures)).as("run %d", run).containsExactly(expected);
        }
    }

    @Test
    void thousandsOfPicturesByDateInAChatOfThousandsOfExchangesArePlacedAtOnce() {
        List<Instant> asked = new ArrayList<>();
        for (int i = 0; i < 100_000; i++) {
            asked.add(Instant.ofEpochSecond(i * 10L));
        }
        List<Instant> made = new ArrayList<>();
        for (int i = 0; i < 100_000; i++) {
            made.add(Instant.ofEpochSecond(i * 10L + 5));
        }
        long start = System.nanoTime();
        int[] places = ChatGptExport.placeByDate(asked, made);
        assertThat(places[99_999]).isEqualTo(99_999);
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - start)).isLessThan(java.time.Duration.ofSeconds(5));
    }
}
