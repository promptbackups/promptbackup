package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import com.kvn.promptstore.ApiTestSupport;
import com.kvn.promptstore.attachment.AttachmentService;
import com.kvn.promptstore.prompt.PromptService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Importing a ChatGPT download keeps its pictures and voice clips with their chats (made-up downloads only). */
class ChatGptPicturesApiTest extends ApiTestSupport {

    private static final MediaType ZIP = MediaType.parseMediaType("application/zip");

    /** Signatures plus a few bytes: enough to tell the type, nobody decodes them. */
    static final byte[] PNG = bytes(0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4, 5, 6, 7, 8);
    static final byte[] WEBP = bytes('R', 'I', 'F', 'F', 12, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' ');
    static final byte[] WEBP_2 = bytes('R', 'I', 'F', 'F', 12, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', 'L');
    static final byte[] WAV = bytes('R', 'I', 'F', 'F', 36, 0, 0, 0, 'W', 'A', 'V', 'E', 'f', 'm', 't', ' ');
    static final byte[] PDF = "%PDF-1.7 made up".getBytes(StandardCharsets.US_ASCII);

    static final String UPLOAD = "file_00000000aad871f49969859f2bccd6cb";
    static final String VOICE = "file_0000000005987246b06f11c12c4e779f";
    static final String MADE = "file_00000000ab12cd34ef56ab12cd34ef56";

    static byte[] bytes(int... values) {
        byte[] b = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            b[i] = (byte) values[i];
        }
        return b;
    }

    // ---------------------------------------------------------------- a made-up conversation, node by node

    /** A conversation built node by node, each under the one before; 2026 downloads have no "children". */
    final class Chat {

        final ObjectNode conversation = json.createObjectNode();
        final ObjectNode mapping;
        String last = "root";
        double time = 1_767_225_600;

        Chat(String id, String title) {
            conversation.put("id", id);
            conversation.put("title", title);
            mapping = conversation.putObject("mapping");
            mapping.putObject("root").put("id", "root").putNull("parent").putNull("message");
        }

        ObjectNode add(String id, String role, Object... parts) {
            ObjectNode node = mapping.putObject(id);
            node.put("id", id);
            node.put("parent", last);
            ObjectNode m = node.putObject("message");
            m.put("id", id);
            m.putObject("author").put("role", role);
            m.put("create_time", time += 10);
            boolean multimodal = Arrays.stream(parts).anyMatch(p -> !(p instanceof String));
            ObjectNode content = m.putObject("content");
            content.put("content_type", multimodal ? "multimodal_text" : "text");
            ArrayNode ps = content.putArray("parts");
            for (Object p : parts) {
                if (p instanceof String s) {
                    ps.add(s);
                } else {
                    ps.add((JsonNode) p);
                }
            }
            m.put("recipient", "all");
            m.putObject("metadata").put("model_slug", "gpt-4o");
            last = id;
            conversation.put("current_node", id);
            return m;
        }

        Chat ask(String id, Object... parts) {
            add(id, "user", parts);
            return this;
        }

        Chat answer(String id, Object... parts) {
            add(id, "assistant", parts);
            return this;
        }

        Chat attach(String fileId, String name, String mime) {
            ObjectNode meta = (ObjectNode) mapping.get(last).get("message").get("metadata");
            ArrayNode list = meta.has("attachments") ? (ArrayNode) meta.get("attachments") : meta.putArray("attachments");
            list.addObject().put("id", fileId).put("name", name).put("mime_type", mime);
            return this;
        }
    }

    ObjectNode picture(String pointer) {
        return json.createObjectNode().put("content_type", "image_asset_pointer").put("asset_pointer", pointer)
                .put("width", 1024).put("height", 768);
    }

    private ObjectNode said(String words) {
        return json.createObjectNode().put("content_type", "audio_transcription").put("text", words)
                .put("direction", "in");
    }

