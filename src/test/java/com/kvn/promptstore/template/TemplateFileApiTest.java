package com.kvn.promptstore.template;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.kvn.promptstore.ApiTestSupport;

/**
 * Prompts in files (PBACKUP-28): a CSV or JSON file is previewed and then imported into the prompt library, and the
 * library is exported as such a file, with a check for keys and passwords first.
 */
class TemplateFileApiTest extends ApiTestSupport {

    private MvcTestResult send(String uri, byte[] file) {
        return mvc.post().uri(uri).contentType("application/octet-stream").content(file).exchange();
    }

    private MvcTestResult preview(String file) {
        return send("/api/templates/import/preview", file.getBytes(StandardCharsets.UTF_8));
    }

    private MvcTestResult importFile(String file) {
        return send("/api/templates/import", file.getBytes(StandardCharsets.UTF_8));
    }

    private long create(String name, String body, String description, List<String> tags) {
        MvcTestResult created = postJson("/api/templates",
                Map.of("name", name, "body", body, "description", description, "tags", tags));
        assertThat(created).hasStatus(201);
        return readLong(created, "$.id");
    }

    private List<String> names() {
        return list(get("/api/templates"), "$[*].name");
    }

    private String body(String name) {
        return TemplateFileApiTest.<String>list(get("/api/templates"), "$[?(@.name == '" + name + "')].body").get(0);
    }

