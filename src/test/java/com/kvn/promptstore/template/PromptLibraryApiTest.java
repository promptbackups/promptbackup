package com.kvn.promptstore.template;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * The prompt library (PBACKUP-27): every template with a description, tags, a star and how often it was used on this
 * PC. The text stays exactly as typed; tags are trimmed and compared without case, the first spelling kept. Stars and
 * uses travel with backups, and a backup made before the library restores with no tags, no star and no uses.
 */
class PromptLibraryApiTest extends ApiTestSupport {

    @LocalServerPort
    int port;

    private MvcTestResult create(Map<String, Object> body) {
        return postJson("/api/templates", body);
    }

    private long createId(String name, String body, String description, List<String> tags) {
        Map<String, Object> request = new HashMap<>(Map.of("name", name, "body", body));
        if (description != null) {
            request.put("description", description);
        }
        if (tags != null) {
            request.put("tags", tags);
        }
        MvcTestResult created = create(request);
        assertThat(created).hasStatus(201);
        return readLong(created, "$.id");
    }

    private void refused(MvcTestResult result, int status, String... reasons) {
        assertThat(result).hasStatus(status);
        assertThat((String) read(result, "$.detail")).contains(reasons);
    }

    private MvcTestResult used(long id) {
        return mvc.post().uri("/api/templates/{id}/used", id).exchange();
    }

