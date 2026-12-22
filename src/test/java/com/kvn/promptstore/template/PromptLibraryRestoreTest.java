package com.kvn.promptstore.template;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Restoring the prompt library from a backup: a prompt that breaks today's limits (a file edited by hand, or from a
 * later version with looser ones) never fails the restore. What can be tidied is (tags, description, uses, times);
 * a prompt that can't be kept is left out and counted, and everything else in the file is restored.
 */
class PromptLibraryRestoreTest extends ApiTestSupport {

    private MvcTestResult restore(String templatesJson) {
        String file = """
                {"format":"promptbackup-export","version":2,"workspaces":[{"id":1,"name":"alpha"}],
                 "prompts":[{"id":1,"workspaceId":1,"prompt":"Kafka retry?","response":"Use a DLT."}],
                 "templates":[%s]}""".formatted(templatesJson);
        return mvc.post().uri("/api/backup/import").contentType(MediaType.APPLICATION_JSON).content(file).exchange();
    }

    private static String template(String name, String extra) {
        return "{\"id\":9,\"name\":\"" + name + "\",\"body\":\"Body of " + name + "\"" + extra + "}";
    }

    private MvcTestResult restored(String name) {
        long id = jdbc.sql("select id from prompt_template where name = ?").param(name).query(Long.class).single();
        return get("/api/templates/{id}", id);
    }

    private void restoredWithItsChat(MvcTestResult result) {
        assertThat(result).hasStatusOk();
        assertThat(readLong(result, "$.promptsImported")).as("the chat in the same file").isEqualTo(1);
    }

