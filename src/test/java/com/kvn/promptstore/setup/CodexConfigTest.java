package com.kvn.promptstore.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Codex's config.toml, edited without a TOML library: the setup adds, moves or takes out its own table and leaves every
 * other byte as it was, or leaves the whole file alone.
 */
class CodexConfigTest {

    private static final String URL = "http://localhost:18080/mcp";
    private static final String TABLE = "[mcp_servers.prompt-backup]\nurl = \"http://localhost:18080/mcp\"\n";

    /** Someone's own settings: every kind of value, and another server with its key. No comments. */
    private static final String THEIRS = """
            model = "gpt-5"
            approval_policy = "on-request"
            notify = ["a", "b",
              "c",]
            when = 1979-05-27 07:32:00
            big = 1_000_000
            ratio = -1.5e-3
            hex = 0xDEAD_beef
            flags = { a = true, b.c = 'x', d = [] }
            prompt = \"""
            [mcp_servers.prompt-backup]
            url = "http://pb.example.com/mcp"   # not a header, not a comment
            \"""
            literal = '''
            [mcp_servers]
            '''
            "quoted key" = "# not a comment \\" \\u00E9"

            [mcp_servers.github]
            url = "https://api.githubcopilot.com/mcp/"
            http_headers = { Authorization = "Bearer s3cret" }

            [[skills.config]]
            path = 'C:\\x'

            [projects."C:\\\\work\\\\shop"]
            trust_level = "trusted"
            """;

    private static String connected(String text) {
        return CodexConfig.read(text).connected(URL);
    }

    private static String removed(String text) {
        return CodexConfig.read(text).removed();
    }

    @Test
    void aMissingOrEmptyFileBecomesOurTableAlone() {
        assertThat(connected(null)).isEqualTo(TABLE);
        assertThat(connected("")).isEqualTo(TABLE);
        assertThat(removed(TABLE)).isEmpty();
    }

    @Test
    void theTableIsAddedAtTheEndAndEveryByteBeforeItStays() {
        String added = connected(THEIRS);

        assertThat(added).isEqualTo(THEIRS + "\n" + TABLE);
        assertThat(CodexConfig.read(added).server()).isEqualTo(Map.of("url", URL));
        assertThat(connected(added)).isEqualTo(added);
        assertThat(removed(added)).isEqualTo(THEIRS);
    }

    @Test
    void windowsLineEndsAByteOrderMarkAndAMissingLastNewlineAreKept() {
        String windows = "\uFEFFmodel = \"x\"\r\n";
        assertThat(connected(windows)).isEqualTo(windows + "\r\n" + TABLE.replace("\n", "\r\n"));
        assertThat(removed(connected(windows))).isEqualTo(windows);

        assertThat(connected("model = \"x\"")).isEqualTo("model = \"x\"\n\n" + TABLE);
        assertThat(connected("[a]\nx = 1")).isEqualTo("[a]\nx = 1\n\n" + TABLE);
    }

    @Test
    void ourTableIsFoundHoweverItsNameIsWritten() {
        for (String header : List.of("[mcp_servers.prompt-backup]", "[ mcp_servers . \"prompt-backup\" ]",
                "[mcp_servers.'prompt-backup']", "[\"mcp_servers\".\"prompt\\u002Dbackup\"]")) {
            String text = header + "\nurl = \"" + URL + "\"\n";

            assertThat(CodexConfig.read(text).server()).as(header).isEqualTo(Map.of("url", URL));
            assertThat(connected(text)).as(header).isEqualTo(text);
            assertThat(removed(text)).as(header).isEmpty();
        }
    }

    @Test
    void anotherAddressOfThisPcIsChangedInPlace() {
        String old = "[mcp_servers.prompt-backup]\nurl = 'http://127.0.0.1:18095/sse'\ndefault_tools_approval_mode = \"approve\"\n"
                + "\n[mcp_servers.other]\nurl = \"http://localhost:18095/mcp\"\n";

        assertThat(connected(old)).isEqualTo(old.replace("'http://127.0.0.1:18095/sse'", "\"" + URL + "\""));
    }

    @Test
    void aBridgeBecomesTheWebAddress() {
        String bridge = "[mcp_servers.prompt-backup]\ncommand = \"npx\"\nargs = [\"-y\", \"mcp-remote\",\n  \"" + URL
                + "\"]\nstartup_timeout_sec = 20\n";

        assertThat(connected(bridge))
                .isEqualTo("[mcp_servers.prompt-backup]\nurl = \"" + URL + "\"\nstartup_timeout_sec = 20\n");
    }