    private MvcTestResult importJson(String json) {
        return mvc.post().uri("/api/backup/import").contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    @Test
    void aPromptKeepsItsDescriptionAndTagsWithItsTextExactlyAsTyped() {
        String body = "  Review {{file}}.\r\n\tList each issue.  \r\n";
        MvcTestResult created = create(Map.of("name", "Code review", "body", body,
                "description", "  Finds bugs before a pull request is merged.  ",
                "tags", List.of(" Java ", "review", "JAVA", "", "  ", "Code Review", "review")));

        assertThat(created).hasStatus(201);
        assertThat((String) read(created, "$.body")).isEqualTo(body);
        assertThat((String) read(created, "$.description")).isEqualTo("Finds bugs before a pull request is merged.");
        assertThat(list(created, "$.tags")).containsExactly("Java", "review", "Code Review");
        assertThat(value(created, "$.starredAt")).isNull();
        assertThat(readLong(created, "$.useCount")).isZero();
        assertThat(value(created, "$.lastUsedAt")).isNull();
        assertThat((String) read(created, "$.command")).isEqualTo("code-review");
    }

    @Test
    void everyTemplateIsInTheLibraryFromDayOne() {
        // saved before the library, with only what a template had then
        jdbc.sql("insert into prompt_template(name, command, body) values ('Old one', 'old-one', 'Hi {{name}}')")
                .update();

        MvcTestResult all = get("/api/templates");

        assertThat(list(all, "$[*].name")).containsExactly("Old one");
        assertThat((String) read(all, "$[0].description")).isEmpty();
        assertThat(list(all, "$[0].tags")).isEmpty();
        assertThat(value(all, "$[0].starredAt")).isNull();
        assertThat(readLong(all, "$[0].useCount")).isZero();
        assertThat(value(all, "$[0].lastUsedAt")).isNull();
        assertThat(list(all, "$[0].fields[*].id")).containsExactly("name");
    }

    @Test
    void editingSetsTheNameTextDescriptionAndTags() {
        long id = createId("Explain", "Explain {{topic}}", "Plain words", List.of("teach"));

        MvcTestResult edited = putJson("/api/templates/" + id, Map.of("name", "Explain simply",
                "body", "Explain {{topic}} to a {{audience}}", "description", "For newcomers",
                "tags", List.of("teach", "Writing")));

        assertThat(edited).hasStatusOk();
        assertThat((String) read(edited, "$.command")).isEqualTo("explain-simply");
        assertThat((String) read(edited, "$.description")).isEqualTo("For newcomers");
        assertThat(list(edited, "$.tags")).containsExactly("teach", "Writing");

        // cleared: an empty description and no tags
        MvcTestResult cleared = putJson("/api/templates/" + id, Map.of("name", "Explain simply",
                "body", "Explain {{topic}}", "description", "", "tags", List.of()));
        assertThat((String) read(cleared, "$.description")).isEmpty();
        assertThat(list(cleared, "$.tags")).isEmpty();
    }

    @Test
    void anEditThatLeavesOutTheDescriptionAndTagsKeepsThem() {
        // what a client from before the library sends: only the name and the text
        long id = createId("Explain", "Explain {{topic}}", "Plain words", List.of("teach"));

        MvcTestResult edited = putJson("/api/templates/" + id, Map.of("name", "Explain", "body", "Explain {{topic}}!"));

        assertThat(edited).hasStatusOk();
        assertThat((String) read(edited, "$.body")).isEqualTo("Explain {{topic}}!");
        assertThat((String) read(edited, "$.description")).isEqualTo("Plain words");
        assertThat(list(edited, "$.tags")).containsExactly("teach");
    }

    @Test
    void refusesADescriptionOrTagsBeyondTheLimits() {
        refused(create(Map.of("name", "A", "body", "x", "description", "d".repeat(501))), 400, "500");
        List<String> eleven = IntStream.rangeClosed(1, 11).mapToObj(i -> "tag" + i).toList();
        refused(create(Map.of("name", "B", "body", "x", "tags", eleven)), 400, "10", "11");
        refused(create(Map.of("name", "C", "body", "x", "tags", List.of("t".repeat(41)))), 400, "40");
        refused(create(Map.of("name", "D", "body", "x", "tags", List.of("java, spring"))), 400, "comma");
        refused(create(Map.of("name", "F", "body", "x", "description", "nul\u0000")), 400, "NUL");
        assertThat(get("/api/templates").getResponse().getContentAsByteArray()).isEqualTo("[]".getBytes());

        // right at the limits: kept; a duplicate in another case doesn't count towards the 10
        List<String> ten = IntStream.rangeClosed(1, 10).mapToObj(i -> "tag" + i).collect(Collectors.toList());
        ten.add("TAG1");
        MvcTestResult full = create(Map.of("name", "Full", "body", "x", "description", "d".repeat(500),
                "tags", List.of("t".repeat(40))));
        assertThat(full).hasStatus(201);
        assertThat(create(Map.of("name", "Ten", "body", "x", "tags", ten))).hasStatus(201);
    }

    @Test
    void aTagIsOneLineWithSingleSpaces() {
        MvcTestResult created = create(Map.of("name", "Spaces", "body", "x",
                "tags", List.of("code\n  review", "\tdeep   dive ", "Code Review")));

        assertThat(list(created, "$.tags")).containsExactly("code review", "deep dive");
    }

    @Test
    void noBreakAndOtherUnicodeSpacesInATagAreSpacesToo() {
        // a no-break space (U+00A0), an ideographic space (U+3000), a thin space (U+2009), a line separator (U+2028)
        MvcTestResult created = create(Map.of("name", "Unicode spaces", "body", "x",
                "tags", List.of("\u00a0java\u00a0", "deep\u2009\u2009dive", "\u3000spring\u2028boot\u3000", "\u00a0")));

        assertThat(created).hasStatus(201);
        assertThat(list(created, "$.tags")).containsExactly("java", "deep dive", "spring boot");
    }

    @Test
    void noTagsAtAllIsNoTags() {
        Map<String, Object> request = new HashMap<>(Map.of("name", "Null tags", "body", "x"));
        request.put("tags", null);
        request.put("description", null);

        MvcTestResult created = create(request);

        assertThat(created).hasStatus(201);
        assertThat(list(created, "$.tags")).isEmpty();
        assertThat((String) read(created, "$.description")).isEmpty();
    }

    @Test
    void aListOfMoreThan100TagsIsRefusedBeforeItIsRead() {
        List<String> many = IntStream.rangeClosed(1, 101).mapToObj(i -> "same").toList();

        refused(create(Map.of("name", "Many", "body", "x", "tags", many)), 400, "10", "101");
        // 100 copies of one tag are one tag
        assertThat(list(create(Map.of("name", "Hundred", "body", "x", "tags", many.subList(0, 100))), "$.tags"))
                .containsExactly("same");
    }

    @Test
    void theDescriptionIsCountedInCharactersNotInUtf16Units() {
        String smile = "\uD83D\uDE00"; // one character, two UTF-16 units

        MvcTestResult fits = create(Map.of("name", "Fits", "body", "x", "description", smile.repeat(500)));
        assertThat(fits).hasStatus(201);
        assertThat((String) read(fits, "$.description")).isEqualTo(smile.repeat(500));
        refused(create(Map.of("name", "Over", "body", "x", "description", smile.repeat(501))), 400,
                "(501 characters)", "500");
    }

    @Test
    void anEmptyValueInTheDatabaseTagsIsLeftOut() {
        // only SQL typed by hand can put one there; the list and the slash commands still load
        jdbc.sql("insert into prompt_template(name, command, body, tags) values ('Odd', 'odd', 'x', '{a,NULL,b}')")
                .update();

        MvcTestResult all = get("/api/templates");

        assertThat(all).hasStatusOk();
        assertThat(list(all, "$[0].tags")).containsExactly("a", "b");
    }

    @Test
    void aStarIsSetOnceAndTakenOff() {
        long id = createId("Explain", "Explain {{topic}}", null, null);

        MvcTestResult starred = mvc.put().uri("/api/templates/{id}/star", id).exchange();
        assertThat(starred).hasStatusOk();
        String when = read(starred, "$.starredAt");
        assertThat(when).isNotBlank();
        // starring again keeps the first time
        assertThat((String) read(mvc.put().uri("/api/templates/{id}/star", id).exchange(), "$.starredAt"))
                .isEqualTo(when);
        assertThat((String) read(get("/api/templates/{id}", id), "$.starredAt")).isEqualTo(when);

        assertThat(mvc.delete().uri("/api/templates/{id}/star", id).exchange()).hasStatus(204);
        assertThat(value(get("/api/templates/{id}", id), "$.starredAt")).isNull();

        refused(mvc.put().uri("/api/templates/{id}/star", 999).exchange(), 404, "#999");
        refused(mvc.delete().uri("/api/templates/{id}/star", 999).exchange(), 404, "#999");
    }

    @Test
    void usesAreCountedWithoutChangingThePrompt() {
        long id = createId("Explain", "Explain {{topic}}", null, null);
        String updatedAt = read(get("/api/templates/{id}", id), "$.updatedAt");

        MvcTestResult first = used(id);
        assertThat(first).hasStatusOk();
        assertThat(readLong(first, "$.useCount")).isEqualTo(1);
        String firstUse = read(first, "$.lastUsedAt");
        assertThat(firstUse).isNotBlank();
        MvcTestResult second = used(id);
        assertThat(readLong(second, "$.useCount")).isEqualTo(2);

        MvcTestResult now = get("/api/templates/{id}", id);
        assertThat(readLong(now, "$.useCount")).isEqualTo(2);
        assertThat((String) read(now, "$.updatedAt")).as("a use is not an edit").isEqualTo(updatedAt);
        refused(used(999), 404, "#999");
    }

    @Test
    void usesCountedAtTheSameTimeAreEachCounted() {
        // 50 copies at once (several tabs, AI tools running the slash command): none is lost
        long id = createId("Explain", "Explain {{topic}}", null, null);
        int uses = 50;
        URI uri = URI.create("http://localhost:" + port + "/api/templates/" + id + "/used");
        HttpRequest use = HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.noBody()).build();

        try (HttpClient http = HttpClient.newHttpClient()) {
            List<Integer> statuses = IntStream.range(0, uses)
                    .mapToObj(i -> http.sendAsync(use, HttpResponse.BodyHandlers.discarding())
                            .thenApply(HttpResponse::statusCode))
                    .toList().stream().map(CompletableFuture::join).toList();
            assertThat(statuses).containsOnly(200);
        }

        assertThat(readLong(get("/api/templates/{id}", id), "$.useCount")).isEqualTo(uses);
    }