    @Test
    void tagsBeyondTheLimitsAreTidiedNotRefused() {
        String tags = json.writeValueAsString(List.of("one", "ONE", " two\u00a0 ", "x".repeat(41), "a,b", "nul\u0000",
                "", "  ", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve"));

        MvcTestResult result = restore(template("Many tags", ",\"tags\":" + tags));

        restoredWithItsChat(result);
        assertThat(readLong(result, "$.templatesImported")).isEqualTo(1);
        // duplicates, over-long ones and ones that can't be a tag go; the first 10 others stay
        assertThat(list(restored("Many tags"), "$.tags")).containsExactly("one", "two", "three", "four", "five",
                "six", "seven", "eight", "nine", "ten");
    }

    @Test
    void aHugeListOfTagsKeepsTheFirstTen() {
        List<String> many = IntStream.range(0, 200_000).mapToObj(i -> "t" + i).toList();

        MvcTestResult result = restore(template("Huge", ",\"tags\":" + json.writeValueAsString(many)));

        restoredWithItsChat(result);
        assertThat(list(restored("Huge"), "$.tags")).containsExactlyElementsOf(many.subList(0, 10));
    }

    @Test
    void aDescriptionOver500CharactersIsCut() {
        String smiles = "\uD83D\uDE00".repeat(600); // 600 characters, 1,200 UTF-16 units
        MvcTestResult result = restore(String.join(",",
                template("Long", ",\"description\":\"" + "d".repeat(501) + "\""),
                template("Smiles", ",\"description\":\"" + smiles + "\""),
                template("Nul", ",\"description\":\"a\\u0000b\"")));

        restoredWithItsChat(result);
        assertThat(readLong(result, "$.templatesImported")).isEqualTo(3);
        assertThat((String) read(restored("Long"), "$.description")).isEqualTo("d".repeat(500));
        assertThat((String) read(restored("Smiles"), "$.description")).isEqualTo("\uD83D\uDE00".repeat(500));
        assertThat((String) read(restored("Nul"), "$.description")).isEqualTo("ab");
    }

    @Test
    void aUseCountIsKeptBetweenZeroAndTheMostThatCanBeCounted() {
        MvcTestResult result = restore(String.join(",",
                template("Top", ",\"useCount\":2147483647"),
                template("Over", ",\"useCount\":2147483648"),
                template("Below", ",\"useCount\":-5"),
                template("Plain", ",\"useCount\":42")));

        restoredWithItsChat(result);
        assertThat(readLong(restored("Top"), "$.useCount")).isEqualTo(TemplateService.MAX_USES);
        assertThat(readLong(restored("Over"), "$.useCount")).isEqualTo(TemplateService.MAX_USES);
        assertThat(readLong(restored("Below"), "$.useCount")).isZero();
        assertThat(readLong(restored("Plain"), "$.useCount")).isEqualTo(42);

        // at the most, a use is still counted: the count stays there and the time moves
        long top = readLong(restored("Top"), "$.id");
        MvcTestResult used = mvc.post().uri("/api/templates/{id}/used", top).exchange();
        assertThat(used).hasStatusOk();
        assertThat(readLong(used, "$.useCount")).isEqualTo(TemplateService.MAX_USES);
        assertThat((String) read(used, "$.lastUsedAt")).isNotBlank();
    }

    @Test
    void timesInTheFutureBecomeTheRestoreTime() {
        Instant before = Instant.now().minusSeconds(1);
        MvcTestResult result = restore(String.join(",",
                template("Future", ",\"createdAt\":\"2999-01-01T00:00:00Z\",\"updatedAt\":\"2999-01-01T00:00:00Z\","
                        + "\"starredAt\":\"2999-01-01T00:00:00Z\",\"lastUsedAt\":\"2999-01-01T00:00:00Z\","
                        + "\"useCount\":3"),
                template("Far", ",\"lastUsedAt\":\"+999999-12-31T23:59:59Z\","
                        + "\"starredAt\":\"-999999-01-01T00:00:00Z\""),
                template("Past", ",\"createdAt\":\"2026-11-01T10:00:00Z\",\"starredAt\":\"2026-11-02T10:00:00Z\","
                        + "\"lastUsedAt\":\"2026-11-03T10:00:00Z\"")));
        Instant after = Instant.now().plusSeconds(1);

        restoredWithItsChat(result);
        MvcTestResult future = restored("Future");
        for (String time : List.of("createdAt", "updatedAt", "starredAt", "lastUsedAt")) {
            assertThat(Instant.parse(read(future, "$." + time))).as(time).isBetween(before, after);
        }
        MvcTestResult far = restored("Far");
        assertThat(Instant.parse(read(far, "$.lastUsedAt"))).isBetween(before, after);
        assertThat(Instant.parse(read(far, "$.starredAt"))).as("still starred").isBetween(before, after);
        MvcTestResult past = restored("Past");
        assertThat((String) read(past, "$.createdAt")).isEqualTo("2026-11-01T10:00:00Z");
        assertThat((String) read(past, "$.starredAt")).isEqualTo("2026-11-02T10:00:00Z");
        assertThat((String) read(past, "$.lastUsedAt")).isEqualTo("2026-11-03T10:00:00Z");
    }

    @Test
    void aPromptThatCantBeKeptIsLeftOutAndCountedAndTheRestIsRestored() {
        MvcTestResult result = restore(String.join(",",
                "{\"id\":1,\"name\":\"  \",\"body\":\"no name\"}",
                "{\"id\":2,\"name\":\"No text\",\"body\":\"\"}",
                "{\"id\":3,\"name\":\"" + "n".repeat(81) + "\",\"body\":\"name too long\"}",
                "{\"id\":4,\"name\":\"Too long\",\"body\":\"" + "b".repeat(TemplateService.MAX_BODY + 1) + "\"}",
                "{\"id\":5,\"name\":\"Nul in the text\",\"body\":\"a\\u0000b\"}", // it can't be stored
                template("Fine", ",\"tags\":[\"kept\"]")));

        restoredWithItsChat(result);
        assertThat(readLong(result, "$.templatesImported")).isEqualTo(1);
        assertThat(readLong(result, "$.templatesInvalid")).isEqualTo(5);
        assertThat(readLong(result, "$.templatesSkipped")).isZero();
        assertThat(list(get("/api/templates"), "$[*].name")).containsExactly("Fine");
        assertThat(list(restored("Fine"), "$.tags")).containsExactly("kept");
    }

    @Test
    void theResultSaysWhichPromptsWereAlreadyThereAndWhichFoundTheLibraryFull() {
        postJson("/api/templates", Map.of("name", "Explain", "body", "Explain {{topic}}"));
        String values = IntStream.range(1, TemplateService.MAX_TEMPLATES)
                .mapToObj(i -> "('Filler " + i + "', 'filler-" + i + "', 'x')").collect(Collectors.joining(","));
        jdbc.sql("insert into prompt_template(name, command, body) values " + values).update();

        MvcTestResult result = restore(String.join(",", template("Explain", ""), template("New one", ""),
                template("Another", ""), "{\"id\":4,\"name\":\"\",\"body\":\"x\"}"));

        restoredWithItsChat(result);
        assertThat(readLong(result, "$.templatesImported")).isZero();
        assertThat(readLong(result, "$.templatesSkipped")).as("already there").isEqualTo(1);
        assertThat(readLong(result, "$.templatesLibraryFull")).isEqualTo(2);
        assertThat(readLong(result, "$.templatesInvalid")).isEqualTo(1);
        assertThat(list(get("/api/templates"), "$")).hasSize(TemplateService.MAX_TEMPLATES);
    }

    @Test
    void aPromptWithANulCharacterIsInvalidEvenWhenTheLibraryIsFull() {
        fillTheLibrary();

        MvcTestResult result = restore(String.join(",",
                "{\"id\":1,\"name\":\"Nul in the text\",\"body\":\"a\\u0000b\"}",
                "{\"id\":2,\"name\":\"Nul in the name\\u0000\",\"body\":\"nul in name\"}"));

        restoredWithItsChat(result);
        assertThat(readLong(result, "$.templatesLibraryFull")).as("not the reason they were left out").isZero();
        assertThat(readLong(result, "$.templatesInvalid")).isEqualTo(2);
    }

    @Test
    void aPromptWithANulCharacterIsRefusedWithASayWhy() {
        for (Map<String, String> sent : List.of(Map.of("name", "Nul in the text", "body", "a\u0000b"),
                Map.of("name", "Nul in the name\u0000", "body", "text"))) {
            MvcTestResult result = postJson("/api/templates", sent);

            assertThat(result).hasStatus(400);
            assertThat((String) read(result, "$.detail")).contains("NUL character");
        }
        assertThat(list(get("/api/templates"), "$")).isEmpty();
    }

    private void fillTheLibrary() {
        String values = IntStream.range(0, TemplateService.MAX_TEMPLATES)
                .mapToObj(i -> "('Filler " + i + "', 'filler-" + i + "', 'x')").collect(Collectors.joining(","));
        jdbc.sql("insert into prompt_template(name, command, body) values " + values).update();
    }
}
