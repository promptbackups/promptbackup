package com.kvn.promptstore.space;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Space used: how much the chats' text, the notes, the stored files and Recently deleted take on this computer, and the
 * ten largest files, each with where it is used. It only reads: nothing is deleted from here.
 */
class SpaceUsedApiTest extends ApiTestSupport {

    /** A PNG of exactly {@code size} bytes; {@code seed} makes each one different (a file is stored by its bytes). */
    static byte[] png(int size, int seed) {
        byte[] file = new byte[size];
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(signature, 0, file, 0, signature.length);
        for (int i = signature.length; i < size; i++) {
            file[i] = (byte) (seed * 31 + i);
        }
        return file;
    }

    private String upload(byte[] file, String name) {
        MvcTestResult stored = mvc.post().uri("/api/attachments?filename=" + name).contentType("image/png")
                .content(file).exchange();
        assertThat(stored).hasStatus2xxSuccessful();
        return read(stored, "$.id");
    }

    private long chat(String prompt, String response, String conversationId, String title, String at) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspace", "trips");
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("conversationId", conversationId);
        body.put("conversationTitle", title);
        body.put("capturedAt", at);
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus2xxSuccessful();
        return readLong(saved, "$.id");
    }

    private long note(String title, String content) {
        MvcTestResult saved = postJson("/api/notes", Map.of("workspace", "trips", "title", title, "content", content));
        assertThat(saved).hasStatus2xxSuccessful();
        return readLong(saved, "$.id");
    }

    private void delete(long chat) {
        assertThat(mvc.delete().uri("/api/prompts/{id}", chat).exchange()).hasStatus2xxSuccessful();
    }

    private MvcTestResult space() {
        MvcTestResult space = get("/api/space");
        assertThat(space).hasStatusOk();
        return space;
    }

    static long bytes(String... texts) {
        long n = 0;
        for (String text : texts) {
            n += text.getBytes(StandardCharsets.UTF_8).length;
        }
        return n;
    }

    @Test
    void withNothingStoredEverythingIsZero() {
        MvcTestResult space = space();
        for (String part : List.of("chats", "notes", "files", "recentlyDeleted")) {
            assertThat(readLong(space, "$." + part + ".count")).as(part).isZero();
            assertThat(readLong(space, "$." + part + ".bytes")).as(part).isZero();
        }
        assertThat(list(space, "$.largest")).isEmpty();
    }

    @Test
    void theTotalsAddUpTheChatsTheNotesTheFilesAndRecentlyDeletedAsStored() {
        chat("Plan the trip", "Go by train ✓", "t", "Trip", "2026-12-01T10:00:00Z");
        chat("Pack?", "Light.", "t", null, "2026-12-01T10:05:00Z");
        long old = chat("Old question", "Old answer", "o", null, "2026-11-01T10:00:00Z");
        delete(old);
        note("Trip notes", "Train at 9 · platform 2");
        upload(png(1_000, 1), "a.png");
        upload(png(2_500, 2), "b.png");
        upload(png(40_000, 3), "c.png");

        MvcTestResult space = space();
        assertThat(readLong(space, "$.chats.count")).isEqualTo(2);
        assertThat(readLong(space, "$.chats.bytes")).isEqualTo(bytes("Plan the trip", "Go by train ✓", "Pack?", "Light."));
        assertThat(readLong(space, "$.notes.count")).isEqualTo(1);
        assertThat(readLong(space, "$.notes.bytes")).isEqualTo(bytes("Trip notes", "Train at 9 · platform 2"));
        assertThat(readLong(space, "$.files.count")).isEqualTo(3);
        assertThat(readLong(space, "$.files.bytes")).isEqualTo(43_500);
        assertThat(readLong(space, "$.recentlyDeleted.count")).isEqualTo(1);
        assertThat(readLong(space, "$.recentlyDeleted.bytes")).isEqualTo(bytes("Old question", "Old answer"));
    }

    @Test
    void theTenLargestFilesComeBiggestFirstEachWithWhereItIsUsed() {
        List<String> ids = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            ids.add(upload(png(1_000 * i, i), "f" + i + ".png"));
        }
        String biggest = ids.get(11);
        // shown in five chats: the three newest are named, the other two counted
        List<Long> chats = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            chats.add(chat("Photo " + i + " ![p](/api/attachments/" + biggest + "/f12.png)", "Nice", "c" + i,
                    i == 4 ? null : "Holiday " + i, "2026-12-0" + i + "T10:00:00Z"));
        }
        long note = note("Trip notes", "The map: ![map](/api/attachments/" + ids.get(10) + "/f11.png)");
        long deleted = chat("Old map ![m](/api/attachments/" + ids.get(9) + ")", "ok", "d", null,
                "2026-11-01T10:00:00Z");
        delete(deleted);

        MvcTestResult space = space();
        assertThat(ApiTestSupport.<List<Number>>read(space, "$.largest[*].size").stream().map(Number::longValue))
                .containsExactly(12_000L, 11_000L, 10_000L, 9_000L, 8_000L, 7_000L, 6_000L, 5_000L, 4_000L, 3_000L);
        assertThat((String) read(space, "$.largest[0].id")).isEqualTo(biggest);
        assertThat((String) read(space, "$.largest[0].filename")).isEqualTo("f12.png");
        assertThat((String) read(space, "$.largest[0].contentType")).isEqualTo("image/png");
        assertThat((String) read(space, "$.largest[0].createdAt")).isNotBlank();

        assertThat(list(space, "$.largest[0].usedIn[*].kind")).containsExactly("chat", "chat", "chat");
        assertThat(ApiTestSupport.<List<Number>>read(space, "$.largest[0].usedIn[*].id").stream()
                .map(Number::longValue)).containsExactly(chats.get(4), chats.get(3), chats.get(2));
        String fourth = "Photo 4 ![p](/api/attachments/" + biggest + "/f12.png)"; // no name: its question, cut
        assertThat(list(space, "$.largest[0].usedIn[*].title")).containsExactly("Holiday 5",
                fourth.substring(0, 80) + " …", "Holiday 3");
        assertThat(readLong(space, "$.largest[0].usedMore")).isEqualTo(2);
        assertThat((Boolean) read(space, "$.largest[0].inRecentlyDeleted")).isFalse();

        assertThat(list(space, "$.largest[1].usedIn[*].kind")).containsExactly("note");
        assertThat(readLong(space, "$.largest[1].usedIn[0].id")).isEqualTo(note);
        assertThat((String) read(space, "$.largest[1].usedIn[0].title")).isEqualTo("Trip notes");
        assertThat(readLong(space, "$.largest[1].usedMore")).isZero();

        // only a deleted chat shows it: it is kept while the chat can come back
        assertThat(list(space, "$.largest[2].usedIn")).isEmpty();
        assertThat((Boolean) read(space, "$.largest[2].inRecentlyDeleted")).isTrue();
        // nothing shows it: the nightly clean-up removes it
        assertThat(list(space, "$.largest[3].usedIn")).isEmpty();
        assertThat((Boolean) read(space, "$.largest[3].inRecentlyDeleted")).isFalse();
        assertThat(readLong(space, "$.files.count")).isEqualTo(12);
    }

    @Test
    void aLongQuestionIsCutInTheListOfWhereAFileIsUsed() {
        String file = upload(png(2_000, 1), "f.png");
        String question = "Why ".repeat(60) + "![p](/api/attachments/" + file + ")";
        chat(question, "Because", "c", null, "2026-12-01T10:00:00Z");
        String title = read(space(), "$.largest[0].usedIn[0].title");
        assertThat(title).startsWith("Why Why").endsWith(" …").hasSize(82);
    }

    @Test
    void largestFirstAndSpaceUsedAnswerInUnderASecondWithTenThousandChats() {
        List<String> files = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            files.add(upload(png(5_000 + i, i), "f" + i + ".png"));
        }
        long first = readLong(postJson("/api/prompts", Map.of("workspace", "bulk", "prompt", "first",
                "response", "first")), "$.id");
        long workspace = readLong(get("/api/prompts/{id}", first), "$.workspaceId");
        jdbc.sql("""
                insert into prompt_entry(workspace_id, prompt, response, content_hash, conversation_id, created_at)
                select :ws, 'Bulk question ' || g,
                       case when g % 33 = 0
                            then 'See ![f](/api/attachments/' || (cast(:files as text[]))[1 + g % 20] || '/f.png)'
                            else repeat('Bulk answer ' || g || '. ', 1 + g % 40) end,
                       'bulk-' || g, 'c' || (g % 4000), now() - make_interval(mins => g)
                from generate_series(1, 10000) g""")
                .param("ws", workspace).param("files", files.toArray(String[]::new)).update();
        jdbc.sql("analyze prompt_entry").update();

        assertThat(best(() -> get("/api/conversations?sort=largest&size=20"))).isLessThan(1_000);
        assertThat(best(() -> get("/api/conversations?sort=largest&q=bulk&size=20&page=3"))).isLessThan(1_000);
        assertThat(best(this::space)).isLessThan(1_000);
        assertThat(readLong(get("/api/conversations?sort=largest"), "$.total")).isEqualTo(4_001);
        assertThat(readLong(space(), "$.chats.count")).isEqualTo(10_001);
    }

    /** The fastest of three calls after a first one, in milliseconds. */
    private static long best(java.util.function.Supplier<MvcTestResult> call) {
        assertThat(call.get()).hasStatusOk();
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long start = System.nanoTime();
            assertThat(call.get()).hasStatusOk();
            best = Math.min(best, (System.nanoTime() - start) / 1_000_000);
        }
        return best;
    }
}