    private ObjectNode recording(String pointer) {
        ObjectNode part = json.createObjectNode().put("content_type", "real_time_user_audio_video_asset_pointer");
        part.putObject("audio_asset_pointer").put("content_type", "audio_asset_pointer").put("asset_pointer", pointer)
                .put("format", "wav");
        return part;
    }

    static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (var e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    MvcTestResult upload(byte[] body) {
        return mvc.post().uri("/api/import/chats").contentType(ZIP).content(body).exchange();
    }

    private static String sha(byte[] data) {
        return AttachmentService.sha256(data);
    }

    // ---------------------------------------------------------------- the 2026 download

    private List<ObjectNode> conversations2026() {
        Chat kites = new Chat("c1", "Kites")
                .ask("c1-q1", picture("sediment://" + UPLOAD), "What is this?")
                .attach(UPLOAD, "IMG_7897.JPG", "image/jpeg")
                .attach("file_00000000000000000000000000000pdf", "report.pdf", "application/pdf")
                .answer("c1-a1", "A kite.")
                .ask("c1-q2", said("Draw one"), recording("sediment://" + VOICE))
                .answer("c1-a2", "Here it is.")
                .ask("c1-q3", picture("sediment://file_0000000000000000000000000missing"), "And this one?")
                .answer("c1-a3", "I can't see it.");
        Chat again = new Chat("c2", "Same picture")
                .ask("c2-q1", picture("sediment://" + UPLOAD), "Again?")
                .answer("c2-a1", "Yes.");
        return List.of(kites.conversation, again.conversation);
    }

    private byte[] download2026() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations-000.json", utf8(json.writeValueAsString(conversations2026())));
        entries.put("conversation_asset_file_names.json", utf8("""
                {"%s.dat": "IMG_7897.JPG",
                 "%s.dat": "c1/audio/c8a38444-9b69-44f0-8c15-2be00dcd875e.wav",
                 "%s.dat": "6a1c1a89-9b9c-43eb-81b2-46226805d7b3.webp",
                 "file_00000000000000000000000000000pdf.dat": "report.pdf"}""".formatted(UPLOAD, VOICE, MADE)));
        entries.put("library_files.json", utf8("""
                [{"file_id": "%s", "file_name": "Red kite.webp", "mime_type": "image/webp",
                  "origination_thread_id": "c1", "origination_message_id": "c1-a2", "image_gen_generation_id": "gen_1",
                  "created_at": "2026-01-01T00:01:00.000000+00:00"},
                 {"file_id": "file_0000000000000000000000000gone", "origination_thread_id": "c2",
                  "image_gen_generation_id": "gen_2", "created_at": "2026-01-02T00:00:00.000000+00:00"},
                 {"file_id": "%s", "file_name": "IMG_7897.JPG", "origination_thread_id": "c1"}]
                """.formatted(MADE, UPLOAD)));
        entries.put(UPLOAD + ".dat", PNG);
        entries.put(VOICE + ".dat", WAV);
        entries.put(MADE + ".dat", WEBP);
        entries.put("file_00000000000000000000000000000pdf.dat", PDF);
        entries.put("chat.html", utf8("<html></html>"));
        return zip(entries);
    }

    List<Map<String, Object>> rows() {
        return jdbc.sql("""
                select p.id, p.prompt, p.response, array_to_string(p.tags, ',') as tags, p.created_at, p.updated_at,
                       p.starred_at, p.conversation_id
                from prompt_entry p order by p.conversation_id, p.created_at, p.id""").query().listOfRows();
    }

    String text(String conversation, int exchange, String field) {
        return (String) rows().stream().filter(r -> conversation.equals(r.get("conversation_id"))).toList()
                .get(exchange).get(field);
    }

    @Test
    void picturesAndVoiceClipsOfA2026DownloadShowInTheirPlaceAndAreKeptOnce() throws IOException {
        MvcTestResult result = upload(download2026());

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.added")).isEqualTo(4);
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(2);
        assertThat(readLong(result, "$.pictures.keptNew")).isEqualTo(2);
        assertThat(readLong(result, "$.pictures.missing")).isEqualTo(2);
        assertThat(readLong(result, "$.pictures.voiceClips")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.voiceClipsNew")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.tooLarge")).isZero();
        assertThat(readLong(result, "$.pictures.filledIn")).isZero();

