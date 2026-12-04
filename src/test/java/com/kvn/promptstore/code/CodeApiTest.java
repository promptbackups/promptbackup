package com.kvn.promptstore.code;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import com.kvn.promptstore.ApiTestSupport;

/**
 * The code library: every fenced code block of the saved answers, newest first, searchable inside the code and by
 * language, ready to copy. It keeps in step with the answers (saved, edited, deleted) and reads answers saved before
 * it existed, or restored from a backup, in the background.
 */
class CodeApiTest extends ApiTestSupport {

    private static final String LIST_FILES = """
            Use:
            ```bash
            ls -la
            ```
            or in Python:
            ```python
            import os
            print(os.listdir())
            ```
            """;

    private long answer(String workspace, String prompt, String response) {
        return answer(workspace, prompt, response, null);
    }

    private long answer(String workspace, String prompt, String response, String capturedAt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspace", workspace);
        body.put("prompt", prompt);
        body.put("response", response);
        body.put("model", "claude-opus-5-5");
        if (capturedAt != null) {
            body.put("capturedAt", capturedAt);
        }
        MvcTestResult saved = postJson("/api/prompts", body);
        assertThat(saved).hasStatus(201);
        return readLong(saved, "$.id");
    }

    /** {@code query} is a URI template: search text goes in {@code vars}, so it is encoded once. */
    private MvcTestResult code(String query, Object... vars) {
        MvcTestResult result = get("/api/code" + query, vars);
        assertThat(result).hasStatusOk();
        return result;
    }

    private long total(String query, Object... vars) {
        return readLong(code(query, vars), "$.total");
    }

    private List<String> codes(String query, Object... vars) {
        return read(code(query, vars), "$.items[*].code");
    }

    private CodeService service() {
        return getBean(CodeService.class);
    }

    @Test
    void savingAnAnswerFindsItsCode() {
        long id = answer("alpha", "How do I list files?\nIn any language", LIST_FILES);

        MvcTestResult result = code("");
        assertThat(readLong(result, "$.total")).isEqualTo(2);
        assertThat(readLong(result, "$.pending")).isZero();
        assertThat((List<String>) read(result, "$.items[*].language")).containsExactly("shell", "python");
        assertThat((String) read(result, "$.items[1].code")).isEqualTo("import os\nprint(os.listdir())");
        assertThat(readLong(result, "$.items[1].lines")).isEqualTo(2);
        assertThat(readLong(result, "$.items[1].promptId")).isEqualTo(id);
        assertThat(readLong(result, "$.items[1].position")).isEqualTo(2);
        assertThat((String) read(result, "$.items[1].workspace")).isEqualTo("alpha");
        assertThat((String) read(result, "$.items[1].question")).isEqualTo("How do I list files?");
        assertThat((String) read(result, "$.items[1].model")).isEqualTo("claude-opus-5-5");
        assertThat((Boolean) read(result, "$.items[1].truncated")).isFalse();
        assertThat((Boolean) read(result, "$.items[1].starred")).isFalse();
        assertThat((List<String>) read(result, "$.languages[*].language")).containsExactly("python", "shell");
        assertThat((List<Integer>) read(result, "$.languages[*].count")).containsExactly(1, 1);
    }

    @Test
    void anAnswerWithoutCodeAddsNothing() {
        answer("alpha", "Explain retries", "Retry with backoff and `jitter`.");
        assertThat(total("")).isZero();
        assertThat((List<?>) read(code(""), "$.languages")).isEmpty();
    }