    private static String file(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void thePreviewMarksEachPromptAndChangesNothing() {
        create("Explain", "Explain {{topic}}", "", List.of());

        MvcTestResult preview = preview("""
                name,prompt,description,tags
                Explain,Explain {{topic}},,
                Review,Review {{file}},Finds bugs,"java, review"
                Explain,Explain {{topic}} simply,,
                ,No name here,,
                Empty,,,
                """);

        assertThat(preview).hasStatusOk();
        assertThat(list(preview, "$.items[*].status"))
                .containsExactly("ALREADY_THERE", "NEW", "NEW", "NOT_IMPORTABLE", "NOT_IMPORTABLE");
        assertThat(list(preview, "$.items[*].name"))
                .containsExactly("Explain", "Review", "Explain (2)", "", "Empty");
        assertThat((String) read(preview, "$.items[3].reason")).contains("needs a name");
        assertThat((String) read(preview, "$.items[4].reason")).contains("needs some text");
        assertThat((String) read(preview, "$.items[2].reason")).contains("taken");
        assertThat((Integer) read(preview, "$.added")).isEqualTo(2);
        assertThat((Integer) read(preview, "$.alreadyThere")).isEqualTo(1);
        assertThat((Integer) read(preview, "$.notImportable")).isEqualTo(2);
        assertThat(names()).containsExactly("Explain");
    }

    /** A file of {@code count} prompts that differ from those of another {@code prefix}. */
    private static String many(String prefix, int count) {
        return "name,prompt\n" + IntStream.range(0, count).mapToObj(i -> prefix + i + ",text " + prefix + i)
                .collect(Collectors.joining("\n"));
    }

    /**
     * Runs both at the same moment: the table takes no new row until both wait, one for it, the other for it or for
     * its turn.
     */
    private List<MvcTestResult> atOnce(Callable<MvcTestResult> one, Callable<MvcTestResult> other) throws Exception {
        TransactionTemplate tx = new TransactionTemplate(getBean(PlatformTransactionManager.class));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<MvcTestResult>> both = new ArrayList<>();
            tx.executeWithoutResult(status -> {
                jdbc.sql("lock table prompt_template in share mode").update(); // read, not written
                both.add(pool.submit(one));
                both.add(pool.submit(other));
                Instant until = Instant.now().plusSeconds(20);
                while (jdbc.sql("select count(*) from pg_locks where not granted").query(Long.class).single() < 2) {
                    assertThat(Instant.now()).as("both wait").isBefore(until);
                    Thread.onSpinWait();
                }
            });
            return List.of(both.get(0).get(60, TimeUnit.SECONDS), both.get(1).get(60, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void twoImportsAtOnceNeverPassTheLimit() throws Exception {
        assertThat(importFile(many("kept", 190))).hasStatusOk();

        List<MvcTestResult> both = atOnce(() -> importFile(many("one", 20)), () -> importFile(many("two", 20)));

        assertThat(both).allSatisfy(result -> assertThat(result).hasStatusOk());
        assertThat(names()).hasSize(TemplateService.MAX_TEMPLATES);
        assertThat((Integer) read(both.get(0), "$.added") + (Integer) read(both.get(1), "$.added")).isEqualTo(10);
    }

    @Test
    void savingAPromptWhileAFileIsImportedNeverPassesTheLimit() throws Exception {
        assertThat(importFile(many("kept", 199))).hasStatusOk();

        atOnce(() -> importFile(many("one", 1)),
                () -> postJson("/api/templates", Map.of("name", "Saved by hand", "body", "text")));

        assertThat(names()).hasSize(TemplateService.MAX_TEMPLATES);
    }

    @Test
    void theLibraryIsExportedToPromptBackupsOwnPageNeverToAnotherSite() {
        create("Explain", "Explain {{topic}}", "", List.of());

        MvcTestResult refused = mvc.get().uri("/api/templates/export").header("Sec-Fetch-Site", "cross-site")
                .exchange();

        assertThat(refused).hasStatus(403);
        assertThat((String) read(refused, "$.detail")).isEqualTo("Prompts are exported only from PromptBackup's own "
                + "page: open PromptBackup on this computer and choose Export… in the Prompt library.");
        assertThat(file(refused)).doesNotContain("Explain {{topic}}");
        for (String site : new String[] {"same-origin", "none", null}) {
            var request = mvc.get().uri("/api/templates/export");
            MvcTestResult ok = (site == null ? request : request.header("Sec-Fetch-Site", site)).exchange();
            assertThat(ok).as(String.valueOf(site)).hasStatusOk();
            assertThat(file(ok)).contains("Explain {{topic}}");
        }
    }

    @Test
    void confirmingAddsTheNewOnesAsSlashCommands() {
        create("Explain", "Explain {{topic}}", "", List.of());

        MvcTestResult imported = importFile("""
                name,prompt
                Explain,Explain {{topic}}
                Explain,Explain it twice
                """);

        assertThat(imported).hasStatusOk();
        assertThat((Integer) read(imported, "$.added")).isEqualTo(1);
        assertThat(list(get("/api/templates"), "$[*].command")).containsExactly("explain", "explain-2");
        assertThat(body("Explain (2)")).isEqualTo("Explain it twice");
        // once more: both are there now
        MvcTestResult again = importFile("name,prompt\nExplain,Explain it twice\n");
        assertThat((Integer) read(again, "$.added")).isZero();
        assertThat((Integer) read(again, "$.alreadyThere")).isEqualTo(1);
    }

    @Test
    void twoRowsOfOneNameInAFileGetDifferentNames() {
        MvcTestResult imported = importFile("name,prompt\nA,one\nA,two\nA,one\n");

        assertThat(list(imported, "$.items[*].status")).containsExactly("NEW", "NEW", "ALREADY_THERE");
        assertThat(names()).containsExactly("A", "A (2)");
    }

    @Test
    void aLongTakenNameIsShortenedSoTheNumberFitsInTheCommand() {
        String name = "n".repeat(80);
        create(name, "one", "", List.of());

        MvcTestResult imported = importFile("name,prompt\n" + name + ",two\n" + name + ",three\n");

        assertThat((Integer) read(imported, "$.added")).isEqualTo(2);
        assertThat(list(get("/api/templates"), "$[*].command"))
                .contains("n".repeat(62) + "-2", "n".repeat(62) + "-3");
    }

    @Test
    void csvIsReadByTheRulesWithOrWithoutAByteOrderMark() {
        String text = "Say \"hi\", then:\r\n  {{name}},\n\n😀  ";
        String quoted = "\"Say \"\"hi\"\", then:\r\n  {{name}},\n\n😀  \"";

        MvcTestResult imported = importFile("\uFEFFName,Prompt,Extra,Tags\r\nGreet," + quoted + ",ignored,\"a,b\"\r\n\r\n");

        assertThat((Integer) read(imported, "$.added")).isEqualTo(1);
        assertThat(body("Greet")).isEqualTo(text);
        assertThat(list(get("/api/templates"), "$[0].tags[*]")).containsExactly("a", "b");
    }

    @Test
    void aFileThatCannotBeReadSaysWhy() {
        assertThat((String) read(preview("title,text\na,b\n"), "$.detail")).contains("name", "prompt");
        assertThat((String) read(preview("name,prompt\na,\"never closed\n"), "$.detail")).contains("line 2");
        assertThat((String) read(preview("{\"prompts\": [ oops"), "$.detail")).contains("JSON");
        assertThat((String) read(preview("{\"chats\": []}"), "$.detail")).contains("prompts");
        assertThat((String) read(preview(""), "$.detail")).contains("empty");
        assertThat((String) read(send("/api/templates/import/preview",
                new byte[] {'n', 'a', 'm', 'e', (byte) 0xE9}), "$.detail")).contains("UTF-8");
        assertThat(preview("title,text\na,b\n")).hasStatus(400);
    }

    @Test
    void aFileOverFiveMegabytesIsRefused() {
        byte[] big = new byte[5 * 1024 * 1024 + 1];
        java.util.Arrays.fill(big, (byte) 'a');

        MvcTestResult refused = send("/api/templates/import/preview", big);

        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).contains("5 MB");
    }

    @Test
    void theLibraryLimitIsNamed() {
        jdbc.sql("insert into prompt_template(name, command, body) select 'p' || i, 'p' || i, 'x' "
                + "from generate_series(1, 190) i").update();
        String csv = "name,prompt\n" + IntStream.range(0, 20).mapToObj(i -> "new " + i + ",text " + i)
                .collect(Collectors.joining("\n"));

        MvcTestResult imported = importFile(csv);

        assertThat((Integer) read(imported, "$.added")).isEqualTo(10);
        assertThat((Integer) read(imported, "$.overLimit")).isEqualTo(10);
        assertThat((String) read(imported, "$.items[10].reason")).contains("200");
        assertThat(jdbc.sql("select count(*) from prompt_template").query(Long.class).single()).isEqualTo(200L);
    }

    @Test
    void anExportedFileImportsWithTheSameNamesDescriptionsTagsAndText() {
        String text = "=1+1 \"quoted\",\r\nsecond line\n{{field}} 😀\n";
        create("Alpha, the \"first\"", text, "What, it\nis for", List.of("Java", "code review"));
        create("Beta", "- a list", "", List.of());

        for (String format : List.of("json", "csv")) {
            MvcTestResult exported = get("/api/templates/export?format=" + format);
            assertThat(exported).hasStatusOk();
            assertThat(exported.getResponse().getHeader("Content-Disposition"))
                    .contains("attachment").contains("promptbackup-prompts-").contains("." + format);
            String file = file(exported);
            assertThat(file).doesNotContain("starred").doesNotContain("useCount");
            jdbc.sql("truncate prompt_template").update();

            MvcTestResult imported = importFile(file);

            assertThat((Integer) read(imported, "$.added")).as(format).isEqualTo(2);
            MvcTestResult all = get("/api/templates");
            assertThat(list(all, "$[*].name")).containsExactly("Alpha, the \"first\"", "Beta");
            assertThat((String) read(all, "$[0].body")).isEqualTo(text);
            assertThat((String) read(all, "$[0].description")).isEqualTo("What, it\nis for");
            assertThat(list(all, "$[0].tags[*]")).containsExactly("Java", "code review");
        }
    }

    @Test
    void onlyThePickedPromptsAreExported() {
        create("One", "1", "", List.of());
        long two = create("Two", "2", "", List.of());

        assertThat(file(get("/api/templates/export?format=csv&ids=" + two))).contains("Two").doesNotContain("One");
    }

    @Test
    void theExportCheckNamesPromptsWithKeysAndCellsASpreadsheetWouldRun() {
        create("Plain", "nothing here", "", List.of());
        create("Deploy", "Use the key ghp_" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4o5P6q7R8" + " to push", "", List.of());
        create("Sum", "=SUM(A1:A2)", "", List.of());

        MvcTestResult check = get("/api/templates/export/check");

        assertThat(list(check, "$.secrets[*].name")).containsExactly("Deploy");
        assertThat((String) read(check, "$.secrets[0].kinds[0]")).isEqualTo("GitHub token");
        assertThat(file(check)).doesNotContain("a1B2c3D4");
        assertThat(list(check, "$.formulas[*]")).containsExactly("Sum");
    }

    @Test
    void textAfterAClosingQuoteIsRefusedRatherThanChanged() {
        MvcTestResult refused = preview("name,prompt\nA,fine\nB,\"He said \"hello\" to me\"\n");

        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).contains("line 3", "closing quote");
        for (String end : List.of("", "\n", "\r\n", "\r", ",d")) {
            assertThat(preview("name,prompt\nA,\"x\"" + end)).as(end).hasStatusOk();
        }
    }

    @Test
    void aCellBeyondTheNamedColumnsIsSaidRatherThanCutOff() {
        String file = "name,prompt\nGreet,Say hello, then ask\nBye,Say bye,,\n";

        MvcTestResult preview = preview(file);

        assertThat(list(preview, "$.items[*].status")).containsExactly("NOT_IMPORTABLE", "NEW");
        assertThat((String) read(preview, "$.items[0].reason")).contains("comma", "double quotes");
        assertThat((Integer) read(importFile(file), "$.added")).isEqualTo(1);
        assertThat(names()).containsExactly("Bye"); // empty cells at the end are nothing lost
    }

    @Test
    void emptyColumnNamesAtTheEndOfTheFirstLineHoldNothing() {
        MvcTestResult preview = preview("name,prompt,,\nGreet,Say hello, then ask\nBye,Say bye,,\n");

        assertThat(list(preview, "$.items[*].status")).containsExactly("NOT_IMPORTABLE", "NEW");
    }

    @Test
    void aQuoteAfterSpacesIsRefusedRatherThanKeptAsText() {
        for (String cell : List.of(" \"Say hello, then ask\"", "\t\"x\"", "  \"")) {
            MvcTestResult refused = preview("name,prompt\nGreet," + cell + "\n");

            assertThat(refused).as(cell).hasStatus(400);
            assertThat((String) read(refused, "$.detail")).contains("line 2", "quote");
        }
        assertThat(preview("name, \"prompt\"\nGreet,x\n")).hasStatus(400);
        // a quote later in a cell is just text, and so are spaces before a word
        MvcTestResult kept = preview("name,prompt\nGreet,  say \"hi\"\n");
        assertThat((String) read(kept, "$.items[0].text")).isEqualTo("  say \"hi\"");
    }

    @Test
    void thePreviewShowsTheTextOfEachPrompt() {
        MvcTestResult preview = preview("name,prompt\nA,\"two\nlines\"\n");

        assertThat((String) read(preview, "$.items[0].text")).isEqualTo("two\nlines");
    }

    @Test
    void aTakenNameThatIsMostlySignsStillGetsANumber() {
        String name = "!".repeat(79) + "a";
        create(name, "one", "", List.of());

        MvcTestResult imported = importFile("name,prompt\n" + name + ",two\n");

        assertThat(imported).hasStatusOk();
        assertThat(list(imported, "$.items[*].name")).containsExactly("a (2)");
    }

    @Test
    void aNameWithALineBreakIsRefused() {
        assertThat(preview("name,prompt\n\"two\nlines\",x\n")).hasStatusOk()
                .bodyJson().extractingPath("$.items[0].status").isEqualTo("NOT_IMPORTABLE");
        MvcTestResult refused = postJson("/api/templates", Map.of("name", "two\u2028lines", "body", "x"));
        assertThat(refused).hasStatus(400);
        assertThat((String) read(refused, "$.detail")).contains("one line");
    }

    @Test
    void aBackupWithSuchANameStillRestoresThePrompt() {
        getBean(TemplateService.class).restore(new TemplateRequest("two\r\nlines", "x", null, null), null, null, null,
                null, null);

        assertThat(names()).containsExactly("two lines");
    }

    @Test
    void jsonWithTagsOrADescriptionThatAreNotTextIsNotImportable() {
        MvcTestResult preview = preview("""
                [{"name":"A","prompt":"x","tags":"java"},
                 {"name":"B","prompt":"x","tags":["ok",5]},
                 {"name":"C","prompt":"x","description":{"a":1}},
                 {"name":"D","prompt":"x","tags":null,"description":null}]
                """);

        assertThat(list(preview, "$.items[*].status"))
                .containsExactly("NOT_IMPORTABLE", "NOT_IMPORTABLE", "NOT_IMPORTABLE", "NEW");
        assertThat((String) read(preview, "$.items[0].reason")).contains("tags");
        assertThat((String) read(preview, "$.items[2].reason")).contains("description");
    }

    @Test
    void cellsASpreadsheetMayRunAreNamed() {
        create("Tab", "\tx", "", List.of());
        create("Return", "\rx", "", List.of());
        create("Minus", "-2+3", "", List.of());
        create("Dash", "-", "", List.of());
        create("List", "- a list item", "", List.of());

        assertThat(list(get("/api/templates/export/check"), "$.formulas[*]"))
                .containsExactlyInAnyOrder("Tab", "Return", "Minus", "Dash");
    }
}