        String upload = "/api/attachments/" + sha(PNG) + "/IMG_7897.png"; // its type is what its bytes are
        assertThat(text("c1", 0, "prompt"))
                .isEqualTo("![IMG_7897.JPG](" + upload + ")\n\nWhat is this?\n[file not imported: report.pdf]");
        assertThat(text("c1", 1, "prompt"))
                .isEqualTo("Draw one\n\n![Your voice message](/api/attachments/" + sha(WAV) + "/voice.wav)");
        assertThat(text("c1", 1, "response"))
                .isEqualTo("Here it is.\n\n![Red kite.webp](/api/attachments/" + sha(WEBP) + "/Red-kite.webp)");
        assertThat(text("c1", 2, "prompt")).isEqualTo("[image not imported]\nAnd this one?");
        assertThat(text("c2", 0, "prompt")).isEqualTo("![IMG_7897.JPG](" + upload + ")\n\nAgain?"); // one copy
        assertThat(text("c2", 0, "response")).isEqualTo("Yes.\n\n[image not imported]");

        assertThat(jdbc.sql("select sha256 from attachment").query(String.class).list())
                .containsExactlyInAnyOrder(sha(PNG), sha(WAV), sha(WEBP)); // never the PDF
        MvcTestResult served = mvc.get().uri(upload).exchange();
        assertThat(served).hasStatusOk();
        assertThat(served.getResponse().getContentType()).isEqualTo("image/png");
        assertThat(served.getResponse().getContentAsByteArray()).isEqualTo(PNG);
    }

    @Test
    void importingTheSameDownloadAgainChangesNothing() throws IOException {
        upload(download2026());
        List<Map<String, Object>> before = rows();

        MvcTestResult again = upload(download2026());

        assertThat(readLong(again, "$.added")).isZero();
        assertThat(readLong(again, "$.alreadyThere")).isEqualTo(4);
        assertThat(readLong(again, "$.pictures.kept")).isEqualTo(2); // read again, and found kept already
        assertThat(readLong(again, "$.pictures.keptNew")).isZero();
        assertThat(readLong(again, "$.pictures.voiceClips")).isEqualTo(1);
        assertThat(readLong(again, "$.pictures.voiceClipsNew")).isZero();
        assertThat(readLong(again, "$.pictures.filledIn")).isZero();
        assertThat(rows()).isEqualTo(before);
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isEqualTo(3);
    }

    @Test
    void anImportAddsThePicturesToChatsImportedBeforeAndChangesNothingElse() throws IOException {
        // what an import before pictures were kept wrote: a marker line for each picture a message showed
        PromptService prompts = getBean(PromptService.class);
        String[][] earlier = {
                {"c1", "[image not imported]\nWhat is this?", "A kite."},
                {"c1", "Draw one", "Here it is."},
                {"c1", "[image not imported]\nAnd this one?", "I can't see it."},
                {"c2", "[image not imported]\nAgain?", "Yes."}};
        // dated as that import dated them: when each turn was asked
        List<ChatExchange> read = conversations2026().stream()
                .flatMap(c -> ChatGptExportBeforePictures.exchanges(c).stream()).toList();
        for (String[] e : earlier) {
            java.time.Instant at = read.stream().filter(x -> x.conversationId().equals(e[0]) && x.prompt().equals(e[1]))
                    .findFirst().orElseThrow().at();
            prompts.backup(new com.kvn.promptstore.prompt.PromptInput("ChatGPT", null, e[1], e[2], "gpt-4o",
                    "chatgpt-export", List.of("kites"), e[0], at, null, null), "chatgpt-export");
        }
        long starred = (long) rows().getFirst().get("id");
        assertThat(mvc.put().uri("/api/prompts/" + starred + "/star").exchange()).hasStatusOk();
        List<Map<String, Object>> before = rows();

        MvcTestResult result = upload(download2026());

        assertThat(readLong(result, "$.added")).isZero();
        assertThat(readLong(result, "$.alreadyThere")).isEqualTo(4);
        assertThat(readLong(result, "$.pictures.filledIn")).isEqualTo(3);
        List<Map<String, Object>> after = rows();
        String upload = "![IMG_7897.JPG](/api/attachments/" + sha(PNG) + "/IMG_7897.png)";
        assertThat(after).extracting(r -> r.get("prompt")).containsExactly(
                upload + "\n\nWhat is this?", // the marker line became the picture; no file list was added
                "Draw one\n\n![Your voice message](/api/attachments/" + sha(WAV) + "/voice.wav)",
                "[image not imported]\nAnd this one?",
                upload + "\n\nAgain?");
        assertThat(after).extracting(r -> r.get("response")).containsExactly("A kite.",
                "Here it is.\n\n![Red kite.webp](/api/attachments/" + sha(WEBP) + "/Red-kite.webp)",
                "I can't see it.", "Yes.");
        for (int i = 0; i < after.size(); i++) { // the same chats, with their tags, star and dates
            for (String kept : List.of("id", "tags", "created_at", "updated_at", "starred_at", "conversation_id")) {
                assertThat(after.get(i).get(kept)).as(kept).isEqualTo(before.get(i).get(kept));
            }
        }

        MvcTestResult again = upload(download2026());
        assertThat(readLong(again, "$.pictures.filledIn")).isZero();
        assertThat(readLong(again, "$.added")).isZero();
        assertThat(rows()).isEqualTo(after);
    }

    @Test
    void anImportFillsInOnlyAChatAnImportOfTheSameConversationSaved() throws IOException {
        PromptService prompts = getBean(PromptService.class);
        java.time.Instant at = java.time.Instant.parse("2026-01-01T00:00:00Z");
        // the words the import before pictures were kept would have written: saved by another tool for this
        // conversation, and by an import of another conversation
        prompts.backup(new com.kvn.promptstore.prompt.PromptInput("ChatGPT", null, "Hello",
                "Hi! How can I help you today?", "x", "claude-code-mcp", List.of(), "v1", at, null, null),
                "claude-code-mcp");
        prompts.backup(new com.kvn.promptstore.prompt.PromptInput("Other", null, "Hello",
                "Hi! How can I help you today?", "x", "chatgpt-export", List.of(), "another", at, null, null),
                "chatgpt-export");
        List<Map<String, Object>> before = rows();
        Chat voice = new Chat("v1", "Voice");
        voice.ask("q", said("Hello"), recording("sediment://" + VOICE)).answer("a", "Hi! How can I help you today?");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", utf8(json.writeValueAsString(List.of(voice.conversation))));
        entries.put(VOICE + ".dat", WAV);

        MvcTestResult chatGpt = upload(zip(entries));
        MvcTestResult other = mvc.post().uri("/api/import/chats?workspace=Other").contentType(ZIP)
                .content(zip(entries)).exchange();

        for (MvcTestResult result : List.of(chatGpt, other)) {
            assertThat(readLong(result, "$.pictures.filledIn")).isZero();
            assertThat(readLong(result, "$.added")).isEqualTo(1); // saved as a chat of its own
        }
        List<Map<String, Object>> after = rows();
        assertThat(after).hasSize(4);
        assertThat(after).filteredOn(r -> before.stream().anyMatch(b -> b.get("id").equals(r.get("id"))))
                .isEqualTo(before); // the other tool's chat and the other conversation's are as they were
    }

    @Test
    void aChatEditedOrDeletedSinceItWasFoundIsNotFilledIn() {
        PromptService prompts = getBean(PromptService.class);
        java.time.Instant at = java.time.Instant.parse("2026-01-01T00:00:00Z");
        for (String conversation : List.of("c-edited", "c-deleted")) {
            prompts.backup(new com.kvn.promptstore.prompt.PromptInput("ChatGPT", null, "[image not imported]\n"
                    + conversation, "This.", "gpt-4o", "chatgpt-export", List.of(), conversation, at, null, null),
                    "chatgpt-export");
        }
        PromptService.Imported edited = new PromptService.Imported("chatgpt-export", "c-edited",
                "[image not imported]\nc-edited", "This.");
        PromptService.Imported deleted = new PromptService.Imported("chatgpt-export", "c-deleted",
                "[image not imported]\nc-deleted", "This.");
        long editedId = prompts.findImported("ChatGPT", edited).orElseThrow();
        long deletedId = prompts.findImported("ChatGPT", deleted).orElseThrow();
        assertThat(prompts.findImported("ChatGPT", new PromptService.Imported("chatgpt-export", "c-other",
                edited.prompt(), edited.response()))).isEmpty();
        assertThat(prompts.findImported("ChatGPT", new PromptService.Imported("claude-code-mcp", "c-edited",
                edited.prompt(), edited.response()))).isEmpty();
        assertThat(prompts.findImported("ChatGPT", new PromptService.Imported("chatgpt-export", null,
                edited.prompt(), edited.response()))).isEmpty();

        // edited and deleted between finding them and filling them in
        jdbc.sql("update prompt_entry set prompt = 'Edited', content_hash = ? where id = ?")
                .params(com.kvn.promptstore.support.Text.sha256("Edited", "This."), editedId).update();
        prompts.delete(deletedId);

        assertThat(prompts.fillInImported(editedId, edited, "A picture\n\nc-edited", "This.")).isFalse();
        assertThat(prompts.fillInImported(deletedId, deleted, "A picture\n\nc-deleted", "This.")).isFalse();
        assertThat(prompts.fillInImported(editedId, new PromptService.Imported("chatgpt-export", "c-edited",
                "Edited", "This."), "A picture\n\nEdited", "This.")).isTrue(); // as it is now: filled in
        assertThat(rows()).extracting(r -> r.get("prompt")).containsExactly("A picture\n\nEdited");
    }

    /** A conversation id is stored as backup() keeps it (stripped, at most 255 characters): it is looked for so too. */
    @Test
    void aChatIsFoundAndFilledInByItsConversationIdAsItWasStored() {
        PromptService prompts = getBean(PromptService.class);
        java.time.Instant at = java.time.Instant.parse("2026-01-01T00:00:00Z");
        String padded = "  c-padded \t";
        String longId = "c-" + "x".repeat(300);
        for (String conversation : List.of(padded, longId)) {
            prompts.backup(new com.kvn.promptstore.prompt.PromptInput("ChatGPT", null, "[image not imported]\n"
                    + conversation.length(), "This.", "gpt-4o", "chatgpt-export", List.of(), conversation, at, null,
                    null), "chatgpt-export");
        }
        assertThat(jdbc.sql("select conversation_id from prompt_entry order by id").query(String.class).list())
                .containsExactly("c-padded", longId.substring(0, PromptService.MAX_CONVERSATION - 1) + "\u2026");

        for (String conversation : List.of(padded, longId)) {
            PromptService.Imported earlier = new PromptService.Imported("chatgpt-export", conversation,
                    "[image not imported]\n" + conversation.length(), "This.");
            long id = prompts.findImported("ChatGPT", earlier).orElseThrow();
            assertThat(prompts.fillInImported(id, earlier, "A picture\n\n" + conversation.length(), "This.")).isTrue();
        }
        assertThat(rows()).extracting(r -> r.get("prompt")).containsExactly("A picture\n\n" + padded.length(),
                "A picture\n\n" + longId.length());
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void aFileNameCanWriteNoLineOfItsOwnInTheLog(org.springframework.boot.test.system.CapturedOutput log)
            throws IOException {
        String name = "file_00000000aa11bb22cc33dd44ee55ff66-x\r\n2026-12-22 WARN Forged line\u2028\u202Egpj.png";
        Chat chat = new Chat("c-log", "Log").ask("q", picture("sediment://file_00000000aa11bb22cc33dd44ee55ff66"),
                "What is this?").answer("a", "A kite.");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", utf8(json.writeValueAsString(List.of(chat.conversation))));
        entries.put(name, Arrays.copyOf(PNG, 4_000));
        byte[] download = broken(zip(entries), name);

        MvcTestResult result = upload(download);

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.pictures.unreadable")).isEqualTo(1);
        assertThat(log.getOut()).contains("Could not read file_00000000aa11bb22cc33dd44ee55ff66-x??2026-12-22 WARN "
                + "Forged line??gpj.png").doesNotContain("\nWARN Forged", "\n2026-12-22 WARN Forged", "\u2028",
                "\u202E");
    }

    @Test
    void theSearchForMissingPicturesFindsExactlyTheChatsAnImportLeftAMarkerIn() throws IOException {
        PromptService prompts = getBean(PromptService.class);
        java.time.Instant at = java.time.Instant.parse("2026-01-01T00:00:00Z");
        String[][] others = { // workspace, prompt, source
                {"ChatGPT", "I pasted [image not imported] from somewhere", "claude-code-mcp"}, // another tool
                {"ChatGPT", "The image not imported here has no brackets", "chatgpt-export"},
                {"Other", "[image not imported]\nIn another workspace", "chatgpt-export"}};
        for (String[] o : others) {
            prompts.backup(new com.kvn.promptstore.prompt.PromptInput(o[0], null, o[1], "Ok.", "gpt-4o", o[2],
                    List.of(), "other-" + o[1].length(), at, null, null), o[2]);
        }
        upload(download2026()); // c1's third question and c2's answer keep a marker: their pictures aren't in it
        long workspace = jdbc.sql("select id from workspace where name = 'ChatGPT'").query(Long.class).single();

        // what "Show the chats with missing pictures" runs (app.js missingPicturesSearch)
        MvcTestResult found = mvc.get().uri("/api/prompts/search?q={q}&mode=exact&source=chatgpt-export"
                + "&workspaceId={ws}&size=50", "[image not imported]", workspace).exchange();

        assertThat(found).hasStatusOk();
        List<Integer> ids = list(found, "$.items[*].id");
        List<Long> expected = jdbc.sql("""
                select id from prompt_entry where workspace_id = ? and source = 'chatgpt-export'
                  and conversation_id in ('c1', 'c2')
                  and (prompt like '%[image not imported]%' or response like '%[image not imported]%')
                order by id""").param(workspace).query(Long.class).list();
        assertThat(expected).hasSize(2);
        assertThat(ids).extracting(Integer::longValue).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void packedSizesLargerThanTheWholeDownloadAreNotBelieved() throws IOException {
        String lie = "file_00000000cc22cc33dd44ee55ff66aa11";
        String next = "file_00000000cc22cc33dd44ee55ff66aa22";
        Chat chat = new Chat("c-packed", "Packed").ask("q", picture("sediment://" + lie), picture("sediment://" + next),
                "Look").answer("a", "Ok.");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", utf8(json.writeValueAsString(List.of(chat.conversation))));
        entries.put(lie + ".dat", Arrays.copyOf(PNG, 15 << 20)); // 15 MiB of nothing: packs to some 15 KB
        entries.put(next + ".dat", WEBP);
        byte[] honest = zip(entries);
        // the list at the end says it packs to 1,000,000 bytes, so it would seem to unpack to only 15 times that
        byte[] lying = ChatGptImportLimitsApiTest.sayingPacked(honest, lie + ".dat", 1_000_000);

        MvcTestResult result = upload(lying);

        assertThat(lying.length).isLessThan(1_000_000);
        assertThat(readLong(result, "$.pictures.tooPacked")).isEqualTo(2); // and the rest: their sizes can't be true
        assertThat(readLong(result, "$.pictures.kept")).isZero();
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isZero();
    }

    @Test
    void aFileThatIsNoPictureIsNotKeptWhateverTheDownloadCallsIt() throws IOException {
        String id = "file_00000000bb22cc33dd44ee55ff66aa11";
        Chat chat = new Chat("c-exe", "Exe").ask("q", picture("sediment://" + id), "Look").answer("a", "Ok.");
        chat.attach(id, "setup.png", "image/png");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", utf8(json.writeValueAsString(List.of(chat.conversation))));
        entries.put(id + "-setup.png", bytes('M', 'Z', 0x90, 0, 3, 0, 0, 0, 4, 0, 0, 0, 0xFF, 0xFF, 0, 0));

        MvcTestResult result = upload(zip(entries));

        assertThat(readLong(result, "$.pictures.unreadable")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.kept")).isZero();
        assertThat(jdbc.sql("select count(*) from attachment").query(Long.class).single()).isZero();
        assertThat(text("c-exe", 0, "prompt")).startsWith("[image not imported]");
    }

    @Test
    void aListOfTheDownloadThatCantBeReadIsSaidOnceNotPassedOverInSilence() throws IOException {
        for (String list : List.of("library_files.json", "conversation_asset_file_names.json")) {
            Chat one = new Chat("c-l1-" + list, "One").ask("q", "Hello " + list).answer("a", "Hi.");
            Chat two = new Chat("c-l2-" + list, "Two").ask("q", "Again " + list).answer("a", "Hi again.");
            Map<String, byte[]> entries = new LinkedHashMap<>();
            entries.put("conversations.json", utf8(json.writeValueAsString(List.of(one.conversation, two.conversation))));
            entries.put(list, utf8("[{\"file_id\": "));

            MvcTestResult result = upload(zip(entries));

            assertThat(readLong(result, "$.added")).as(list).isEqualTo(2);
            assertThat(ApiTestSupport.<String>list(result, "$.problems")).as(list).containsExactly(
                    "The list of pictures in this download couldn't be read, so some pictures may be missing.");
        }
        Chat fine = new Chat("c-fine", "Fine").ask("q", "Hello").answer("a", "Hi.");
        MvcTestResult result = upload(zip(Map.of("conversations.json",
                utf8(json.writeValueAsString(List.of(fine.conversation))), "library_files.json", utf8("[]"))));
        assertThat(ApiTestSupport.<String>list(result, "$.problems")).isEmpty();
    }

    /** The .zip with the packed bytes of {@code name} spoilt, so reading it fails. */
    private static byte[] broken(byte[] zip, String name) {
        byte[] wanted = name.getBytes(StandardCharsets.UTF_8);
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(zip).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i + 30 <= zip.length; i++) {
            if (b.getInt(i) == 0x04034b50 && Short.toUnsignedInt(b.getShort(i + 26)) == wanted.length
                    && Arrays.equals(zip, i + 30, i + 30 + wanted.length, wanted, 0, wanted.length)) {
                int data = i + 30 + wanted.length + Short.toUnsignedInt(b.getShort(i + 28));
                Arrays.fill(zip, data, data + 8, (byte) 0xFF); // not a deflate block
                return zip;
            }
        }
        throw new IllegalArgumentException(name);
    }

    // ---------------------------------------------------------------- an older download

    @Test
    void anOlderDownloadNamesFilesAfterTheirIdAndAGeneratedPictureIsDescribedByItsPrompt() throws IOException {
        Chat kite = new Chat("old-1", "Kite").ask("q", "Draw a kite");
        ObjectNode call = kite.add("call", "assistant", "{\"prompt\": \"a red kite\", \"size\": \"1024x1024\"}");
        call.put("recipient", "dalle.text2im");
        ObjectNode drawn = picture("file-service://file-K1aB2");
        drawn.putObject("metadata").putObject("dalle").put("prompt", "A red kite over [green] hills\nat dusk");
        ObjectNode tool = kite.add("tool", "tool", drawn, picture("file-service://file-Gone7"));
        tool.putObject("author").put("role", "tool").put("name", "dalle.text2im");
        kite.answer("a", "Here it is.");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("export/conversations.json", utf8(json.writeValueAsString(List.of(kite.conversation))));
        entries.put("export/file-K1aB2-kite.webp", WEBP);
        entries.put("export/dalle-generations/bdd53f7d-8240-47c6-9a5d-091f78dbaf75.webp", WEBP_2); // no id: not found

        MvcTestResult result = upload(zip(entries));

        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.missing")).isEqualTo(1);
        assertThat(text("old-1", 0, "response")).isEqualTo("![A red kite over (green) hills at dusk](/api/attachments/"
                + sha(WEBP) + "/kite.webp)\n\n[image not imported]\n\nHere it is.");
        assertThat(jdbc.sql("select sha256 from attachment").query(String.class).list()).containsExactly(sha(WEBP));
    }

    // ---------------------------------------------------------------- limits and odd bytes

    @Test
    void aFileThatIsNoPictureIsCountedAsUnreadable() throws IOException {
        Chat chat = new Chat("pdf", "Odd").ask("q", picture("sediment://file_odd"), "Odd").answer("a", "Ok.");
        MvcTestResult result = upload(zip(Map.of("conversations.json",
                utf8(json.writeValueAsString(List.of(chat.conversation))), "file_odd.dat", PDF)));

        assertThat(readLong(result, "$.pictures.unreadable")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.kept")).isZero();
        assertThat(text("pdf", 0, "prompt")).isEqualTo("[image not imported]\nOdd");
    }

    @Test
    void anEmojiWrittenAsTwoHalvesIsKeptAsTheEmoji() throws IOException {
        // some downloads write 😂 as its two UTF-16 halves, each in UTF-8 (CESU-8): ED A0 BD ED B8 82
        Chat chat = new Chat("emoji", "Emoji").ask("q", "Funny X").answer("a", "Yes X");
        byte[] text = utf8(json.writeValueAsString(List.of(chat.conversation)));
        ByteArrayOutputStream cesu = new ByteArrayOutputStream();
        for (byte b : text) {
            if (b == 'X') {
                cesu.write(bytes(0xED, 0xA0, 0xBD, 0xED, 0xB8, 0x82), 0, 6);
            } else {
                cesu.write(b);
            }
        }

        MvcTestResult result = upload(zip(Map.of("conversations.json", cesu.toByteArray())));

        assertThat(result).hasStatusOk();
        assertThat(text("emoji", 0, "prompt")).isEqualTo("Funny \uD83D\uDE02");
        assertThat(text("emoji", 0, "response")).isEqualTo("Yes \uD83D\uDE02");
        assertThat(jdbc.sql("select octet_length(prompt) from prompt_entry").query(Integer.class).single())
                .isEqualTo("Funny ".length() + 4); // stored as UTF-8: F0 9F 98 82
    }

    @Test
    void aQuestionWithAnEndlessImageMarkIsImportedWithItsPicture() throws IOException {
        Chat chat = new Chat("c9", "Long line")
                .ask("c9-q1", picture("sediment://" + UPLOAD), "![" + "a".repeat(100_000))
                .answer("c9-a1", "That line never ends.");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("conversations.json", utf8(json.writeValueAsString(List.of(chat.conversation))));
        entries.put(UPLOAD + ".dat", PNG);

        MvcTestResult result = upload(zip(entries));

        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.added")).isEqualTo(1);
        assertThat(readLong(result, "$.pictures.kept")).isEqualTo(1);
        assertThat(list(result, "$.problems")).isEmpty();
    }

    // ---------------------------------------------------------------- backups and Space used

    @Test
    void picturesTravelWithBackupsAndCountInSpaceUsed() throws IOException {
        upload(download2026());

        MvcTestResult space = get("/api/space");
        assertThat(readLong(space, "$.files.count")).isEqualTo(3);
        assertThat(readLong(space, "$.files.bytes")).isEqualTo(PNG.length + WAV.length + WEBP.length);

        byte[] gz = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();
        JsonNode backup = json.readTree(new GZIPInputStream(new ByteArrayInputStream(gz)).readAllBytes());
        assertThat(backup.get("attachments").values()).extracting(a -> a.get("id").stringValue())
                .containsExactlyInAnyOrder(sha(PNG), sha(WAV), sha(WEBP));
    }
}