    @Test
    void aUseAnswersWithTheNewCountOnly() {
        long id = createId("Explain", "Explain {{topic}}", "Plain words", List.of("teach"));

        MvcTestResult used = used(id);

        assertThat(used).hasStatusOk();
        assertThat(readLong(used, "$.useCount")).isEqualTo(1);
        assertThat((String) read(used, "$.lastUsedAt")).isEqualTo(read(get("/api/templates/{id}", id), "$.lastUsedAt"));
        Map<String, Object> answer = read(used, "$");
        assertThat(answer).containsOnlyKeys("useCount", "lastUsedAt");
    }

    @Test
    void tagsStarsAndUsesTravelWithBackups() {
        long id = createId("Code review", "Review {{file}}\r\n", "Finds bugs", List.of("Java", "review"));
        createId("Plain", "Just text", null, null);
        mvc.put().uri("/api/templates/{id}/star", id).exchange();
        used(id);
        used(id);
        used(id);
        MvcTestResult before = get("/api/templates/{id}", id);
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        jdbc.sql("TRUNCATE prompt_template RESTART IDENTITY").update(); // another PC
        MvcTestResult restored = mvc.post().uri("/api/backup/import").contentType("application/gzip").content(export)
                .exchange();

        assertThat(restored).hasStatusOk();
        assertThat(readLong(restored, "$.templatesImported")).isEqualTo(2);
        MvcTestResult all = get("/api/templates");
        assertThat(list(all, "$[*].name")).containsExactly("Code review", "Plain");
        assertThat((String) read(all, "$[0].body")).isEqualTo("Review {{file}}\r\n");
        assertThat((String) read(all, "$[0].command")).isEqualTo("code-review");
        assertThat((String) read(all, "$[0].description")).isEqualTo("Finds bugs");
        assertThat(list(all, "$[0].tags")).containsExactly("Java", "review");
        assertThat((String) read(all, "$[0].starredAt")).isEqualTo(read(before, "$.starredAt"));
        assertThat(readLong(all, "$[0].useCount")).isEqualTo(3);
        assertThat((String) read(all, "$[0].lastUsedAt")).isEqualTo(read(before, "$.lastUsedAt"));
        assertThat(list(all, "$[1].tags")).isEmpty();
        assertThat(value(all, "$[1].starredAt")).isNull();
        assertThat(readLong(all, "$[1].useCount")).isZero();
    }

