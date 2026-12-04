package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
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
}