    @Test
    void everyWordMustAppearInTheCodeIgnoringCase() {
        answer("alpha", "Run Postgres", "```sh\ndocker run -d --name db postgres:17\n```\n```sh\ndocker ps\n```");
        answer("alpha", "Query", "```sql\nSELECT * FROM users WHERE name LIKE 'a_b%';\n```");
        answer("alpha", "Variables", "```js\nconst axb = 100;\n```"); // what a wildcard _ or % would match

        assertThat(codes("?q={q}", "DOCKER postgres")).containsExactly("docker run -d --name db postgres:17");
        assertThat(total("?q={q}", "docker")).isEqualTo(2);
        assertThat(total("?q={q}", "\"run -d\"")).isEqualTo(1); // one phrase; "-" is code, never "exclude"
        assertThat(total("?q={q}", "\"d run\"")).isZero();
        // % and _ are plain characters, not wildcards
        assertThat(codes("?q={q}", "a_b")).containsExactly("SELECT * FROM users WHERE name LIKE 'a_b%';");
        assertThat(codes("?q={q}", "%")).containsExactly("SELECT * FROM users WHERE name LIKE 'a_b%';");
        assertThat(total("?q={q}", "a_b%%")).isZero();
    }

    @Test
    void languageFilterAndLanguageCounts() {
        answer("alpha", "Two scripts", "```py\na = 1\n```\n```python\nb = 2\n```\n```bash\necho hi\n```");

        MvcTestResult python = code("?language=python");
        assertThat(readLong(python, "$.total")).isEqualTo(2);
        // the counts leave the language filter out, so every language stays one click away
        assertThat((List<String>) read(python, "$.languages[*].language")).containsExactly("python", "shell");
        assertThat((List<Integer>) read(python, "$.languages[*].count")).containsExactly(2, 1);
        assertThat(total("?language=py")).isEqualTo(2); // labels work as well as names
        assertThat(total("?language=rust")).isZero();
        // the counts follow the search text
        assertThat((List<String>) read(code("?q=echo"), "$.languages[*].language")).containsExactly("shell");
    }

    @Test
    void workspaceStarredAndDateFilters() {
        long older = answer("alpha", "Old", "```sh\necho old\n```", "2026-01-10T10:00:00Z");
        long newer = answer("beta", "New", "```sh\necho new\n```", "2026-03-10T10:00:00Z");
        assertThat(mvc.put().uri("/api/prompts/{id}/star", newer).exchange()).hasStatusOk();
        long beta = readLong(get("/api/prompts/{id}", newer), "$.workspaceId");

        assertThat(codes("?workspaceId=" + beta)).containsExactly("echo new");
        assertThat(codes("?starred=true")).containsExactly("echo new");
        assertThat((Boolean) read(code("?starred=true"), "$.items[0].starred")).isTrue();
        assertThat(codes("?to=2026-02-01")).containsExactly("echo old");
        assertThat(codes("?from=2026-02-01")).containsExactly("echo new");
        assertThat(total("?from=2026-01-01&to=2026-12-31")).isEqualTo(2);
        assertThat(older).isNotEqualTo(newer);
    }

    @Test
    void newestAnswersFirstAPageAtATime() {
        answer("alpha", "first", "```sh\necho 1\n```", "2026-01-01T10:00:00Z");
        answer("alpha", "third", "```sh\necho 3\n```\n```sh\necho 3b\n```", "2026-01-03T10:00:00Z");
        answer("alpha", "second", "```sh\necho 2\n```", "2026-01-02T10:00:00Z");

        assertThat(codes("")).containsExactly("echo 3", "echo 3b", "echo 2", "echo 1");
        MvcTestResult second = code("?page=1&size=3");
        assertThat((List<String>) read(second, "$.items[*].code")).containsExactly("echo 1");
        assertThat(readLong(second, "$.total")).isEqualTo(4);
        assertThat(readLong(second, "$.page")).isEqualTo(1);
        assertThat(readLong(second, "$.size")).isEqualTo(3);
    }

    @Test
    void editingAnAnswerRedoesItsCode() {
        long id = answer("alpha", "Hello", LIST_FILES);
        assertThat(putJson("/api/prompts/" + id, Map.of("response", "Now in Rust:\n```rust\nfn main() {}\n```")))
                .hasStatusOk();
        assertThat(codes("")).containsExactly("fn main() {}");
        assertThat((List<String>) read(code(""), "$.languages[*].language")).containsExactly("rust");
    }