    @Test
    void aTableWithoutAnAddressGetsOne() {
        assertThat(connected("[mcp_servers.prompt-backup]\nenabled = true\n"))
                .isEqualTo("[mcp_servers.prompt-backup]\nurl = \"" + URL + "\"\nenabled = true\n");
        // only a table below it: a table of its own above it is valid TOML
        String below = "[mcp_servers.prompt-backup.tools.backup_prompt]\napproval_mode = \"approve\"\n";
        assertThat(connected(below)).isEqualTo(below + "\n" + TABLE);
    }

    @Test
    void removingTakesOurTableAndTheTablesBelowItOnly() {
        String text = "[a]\nx = 1\n\n" + TABLE + "\n[mcp_servers.prompt-backup.tools.backup_prompt]\n"
                + "approval_mode = \"approve\"\n\n[b]\ny = 2\n";

        assertThat(removed(text)).isEqualTo("[a]\nx = 1\n\n[b]\ny = 2\n");
        assertThat(removed("x = 1\n")).isEqualTo("x = 1\n"); // nothing of ours
    }

    @Test
    void aFileWithCommentsIsNeverChanged() {
        String commented = "# mine\nmodel = \"x\"\n";
        assertThatThrownBy(() -> connected(commented)).isInstanceOf(CodexConfig.ByHand.class)
                .hasMessage("it has comments");
        String ours = "[mcp_servers.prompt-backup] # mine\nurl = \"" + URL + "\"\n";
        assertThat(connected(ours)).isEqualTo(ours); // connected already: nothing to change, nothing to say
        assertThatThrownBy(() -> removed(ours)).isInstanceOf(CodexConfig.ByHand.class);
    }

    @Test
    void anEntryWrittenAnotherWayIsNeverChanged() {
        for (String text : List.of("mcp_servers.prompt-backup.url = \"http://localhost:1/mcp\"\n",
                "[mcp_servers]\nprompt-backup = { url = \"http://localhost:1/mcp\" }\n",
                "mcp_servers = { prompt-backup = { url = \"http://localhost:1/mcp\" } }\n",
                "[[mcp_servers.prompt-backup]]\nurl = \"http://localhost:1/mcp\"\n",
                "[mcp_servers.prompt-backup]\ncommand = \"npx\"\nargs = [\"mcp-remote\", \"http://localhost:1/mcp\"]\n"
                        + "env = { A = \"1\" }\n")) {
            assertThat(CodexConfig.read(text).server()).as(text).isNotNull();
            assertThatThrownBy(() -> connected(text)).as(text).isInstanceOf(CodexConfig.ByHand.class);
        }
        // another server's list written as one value can't take a table of ours
        for (String text : List.of("mcp_servers = {}\n", "mcp_servers = { other = { url = \"u\" } }\n",
                "[[mcp_servers]]\nname = \"x\"\n")) {
            assertThatThrownBy(() -> connected(text)).as(text).isInstanceOf(CodexConfig.ByHand.class);
        }
        // dotted keys of other servers are fine: a table of ours may follow them
        assertThat(connected("mcp_servers.other.url = \"u\"\n")).endsWith("\n\n" + TABLE);
    }

    @Test
    void whatIsNotTomlIsNotRead() {
        for (String broken : List.of("model = \"x", "model = x", "model \"x\"", "a = 1 b = 2", "[a", "[a]]", "[[a]",
                "a = [1, 2", "a = { b = 1", "a = \"\"\"x", "a = 'x\n'", "a = \"\\q\"", "a = 1\rb = 2", "= 1", "a. = 1",
                "a = truex", "a = \"\u0001\"", "{\"mcpServers\": {}}", "a = " + "[".repeat(10_000))) {
            assertThatThrownBy(() -> CodexConfig.read(broken)).as(broken).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("not valid TOML"); // never the file's own words: it can hold keys
        }
    }

    @Test
    void theSnippetsInTheDocsCanBePastedAndStillRepointedAndRemoved() throws IOException {
        // a comment in a pasted line would make the setup leave the whole file alone
        String docs = Files.readString(Path.of("docs/connect-ai-tools.md"), StandardCharsets.UTF_8).replace("\r\n", "\n");
        String section = docs.substring(docs.indexOf("\n## Codex CLI\n"), docs.indexOf("\n## Gemini CLI"));
        Matcher snippet = Pattern.compile("(?s)```toml\n(.*?)```").matcher(section);
        assertThat(snippet.find()).isTrue();
        // PromptBackup's tools need no approval; switching it off would cover a destructive tool added later too
        assertThat(section).doesNotContain("approval_mode");
        do {
            CodexConfig pasted = CodexConfig.read(snippet.group(1));
            assertThatCode(() -> pasted.connected("http://localhost:18095/mcp")).doesNotThrowAnyException();
            assertThatCode(pasted::removed).doesNotThrowAnyException();
        } while (snippet.find());
    }
}
