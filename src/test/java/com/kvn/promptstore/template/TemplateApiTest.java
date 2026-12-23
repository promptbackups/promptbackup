package com.kvn.promptstore.template;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Prompt templates: prompts people reuse, kept under a name, with {{fields}} filled in each time. Each one is also a
 * slash command in AI tools connected over MCP (McpServerTest), so its command name comes from its name.
 */
class TemplateApiTest extends ApiTestSupport {

    private MvcTestResult create(String name, String body) {
        return postJson("/api/templates", Map.of("name", name, "body", body));
    }

    private long createId(String name, String body) {
        MvcTestResult created = create(name, body);
        assertThat(created).hasStatus(201);
        return readLong(created, "$.id");
    }

    private void refused(MvcTestResult result, int status, String reason) {
        assertThat(result).hasStatus(status);
        assertThat((String) read(result, "$.detail")).contains(reason);
    }

    private List<String> names() {
        return read(get("/api/templates"), "$[*].name");
    }

    private MvcTestResult importGzip(byte[] body) {
        return mvc.post().uri("/api/backup/import").contentType("application/gzip").content(body).exchange();
    }

    @Test
    void aPromptIsKeptWithItsFieldsAndCommand() {
        MvcTestResult created = create("  Security review (strict) ",
                "Review {{file}} for {{ risk level }} issues.\r\nList each one with a fix.\r\n");

        assertThat(created).hasStatus(201);
        assertThat((String) read(created, "$.name")).isEqualTo("Security review (strict)");
        assertThat((String) read(created, "$.command")).isEqualTo("security-review-strict");
        assertThat((String) read(created, "$.body"))
                .isEqualTo("Review {{file}} for {{ risk level }} issues.\r\nList each one with a fix.\r\n");
        assertThat(list(created, "$.fields[*].id")).containsExactly("file", "risk_level");
        assertThat(list(created, "$.fields[*].label")).containsExactly("file", "risk level");
        assertThat((String) read(created, "$.createdAt")).isNotBlank();
        assertThat((String) read(created, "$.updatedAt")).isNotBlank();
    }

    @Test
    void commandsAreLowercaseWordsJoinedByHyphens() {
        assertThat((String) read(create("Résumé tips: ATS", "x"), "$.command")).isEqualTo("resume-tips-ats");
        assertThat((String) read(create("日本語 レビュー", "x"), "$.command")).isEqualTo("日本語-レビュー");
        assertThat((String) read(create("हिंदी समीक्षा", "x"), "$.command")).isEqualTo("हिंदी-समीक्षा");
    }

    @Test
    void templatesAreListedByName() {
        createId("beta", "b");
        createId("Alpha", "a");
        createId("gamma", "g");

        assertThat(names()).containsExactly("Alpha", "beta", "gamma");
    }

    @Test
    void editingChangesTheNameAndTheText() {
        long id = createId("Explain", "Explain {{topic}}");

        MvcTestResult edited = putJson("/api/templates/" + id, Map.of("name", "Explain simply",
                "body", "Explain {{topic}} to a {{audience}}"));

        assertThat(edited).hasStatusOk();
        assertThat((String) read(edited, "$.command")).isEqualTo("explain-simply");
        assertThat(list(edited, "$.fields[*].id")).containsExactly("topic", "audience");
        assertThat(names()).containsExactly("Explain simply");
    }

    @Test
    void deletingRemovesIt() {
        long id = createId("Explain", "Explain {{topic}}");

        assertThat(mvc.delete().uri("/api/templates/" + id).exchange()).hasStatus(204);

        assertThat(names()).isEmpty();
        refused(mvc.delete().uri("/api/templates/" + id).exchange(), 404, "#" + id);
        refused(putJson("/api/templates/" + id, Map.of("name", "x", "body", "y")), 404, "#" + id);
    }

    @Test
    void twoTemplatesCannotShareACommand() {
        long review = createId("Code review", "Review {{code}}");
        long other = createId("Other", "x");

        refused(create("code-review", "y"), 409, "Code review");
        refused(putJson("/api/templates/" + other, Map.of("name", "CODE REVIEW!", "body", "z")), 409, "Code review");
        // keeping its own name is fine
        assertThat(putJson("/api/templates/" + review, Map.of("name", "Code Review", "body", "Review {{code}}!")))
                .hasStatusOk();
    }

    @Test
    void refusesWhatCannotBeUsed() {
        refused(create(" ", "x"), 400, "The prompt needs a name");
        refused(create("!!!", "x"), 400, "letter or digit");
        refused(create("x".repeat(81), "x"), 400, "80");
        refused(create("Empty", " \n "), 400, "The prompt needs some text");
        refused(create("Huge", "x".repeat(50_001)), 400, "50000");
        String many = IntStream.rangeClosed(1, 21).mapToObj(i -> "{{field " + i + "}}").collect(Collectors.joining(" "));
        refused(create("Many", many), 400, "20");
    }

    @Test
    void atMost200Templates() {
        jdbc.sql("insert into prompt_template(name, command, body) select 't' || n, 't' || n, 'x' "
                + "from generate_series(1, 200) n").update();

        refused(create("one more", "x"), 400, "Your prompt library already has 200 prompts");
    }

    @Test
    void templatesTravelWithBackups() {
        createId("Explain", "Explain {{topic}}\r\n");
        createId("Review", "Review {{file}}");
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();

        jdbc.sql("TRUNCATE prompt_template RESTART IDENTITY").update();
        MvcTestResult restored = importGzip(export);

        assertThat(restored).hasStatusOk();
        assertThat(readLong(restored, "$.templatesImported")).isEqualTo(2);
        assertThat(readLong(restored, "$.templatesSkipped")).isZero();
        MvcTestResult list = get("/api/templates");
        assertThat(list(list, "$[*].name")).containsExactly("Explain", "Review");
        assertThat((String) read(list, "$[0].body")).isEqualTo("Explain {{topic}}\r\n");

        // restoring the same file again adds nothing: the names are taken
        MvcTestResult again = importGzip(export);
        assertThat(readLong(again, "$.templatesImported")).isZero();
        assertThat(readLong(again, "$.templatesSkipped")).isEqualTo(2);
        assertThat(names()).hasSize(2);
    }
}