    @Test
    void deletingAnAnswerDeletesItsCode() {
        long id = answer("alpha", "Hello", LIST_FILES);
        assertThat(mvc.delete().uri("/api/prompts/{id}", id).exchange()).hasStatus(204);
        assertThat(total("")).isZero();
    }

    @Test
    void answersSavedBeforeTheCodeLibraryAreReadInTheBackground() {
        answer("alpha", "Hello", LIST_FILES);
        // as an answer saved by an older version looks: never read for code
        jdbc.sql("delete from code_block").update();
        jdbc.sql("update prompt_entry set code_version = 0").update();
        MvcTestResult before = code("");
        assertThat(readLong(before, "$.total")).isZero();
        assertThat(readLong(before, "$.pending")).isEqualTo(1);

        assertThat(service().indexPending(100)).isEqualTo(1);
        MvcTestResult after = code("");
        assertThat(readLong(after, "$.total")).isEqualTo(2);
        assertThat(readLong(after, "$.pending")).isZero();
        assertThat(service().indexPending(100)).isZero();
    }

    @Test
    void answersRestoredFromABackupAreReadInTheBackground() {
        answer("alpha", "Hello", LIST_FILES);
        byte[] export = mvc.get().uri("/api/backup/export").exchange().getResponse().getContentAsByteArray();
        jdbc.sql("TRUNCATE workspace, attachment RESTART IDENTITY CASCADE").update();
        assertThat(mvc.post().uri("/api/backup/import").contentType("application/gzip").content(export).exchange())
                .hasStatusOk();

        assertThat(readLong(code(""), "$.pending")).isEqualTo(1);
        service().indexPending(100);
        assertThat(codes("")).containsExactly("ls -la", "import os\nprint(os.listdir())");
    }

    @Test
    void longCodeIsCutInTheListButWholeOnItsOwn() {
        String line = "x".repeat(99) + "\n";
        String longCode = line.repeat(300).stripTrailing(); // 30,000 characters on 300 lines
        answer("alpha", "Big file", "```text\n" + longCode + "\n```");

        MvcTestResult list = code("");
        String cut = read(list, "$.items[0].code");
        assertThat((Boolean) read(list, "$.items[0].truncated")).isTrue();
        assertThat(cut.length()).isLessThanOrEqualTo(CodeService.LIST_CHARS);
        assertThat(longCode).startsWith(cut + "\n"); // cut at the end of a line
        assertThat(readLong(list, "$.items[0].lines")).isEqualTo(300);

        long id = readLong(list, "$.items[0].id");
        MvcTestResult whole = get("/api/code/{id}", id);
        assertThat(whole).hasStatusOk();
        assertThat((String) read(whole, "$.code")).isEqualTo(longCode);
        assertThat((String) read(whole, "$.language")).isEqualTo("text");
    }

    @Test
    void aBlockThatIsGoneIsNotFound() {
        MvcTestResult missing = get("/api/code/{id}", 999);
        assertThat(missing).hasStatus(404);
        assertThat((String) read(missing, "$.detail")).contains("Code block #999 doesn't exist");
    }

    @Test
    void badFiltersAreRefusedInPlainWords() {
        MvcTestResult dates = get("/api/code?from=2026-03-01&to=2026-02-01");
        assertThat(dates).hasStatus(400);
        assertThat((String) read(dates, "$.detail")).contains("start date");
        assertThat(get("/api/code?from=yesterday")).hasStatus(400);
        MvcTestResult tooLong = get("/api/code?q=" + "a".repeat(2001));
        assertThat(tooLong).hasStatus(400);
        assertThat((String) read(tooLong, "$.detail")).contains("too long");
    }

    @Test
    void workspacesCountTheirCodeBlocks() {
        answer("alpha", "Hello", LIST_FILES);
        answer("beta", "Nothing", "No code here.");
        MvcTestResult list = get("/api/workspaces");
        assertThat((List<String>) read(list, "$[*].name")).containsExactly("alpha", "beta");
        assertThat((List<Integer>) read(list, "$[*].codeCount")).containsExactly(2, 0);
    }
}