    @Test
    void aBackupFromBeforeTheLibraryRestoresWithNoTagsNoStarAndNoUses() {
        MvcTestResult restored = importJson("""
                {"format":"promptbackup-export","version":2,"templates":[{"id":4,"name":"Old one",
                 "body":"Hi {{name}}","createdAt":"2026-12-01T10:00:00Z","updatedAt":"2026-12-02T10:00:00Z"}]}""");

        assertThat(restored).hasStatusOk();
        assertThat(readLong(restored, "$.templatesImported")).isEqualTo(1);
        MvcTestResult all = get("/api/templates");
        assertThat((String) read(all, "$[0].description")).isEmpty();
        assertThat(list(all, "$[0].tags")).isEmpty();
        assertThat(value(all, "$[0].starredAt")).isNull();
        assertThat(readLong(all, "$[0].useCount")).isZero();
        assertThat(value(all, "$[0].lastUsedAt")).isNull();
        assertThat((String) read(all, "$[0].createdAt")).isEqualTo("2026-12-01T10:00:00Z");
    }

    @Test
    void fieldsThisVersionDoesNotKnowAreLeftOutOfARestore() {
        // what an older version does with a newer backup: it reads what it knows (since 1.8.0 every version does)
        MvcTestResult restored = importJson("""
                {"format":"promptbackup-export","version":2,"templates":[{"id":4,"name":"Later one",
                 "body":"Hi","tags":["a"],"colour":"teal","folder":{"name":"x"}}],"somethingNew":[1,2]}""");

        assertThat(restored).hasStatusOk();
        assertThat(readLong(restored, "$.templatesImported")).isEqualTo(1);
        assertThat(list(get("/api/templates"), "$[0].tags")).containsExactly("a");
    }

    @Test
    void aRestoredPromptWithANegativeUseCountStartsAtZero() {
        importJson("""
                {"format":"promptbackup-export","version":2,"templates":[{"id":4,"name":"Odd","body":"x",
                 "useCount":-5}]}""");

        assertThat(readLong(get("/api/templates"), "$[0].useCount")).isZero();
    }
}
