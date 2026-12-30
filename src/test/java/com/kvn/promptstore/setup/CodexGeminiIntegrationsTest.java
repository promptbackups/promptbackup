package com.kvn.promptstore.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.abort;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Connect AI tools for Codex CLI and Gemini CLI (PBACKUP-50), in a sandbox home: no real tool is run or touched. */
class CodexGeminiIntegrationsTest {

    private static final String CONFIG = ".codex/config.toml";
    private static final String AGENTS = ".codex/AGENTS.md";
    private static final String SETTINGS = ".gemini/settings.json";
    private static final String GEMINI_MD = ".gemini/GEMINI.md";
    private static final String TABLE = "[mcp_servers.prompt-backup]\nurl = \"http://localhost:18080/mcp\"\n";
    /** The four things the setup can add for these two tools. */
    private static final Set<Integrations.Item> CODEX_AND_GEMINI = EnumSet.of(Integrations.Item.CODEX_MCP,
            Integrations.Item.CODEX_INSTRUCTIONS, Integrations.Item.GEMINI_MCP, Integrations.Item.GEMINI_INSTRUCTIONS);

    /** Someone's own Codex settings, with another server and its key. */
    private static final String THEIR_CONFIG = """
            model = "gpt-5"

            [mcp_servers.github]
            url = "https://api.githubcopilot.com/mcp/"
            http_headers = { Authorization = "Bearer s3cretvalue" }
            """;
    private static final String THEIR_SETTINGS = """
            {
              "security": { "auth": { "selectedType": "gemini-api-key" } },
              "mcpServers": {
                "github": { "httpUrl": "https://api.githubcopilot.com/mcp/", "headers": { "Authorization": "s3cretvalue" } }
              }
            }
            """;

    @TempDir
    Path home;

    private Path codex;
    private Path gemini;
    private String server = "http://localhost:18080";

    @BeforeEach
    void folders() {
        codex = home.resolve(".codex");
        gemini = home.resolve(".gemini");
    }

    private Integrations integrations() {
        return new Integrations(home, home.resolve("AppData/Roaming"), home.resolve("AppData/Local"),
                home.resolve(".copilot"), codex, gemini, server, false, false, null,
                command -> new Integrations.Commands.Result(9009, ""));
    }

    private void write(String relative, String content) throws IOException {
        Path file = home.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private String read(String relative) throws IOException {
        return Files.readString(home.resolve(relative), StandardCharsets.UTF_8);
    }

    private void bothInstalled() throws IOException {
        Files.createDirectories(codex);
        write(SETTINGS, "{}");
    }

    private static List<String> said(Integrations.Report report) {
        return Stream.concat(report.done().stream(), report.todo().stream()).toList();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> geminiServers() throws IOException {
        return (Map<String, Object>) ((Map<String, Object>) Json.parse(read(SETTINGS))).get("mcpServers");
    }

    // ------------------------------------------------------------------------------------------------ connect

    @Test
    void codexAndGeminiGetPromptBackupAndTheSavingInstructionWithTheirSourceId() throws IOException {
        bothInstalled();

        Integrations.Report report = integrations().install();

        assertThat(report.tools()).containsExactly("Codex CLI", "Gemini CLI");
        assertThat(report.todo()).isEmpty();
        assertThat(report.added()).containsExactlyInAnyOrderElementsOf(CODEX_AND_GEMINI);
        assertThat(read(CONFIG)).isEqualTo(TABLE);
        assertThat(geminiServers()).isEqualTo(Map.of("prompt-backup",
                Map.of("url", "http://localhost:18080/mcp", "type", "http")));
        assertThat(read(AGENTS)).startsWith(Integrations.MARK + "\n# Prompt Backup (MCP server `prompt-backup`)\n")
                .contains(Integrations.codexInstructions().strip()).contains("- `source`: `codex-mcp`")
                .doesNotContain("copilot");
        assertThat(read(GEMINI_MD)).contains(Integrations.geminiInstructions().strip())
                .contains("- `source`: `gemini-cli-mcp`").doesNotContain("copilot");
        assertThat(report.done()).contains("Codex CLI: prompt-backup added to ~/.codex/config.toml (the Codex IDE "
                        + "extension and app read this file too)", "Codex CLI: backup instructions added to ~/.codex/AGENTS.md",
                "Gemini CLI: prompt-backup added to ~/.gemini/settings.json",
                "Gemini CLI: backup instructions added to ~/.gemini/GEMINI.md");
    }

    @Test
    void toolsThatAreNotInstalledGetNothing() throws IOException {
        // Antigravity keeps its own things in ~/.gemini and reads GEMINI.md: that is not Gemini CLI
        write(".gemini/config/mcp_config.json", "{}");
        write(GEMINI_MD, "# Mine\n");

        Integrations.Report report = integrations().install();

        assertThat(report.tools()).isEmpty();
        assertThat(report.done()).isEmpty();
        assertThat(codex).doesNotExist();
        assertThat(home.resolve(SETTINGS)).doesNotExist();
        assertThat(read(GEMINI_MD)).isEqualTo("# Mine\n");
    }

    @Test
    void aToolInstalledWithNpmThatHasNotRunYetCounts() throws IOException {
        write("AppData/Roaming/npm/codex.cmd", "@echo off");
        write("AppData/Roaming/npm/gemini.cmd", "@echo off");

        Integrations.Report report = integrations().install();

        assertThat(report.tools()).containsExactly("Codex CLI", "Gemini CLI");
        assertThat(read(CONFIG)).isEqualTo(TABLE);
        assertThat(geminiServers()).containsKey("prompt-backup");
    }

    @Test
    void theirOwnContentStaysAndTheBakHoldsThePreviousVersion() throws IOException {
        write(CONFIG, THEIR_CONFIG);
        write(AGENTS, "# My rules\n\nBe brief.\n");
        write(SETTINGS, THEIR_SETTINGS);
        write(GEMINI_MD, "# Mine\n");

        Integrations.Report report = integrations().install();

        assertThat(report.todo()).isEmpty();
        assertThat(read(CONFIG)).isEqualTo(THEIR_CONFIG + "\n" + TABLE);
        assertThat(read(CONFIG + ".bak")).isEqualTo(THEIR_CONFIG);
        assertThat(read(AGENTS)).startsWith("# My rules\n\nBe brief.\n\n" + Integrations.MARK + "\n");
        assertThat(read(AGENTS + ".bak")).isEqualTo("# My rules\n\nBe brief.\n");
        Map<String, Object> servers = geminiServers();
        assertThat(servers.remove("prompt-backup")).isNotNull();
        assertThat(Map.of("security", Map.of("auth", Map.of("selectedType", "gemini-api-key")), "mcpServers", servers))
                .isEqualTo(Json.parse(THEIR_SETTINGS));
        assertThat(read(SETTINGS + ".bak")).isEqualTo(THEIR_SETTINGS);
        assertThat(read(GEMINI_MD)).startsWith("# Mine\n\n" + Integrations.MARK + "\n");
        assertThat(read(GEMINI_MD + ".bak")).isEqualTo("# Mine\n");
        assertThat(said(report)).noneMatch(l -> l.contains("s3cret"));
    }

    @Test
    void aSecondRunChangesNothing() throws IOException {
        bothInstalled();
        integrations().install();
        String config = read(CONFIG);
        String settings = read(SETTINGS);
        String agents = read(AGENTS);

        Integrations.Report second = integrations().install();

        assertThat(second.done()).isEmpty();
        assertThat(second.todo()).isEmpty();
        assertThat(second.added()).isEmpty();
        assertThat(read(CONFIG)).isEqualTo(config);
        assertThat(read(SETTINGS)).isEqualTo(settings);
        assertThat(read(AGENTS)).isEqualTo(agents);
        assertThat(home.resolve(CONFIG + ".bak")).doesNotExist(); // never rewritten
    }

    // ------------------------------------------------------------------------------- left alone, and what to add

    @Test
    void aCodexConfigWithCommentsOrOneItCantReadIsLeftAsItIsAndSaysWhatToAdd() throws IOException {
        Path file = home.resolve(CONFIG);
        Files.createDirectories(codex);
        Map<String, byte[]> theirs = new LinkedHashMap<>();
        theirs.put("it has comments", "# my key below\nmodel = \"s3cretvalue\"\n".getBytes(StandardCharsets.UTF_8));
        theirs.put("it is not valid TOML", "api_key = \"s3cretvalue".getBytes(StandardCharsets.UTF_8));
        theirs.put("it couldn't be read", "model = \"x\"\n".getBytes(StandardCharsets.UTF_16));
        theirs.put("prompt-backup or mcp_servers is written in it in a way the setup doesn't change",
                "mcp_servers = { other = { url = \"s3cretvalue\" } }\n".getBytes(StandardCharsets.UTF_8));

        for (var entry : theirs.entrySet()) {
            Files.write(file, entry.getValue());

            Integrations.Report report = integrations().install();

            assertThat(Files.readAllBytes(file)).as(entry.getKey()).isEqualTo(entry.getValue());
            String url = "url = \"http://localhost:18080/mcp\"";
            String what = switch (entry.getKey()) {
                case "it has comments" -> "add the line [mcp_servers.prompt-backup] and below it " + url
                        + " at the end of " + file;
                case "it is not valid TOML", "it couldn't be read" -> "set " + url + " for prompt-backup in " + file
                        + ", under the line [mcp_servers.prompt-backup] (add that line only if prompt-backup is not in "
                        + "the file yet),";
                default -> "add prompt-backup = { " + url + " } inside the value of mcp_servers in " + file;
            };
            assertThat(report.todo()).as(entry.getKey())
                    .containsExactly("Codex CLI: " + what + " by hand (" + entry.getKey() + ")");
            assertThat(said(report)).noneMatch(l -> l.contains("s3cret"));
            assertThat(report.added()).doesNotContain(Integrations.Item.CODEX_MCP);
            assertThat(read(AGENTS)).contains("codex-mcp"); // the instruction is its own file
        }
    }

    @Test
    void aCodexEntryThatIsThereIsNeverToBeAddedASecondTime() throws IOException {
        // a second table, or a table beside a dotted or inline entry, would make the whole file invalid
        server = "http://localhost:18095";
        Files.createDirectories(codex);
        for (String theirs : List.of("# mine\n" + TABLE,
                "[mcp_servers.prompt-backup]\ncommand = \"java\"\nargs = [\"-jar\", \"app.war\", \"mcp-stdio\"]\n\n"
                        + "[mcp_servers.prompt-backup.env]\nA = \"1\"\n",
                "mcp_servers.prompt-backup.url = \"http://localhost:18080/mcp\"\n",
                "[mcp_servers]\nprompt-backup = { url = \"http://localhost:18080/mcp\" }\n",
                "mcp_servers = { prompt-backup = { url = \"http://localhost:18080/mcp\" } }\n",
                "[[mcp_servers.prompt-backup]]\nurl = \"http://localhost:18080/mcp\"\n")) {
            write(CONFIG, theirs);

            Integrations.Report report = integrations().install();

            assertThat(read(CONFIG)).isEqualTo(theirs);
            assertThat(report.todo()).as(theirs).singleElement().asString()
                    .startsWith("Codex CLI: set url = \"http://localhost:18095/mcp\" in the prompt-backup entry of "
                            + home.resolve(CONFIG) + " and take command, args, env, env_vars and cwd out of it, by hand (")
                    .doesNotContain("[mcp_servers");
        }
    }

    @Test
    void aListOfServersGetsNoTableAddedBesideIt() throws IOException {
        write(CONFIG, "[[mcp_servers]]\nname = \"x\"\n");

        assertThat(integrations().install().todo()).singleElement().asString()
                .startsWith("Codex CLI: add prompt-backup = { url = \"http://localhost:18080/mcp\" } inside the value of "
                        + "mcp_servers in ");
    }

    @Test
    void anEntryInAFileItWontRewriteIsToBeReplacedNotAddedASecondTime() throws IOException {
        server = "http://localhost:18095";
        String theirs = "// mine\n{\"mcpServers\":{\"prompt-backup\":{\"url\":\"http://localhost:18080/mcp\","
                + "\"type\":\"http\"}}}";
        write(SETTINGS, theirs);

        Integrations.Report report = integrations().install();

        assertThat(read(SETTINGS)).isEqualTo(theirs);
        assertThat(report.todo()).singleElement().asString()
                .startsWith("Gemini CLI: replace the \"prompt-backup\" in \"mcpServers\" of " + home.resolve(SETTINGS)
                        + " with \"prompt-backup\": {\"url\": \"http://localhost:18095/mcp\", \"type\": \"http\"} by hand (");
    }

    @Test
    void aGeminiSettingsFileWithCommentsOrOneItCantReadIsLeftAsItIsAndSaysWhatToAdd() throws IOException {
        Path file = home.resolve(SETTINGS);
        Files.createDirectories(gemini);
        Map<String, byte[]> theirs = new LinkedHashMap<>();
        theirs.put("comments", "{\n  // s3cretvalue\n  \"mcpServers\": {}\n}\n".getBytes(StandardCharsets.UTF_8));
        theirs.put("broken", "{\"mcpServers\": {\"x\": {\"headers\": s3cretvalue".getBytes(StandardCharsets.UTF_8));
        theirs.put("a list", "[1]".getBytes(StandardCharsets.UTF_8));
        theirs.put("UTF-16", "{}".getBytes(StandardCharsets.UTF_16));
        theirs.put("our entry is text", "{\"mcpServers\": {\"prompt-backup\": \"x\"}}".getBytes(StandardCharsets.UTF_8));

        for (var entry : theirs.entrySet()) {
            Files.write(file, entry.getValue());

            Integrations.Report report = integrations().install();

            assertThat(Files.readAllBytes(file)).as(entry.getKey()).isEqualTo(entry.getValue());
            assertThat(report.todo()).as(entry.getKey()).singleElement().asString()
                    .startsWith("Gemini CLI: add \"prompt-backup\": {\"url\": \"http://localhost:18080/mcp\", "
                            + "\"type\": \"http\"} to \"mcpServers\" in " + file + " by hand (")
                    .doesNotContain("s3cret");
            assertThat(report.added()).doesNotContain(Integrations.Item.GEMINI_MCP);
        }
    }

    @Test
    void aCommentedFileThatAlreadyHasTheEntryIsNotAskedAboutAgain() throws IOException {
        // the person followed the "by hand" step, or had added it before: the next run has nothing to ask for
        bothInstalled();
        write(CONFIG, "# mine\n" + TABLE);
        for (String entry : List.of("{\"url\":\"http://localhost:18080/mcp\",\"type\":\"http\"}",
                "{\"httpUrl\":\"http://localhost:18080/mcp\"}")) {
            String settings = "// mine\n{\"mcpServers\":{\"prompt-backup\":" + entry + "}}";
            write(SETTINGS, settings);

            assertThat(integrations().install().todo()).as(entry).isEmpty();
            assertThat(read(SETTINGS)).as(entry).isEqualTo(settings);
        }
    }

    @Test
    void anEntryForAnotherComputerInACommentedFileIsKeptNotAskedToBeReplaced() throws IOException {
        bothInstalled();
        for (String key : List.of("url", "httpUrl")) {
            write(SETTINGS, "// mine\n{\"mcpServers\":{\"prompt-backup\":{\"" + key + "\":\"http://nas:18080/mcp\"}}}");

            Integrations.Report report = integrations().install();

            assertThat(report.todo()).as(key).isEmpty();
            assertThat(report.done()).as(key)
                    .anyMatch(line -> line.startsWith("Gemini CLI: prompt-backup kept as it is: it "));
        }
    }

    @Test
    void aFolderThatCantBeWrittenDoesNotStopTheSetup() throws IOException {
        codex = home.resolve("not-a-folder"); // CODEX_HOME names a file
        write("not-a-folder", "x");
        write("AppData/Roaming/npm/codex.cmd", "@echo off");
        write(SETTINGS, "{}");

        Integrations.Report report = integrations().install();

        assertThat(report.todo()).hasSize(2).allMatch(t -> t.startsWith("Codex CLI: ") && t.contains("by hand ("));
        assertThat(read("not-a-folder")).isEqualTo("x");
        assertThat(geminiServers()).containsKey("prompt-backup"); // the rest is done
    }

    // ------------------------------------------------------------------------------------------ another computer

    @Test
    void anEntryForAnotherComputerStaysThroughInstallAndRemove() throws IOException {
        Files.createDirectories(codex);
        for (String table : List.of("url = \"http://192.168.1.43:31880/mcp\"", "command = \"docker\"\nargs = [\"exec\"]",
                "url = \"https://u:s3cretpassword@pb.example.com/mcp\"")) {
            String theirs = "[mcp_servers.prompt-backup]\n" + table + "\n";
            write(CONFIG, theirs);

            Integrations.Report report = integrations().install();

            assertThat(read(CONFIG)).as(table).isEqualTo(theirs);
            assertThat(report.done()).as(table).anyMatch(d -> d.startsWith("Codex CLI: prompt-backup kept as it is: it "));
            assertThat(said(report)).noneMatch(l -> l.contains("s3cret"));
            assertThat(report.added()).doesNotContain(Integrations.Item.CODEX_MCP);

            integrations().remove();
            assertThat(read(CONFIG)).as(table).isEqualTo(theirs);
        }
        for (String entry : List.of("{\"httpUrl\": \"http://192.168.1.43:31880/mcp\"}",
                "{\"url\": \"http://pb-server:18080/mcp\", \"type\": \"http\"}",
                "{\"httpUrl\": \"http://pb.example.com/mcp\", \"url\": \"http://localhost:18080/sse\"}",
                "{\"httpUrl\": \"http://$PB_HOST:18080/mcp\"}")) {
            String theirs = "{ \"mcpServers\": { \"prompt-backup\": " + entry + " } }";
            write(SETTINGS, theirs);

            Integrations.Report report = integrations().install();

            assertThat(read(SETTINGS)).as(entry).isEqualTo(theirs);
            assertThat(report.done()).as(entry).anyMatch(d -> d.startsWith("Gemini CLI: prompt-backup kept as it is: it "));
            assertThat(report.added()).doesNotContain(Integrations.Item.GEMINI_MCP);

            integrations().remove();
            assertThat(read(SETTINGS)).as(entry).isEqualTo(theirs);
        }
    }

    // --------------------------------------------------------------------------------------------------- update

    @Test
    void anEntryForThisPcIsRepointedOnAnUpdate() throws IOException {
        server = "http://localhost:18095";
        write(CONFIG, TABLE);
        write(SETTINGS, "{\"mcpServers\":{\"prompt-backup\":{\"url\":\"http://127.0.0.1:18080/sse\",\"type\":\"sse\","
                + "\"trust\":true}}}");

        Integrations.Report report = integrations().install();

        assertThat(read(CONFIG)).isEqualTo(TABLE.replace("18080", "18095"));
        assertThat(geminiServers()).isEqualTo(Map.of("prompt-backup",
                Map.of("url", "http://localhost:18095/mcp", "type", "http", "trust", true)));
        assertThat(report.done()).contains(
                "Codex CLI: prompt-backup in ~/.codex/config.toml now points at http://localhost:18095/mcp",
                "Gemini CLI: prompt-backup in ~/.gemini/settings.json now points at http://localhost:18095/mcp");
        assertThat(report.added()).doesNotContain(Integrations.Item.CODEX_MCP, Integrations.Item.GEMINI_MCP);
    }

    @Test
    void aCodexTableAddedBesideOnlyItsSubTablesCountsAsAdded() throws IOException {
        // so that an uninstall takes it out again
        write(CONFIG, "[mcp_servers.prompt-backup.tools.backup_prompt]\napproval_mode = \"approve\"\n");

        assertThat(integrations().install().added()).contains(Integrations.Item.CODEX_MCP);
    }

    @Test
    void aWorkingGeminiEntryIsNotTouched() throws IOException {
        // what "gemini mcp add" writes now, the same without its type, and the older httpUrl, which still works
        for (String entry : List.of("{\"url\":\"http://localhost:18080/mcp\",\"type\":\"http\",\"timeout\":5000}",
                "{\"url\":\"http://localhost:18080/mcp\"}",
                "{\"httpUrl\":\"http://localhost:18080/mcp\",\"timeout\":5000}")) {
            String theirs = "{\"mcpServers\":{\"prompt-backup\":" + entry + "}}";
            write(SETTINGS, theirs);

            integrations().install();

            assertThat(read(SETTINGS)).as(entry).isEqualTo(theirs);
        }
    }

    @Test
    void aRepointedGeminiEntryHasTheCurrentFormAndNoOldHttpUrlBesideIt() throws IOException {
        // Gemini CLI takes httpUrl first: left in, the old address would still win
        server = "http://localhost:18095";
        for (String entry : List.of("{\"httpUrl\": \"http://localhost:18080/mcp\", \"trust\": true}",
                "{\"httpUrl\": \"http://localhost:18080/mcp\", \"url\": \"http://localhost:18095/mcp\", \"trust\": true}",
                "{\"url\": \"http://localhost:18095/mcp\", \"type\": \"sse\", \"trust\": true}",
                "{\"command\": \"java\", \"args\": [\"-jar\", \"prompt-store.war\", \"mcp-stdio\"], \"trust\": true}")) {
            write(SETTINGS, "{\"mcpServers\":{\"prompt-backup\":" + entry + "}}");

            integrations().install();

            assertThat(geminiServers()).as(entry).isEqualTo(Map.of("prompt-backup",
                    Map.of("url", "http://localhost:18095/mcp", "type", "http", "trust", true)));
        }
    }

    // --------------------------------------------------------------------------------------------------- remove

    @Test
    void removingFromAFileItWontRewriteLeavesAnotherComputersEntryWithoutAsking() throws IOException {
        for (String theirs : List.of(
                "// mine\n{\"mcpServers\":{\"prompt-backup\":{\"url\":\"http://nas:18080/mcp\",\"type\":\"http\"}}}",
                "{\"mcpServers\":{\"prompt-backup\":{\"httpUrl\":\"http://nas:18080/mcp\"},},}")) {
            write(SETTINGS, theirs);

            assertThat(said(integrations().remove(CODEX_AND_GEMINI))).as(theirs).isEmpty();
            assertThat(read(SETTINGS)).isEqualTo(theirs);
        }
        write(".copilot/mcp-config.json",
                "// mine\n{\"mcpServers\":{\"prompt-backup\":{\"type\":\"http\",\"url\":\"http://nas:18080/mcp\"}}}");

        assertThat(said(integrations().remove(Set.of(Integrations.Item.COPILOT_MCP)))).isEmpty();
    }

    @Test
    void aSettingsFileTheSetupMadeGoesAgainSoGeminiCliNoLongerLooksInstalled() throws IOException {
        write("AppData/Roaming/npm/gemini.cmd", "@echo off");
        Integrations.Report installed = integrations().install();
        Files.delete(home.resolve("AppData/Roaming/npm/gemini.cmd")); // Gemini CLI uninstalled since

        integrations().remove(installed.added());

        assertThat(home.resolve(SETTINGS)).doesNotExist();
        assertThat(integrations().install().tools()).isEmpty();
    }

    @Test
    void aSettingsFileStaysWhenItHasTheirSettingsOrWasTheirs() throws IOException {
        write("AppData/Roaming/npm/gemini.cmd", "@echo off");
        Integrations.Report made = integrations().install();
        write(SETTINGS, read(SETTINGS).replaceFirst("\\{", "{\n  \"theme\": \"Dracula\",")); // theirs, added since

        integrations().remove(made.added());

        assertThat(read(SETTINGS)).contains("Dracula").doesNotContain("prompt-backup");

        write(SETTINGS, "{}"); // there before the setup: it stays, even with nothing in it
        integrations().remove(integrations().install().added());
        assertThat(home.resolve(SETTINGS)).exists();
    }

    @Test
    void removingByHandKeepsASettingsFileNothingSaysTheSetupMade() throws IOException {
        // only the installer records what it made; by hand, a file holding an empty list may well be the person's
        write(SETTINGS, "{\"mcpServers\": {}}");

        Integrations.Report removed = integrations().remove();

        assertThat(read(SETTINGS)).isEqualTo("{\"mcpServers\": {}}");
        assertThat(removed.done()).noneMatch(d -> d.contains("settings.json removed"));
    }

    @Test
    void theInstructionFilesKeepTheirOwnLineEndings() throws IOException {
        bothInstalled();
        String mine = "# Mine\r\n\r\nBe brief.\r\n";
        write(AGENTS, mine);
        write(GEMINI_MD, mine);

        integrations().install();

        for (String file : List.of(AGENTS, GEMINI_MD)) {
            assertThat(read(file)).startsWith(mine).contains(Integrations.MARK + "\r\n");
            assertThat(read(file).replace("\r\n", "")).as(file).doesNotContain("\n", "\r");
        }

        integrations().remove(CODEX_AND_GEMINI);

        assertThat(read(AGENTS)).isEqualTo(mine);
        assertThat(read(GEMINI_MD)).isEqualTo(mine);
    }

    @Test
    void anUpdatedSectionKeepsTheFilesLineEndingsAndAnUnchangedOneIsNotRewritten() throws IOException {
        bothInstalled();
        write(AGENTS, "a\r\n\r\n" + Integrations.MARK + "\r\n# Prompt Backup (MCP server `prompt-backup`)\r\nOUTDATED\r\n"
                + Integrations.MARK + "\r\nb\r\n");
        // as an earlier version wrote it: LF lines inside a CRLF file
        String mixed = "a\r\n\r\n" + Integrations.MARK + "\n" + Integrations.geminiInstructions().strip().replace("\r\n", "\n")
                + "\n" + Integrations.MARK + "\n";
        write(GEMINI_MD, mixed);

        integrations().install();

        assertThat(read(AGENTS)).endsWith(Integrations.MARK + "\r\nb\r\n").doesNotContain("OUTDATED");
        assertThat(read(AGENTS).replace("\r\n", "")).doesNotContain("\n", "\r");
        assertThat(read(GEMINI_MD)).isEqualTo(mixed);
    }

    // ----------------------------------------------------------------------------------- what the files can hold

    @Test
    void theCopiesAndNewFilesCanBeReadByNoMorePeopleThanTheFilesWithKeys() throws IOException {
        // on Windows a new file gets its folder's access list, not that of the file it copies or replaces
        String copilot = ".copilot/mcp-config.json";
        write("AppData/Roaming/Code/User/mcp.json", "{}");
        write(CONFIG, THEIR_CONFIG);
        write(SETTINGS, THEIR_SETTINGS);
        write(copilot, "{}");
        for (String file : List.of(CONFIG, SETTINGS, copilot)) {
            ownerOnly(home.resolve(file));
        }
        Object guarded = access(home.resolve(CONFIG));

        integrations().install();

        for (String file : List.of(CONFIG, SETTINGS, copilot)) {
            assertThat(access(home.resolve(file))).as(file).isEqualTo(guarded);
            assertThat(access(home.resolve(file + ".bak"))).as(file + ".bak").isEqualTo(guarded);
        }

        integrations().remove(CODEX_AND_GEMINI);

        for (String file : List.of(CONFIG, CONFIG + ".bak", SETTINGS, SETTINGS + ".bak")) {
            assertThat(access(home.resolve(file))).as(file + " after removing").isEqualTo(guarded);
        }
    }

    @Test
    void aCopyThatCantBeGivenItsAccessListKeepsTheCopyFromBefore() throws IOException {
        // the person may write in the folder, but not say who may read a new file there (Windows only: elsewhere the
        // maker of a file can always set its permissions)
        write(CONFIG, "model = \"x\"\n");
        write(CONFIG + ".bak", "the copy from before\n");
        AclFileAttributeView folder = Files.getFileAttributeView(codex, AclFileAttributeView.class);
        if (folder == null) {
            abort("No access lists here");
        }
        List<AclEntry> usual = folder.getAcl();
        Set<AclEntryPermission> modify = EnumSet.complementOf(EnumSet.of(AclEntryPermission.WRITE_ACL,
                AclEntryPermission.WRITE_OWNER, AclEntryPermission.DELETE_CHILD));
        try {
            folder.setAcl(List.of(
                    entry(Files.getOwner(codex), modify, AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT),
                    entry(ownerRights(), Set.of(AclEntryPermission.READ_ACL), AclEntryFlag.FILE_INHERIT,
                            AclEntryFlag.DIRECTORY_INHERIT, AclEntryFlag.INHERIT_ONLY)));
            requireThatANewFilesAccessListCantBeSet();

            Integrations.Report report = integrations().install();

            assertThat(read(CONFIG + ".bak")).isEqualTo("the copy from before\n");
            assertThat(read(CONFIG)).isEqualTo("model = \"x\"\n");
            assertThat(report.todo()).anyMatch(t -> t.startsWith("Codex CLI: ") && t.contains("couldn't be written"));
            try (Stream<Path> files = Files.list(codex)) {
                assertThat(files).noneMatch(file -> file.toString().endsWith(".tmp"));
            }
        } finally {
            folder.setAcl(usual);
        }
    }

    private static AclEntry entry(UserPrincipal who, Set<AclEntryPermission> may, AclEntryFlag... flags) {
        return AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(who).setPermissions(may).setFlags(flags)
                .build();
    }

    /** Windows's name for "whoever owns it": an entry for it takes away what an owner could otherwise always do. */
    private UserPrincipal ownerRights() {
        try {
            return home.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("OWNER RIGHTS");
        } catch (IOException e) {
            return abort("No \"OWNER RIGHTS\" here: " + e.getMessage());
        }
    }

    private void requireThatANewFilesAccessListCantBeSet() throws IOException {
        Path probe = Files.createFile(codex.resolve("probe"));
        AclFileAttributeView view = Files.getFileAttributeView(probe, AclFileAttributeView.class);
        try {
            view.setAcl(view.getAcl());
            abort("This account can set it all the same");
        } catch (AccessDeniedException e) {
            Files.delete(probe);
        }
    }

    /** Takes away everyone but the owner, as someone who guards a file with keys would. */
    private static void ownerOnly(Path file) throws IOException {
        if (Files.getFileAttributeView(file, PosixFileAttributeView.class) != null) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            return;
        }
        Files.getFileAttributeView(file, AclFileAttributeView.class).setAcl(List.of(AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW).setPrincipal(Files.getOwner(file))
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
    }

    /** Who may do what with a file, as its file system records it. */
    private static Object access(Path file) throws IOException {
        if (Files.getFileAttributeView(file, PosixFileAttributeView.class) != null) {
            return Files.getPosixFilePermissions(file);
        }
        return Files.getFileAttributeView(file, AclFileAttributeView.class).getAcl().stream()
                .map(entry -> entry.principal().getName()).distinct().sorted().toList();
    }

    @Test
    void aLinkToAFileThatIsNotThereIsLeftAloneAndSaid() throws IOException {
        // it reads as no file: writing would put a file of the setup's own where the person's link was
        write("AppData/Roaming/npm/gemini.cmd", "@echo off");
        Files.createDirectories(codex);
        Files.createDirectories(home.resolve("AppData/Roaming/Code/User"));
        Path nowhere = home.resolve("dotfiles/gone");
        List<String> files = List.of(CONFIG, AGENTS, SETTINGS, GEMINI_MD, ".copilot/mcp-config.json",
                "AppData/Roaming/Code/User/mcp.json");
        for (String file : files) {
            Files.createDirectories(home.resolve(file).getParent());
            try {
                Files.createSymbolicLink(home.resolve(file), nowhere);
            } catch (IOException | UnsupportedOperationException e) {
                abort("This account can't make symbolic links: " + e.getMessage());
            }
        }

        Integrations.Report report = integrations().install();

        for (String file : files) {
            assertThat(home.resolve(file)).as(file).isSymbolicLink();
            assertThat(report.todo()).as(file).anyMatch(todo -> todo.contains(home.resolve(file).toString())
                    && todo.contains("it is a link to a file that isn't there"));
        }
        assertThat(nowhere).doesNotExist();
    }

    @Test
    void instructionFilesThatAreOneFileKeepTheFirstToolsSection() throws IOException {
        // otherwise every run replaces one tool's section with the next one's, source id and all
        bothInstalled();
        write(".claude/CLAUDE.md", "# Mine\n");
        Files.createLink(home.resolve(AGENTS), home.resolve(".claude/CLAUDE.md"));
        Files.createLink(home.resolve(GEMINI_MD), home.resolve(".claude/CLAUDE.md"));
        integrations().install();
        String first = read(AGENTS);

        Integrations.Report second = integrations().install();

        assertThat(read(AGENTS)).isEqualTo(first).contains("claude-code-mcp")
                .doesNotContain("codex-mcp", "gemini-cli-mcp");
        assertThat(first.split(Pattern.quote(Integrations.MARK), -1)).hasSize(3); // one section
        assertThat(second.added()).isEmpty();
        assertThat(second.done()).anyMatch(d -> d.startsWith("~/.codex/AGENTS.md is the same file as "))
                .anyMatch(d -> d.startsWith("~/.gemini/GEMINI.md is the same file as "));
    }

    @Test
    void codexAndGeminiReadingOneFileGetCodexsSection() throws IOException {
        bothInstalled();
        write(AGENTS, "# Mine\n");
        Files.createDirectories(gemini);
        Files.createLink(home.resolve(GEMINI_MD), home.resolve(AGENTS));

        integrations().install();
        integrations().install();

        assertThat(read(GEMINI_MD)).contains("codex-mcp").doesNotContain("gemini-cli-mcp");

        integrations().remove(CODEX_AND_GEMINI);
        assertThat(read(AGENTS)).isEqualTo("# Mine\n");
    }

    @Test
    void removingTakesOutOnlyWhatTheSetupAdded() throws IOException {
        write(CONFIG, THEIR_CONFIG);
        write(AGENTS, "# My rules\n");
        write(SETTINGS, THEIR_SETTINGS);
        write(GEMINI_MD, "# Mine\n");
        Integrations.Report installed = integrations().install();

        Integrations.Report removed = integrations().remove(installed.added());

        assertThat(removed.todo()).isEmpty();
        assertThat(read(CONFIG)).isEqualTo(THEIR_CONFIG);
        assertThat(read(AGENTS)).isEqualTo("# My rules\n");
        assertThat(Json.parse(read(SETTINGS))).isEqualTo(Json.parse(THEIR_SETTINGS));
        assertThat(read(GEMINI_MD)).isEqualTo("# Mine\n");
        assertThat(removed.done()).containsExactlyInAnyOrder("Codex CLI: prompt-backup removed from ~/.codex/config.toml",
                "Codex CLI: backup instructions removed",
                "Gemini CLI: prompt-backup removed from ~/.gemini/settings.json",
                "Gemini CLI: backup instructions removed");
    }

    @Test
    void removingDeletesTheFilesTheSetupMade() throws IOException {
        bothInstalled();
        integrations().install();

        integrations().remove(CODEX_AND_GEMINI);

        assertThat(home.resolve(CONFIG)).doesNotExist();
        assertThat(home.resolve(AGENTS)).doesNotExist();
        assertThat(home.resolve(GEMINI_MD)).doesNotExist();
        assertThat(geminiServers()).isEmpty();
        assertThat(integrations().remove(CODEX_AND_GEMINI).done()).isEmpty();
    }

    @Test
    void removingFromFilesItWontRewriteSaysWhatToTakeOutByHand() throws IOException {
        String config = "# mine\n" + TABLE;
        String settings = "{ // mine\n \"mcpServers\": {\"prompt-backup\": {\"httpUrl\": \"http://localhost:18080/mcp\"}} }";
        write(CONFIG, config);
        write(SETTINGS, settings);

        Integrations.Report removed = integrations().remove(CODEX_AND_GEMINI);

        assertThat(read(CONFIG)).isEqualTo(config);
        assertThat(read(SETTINGS)).isEqualTo(settings);
        assertThat(removed.todo()).hasSize(2).anySatisfy(t -> assertThat(t).startsWith(
                        "Codex CLI: take [mcp_servers.prompt-backup] out of " + home.resolve(CONFIG) + " by hand ("))
                .anySatisfy(t -> assertThat(t).startsWith(
                        "Gemini CLI: take \"prompt-backup\" out of \"mcpServers\" in " + home.resolve(SETTINGS) + " by hand ("));

        write(CONFIG, "# nothing of ours\n");
        write(SETTINGS, "{ // nothing of ours\n}");
        assertThat(integrations().remove(CODEX_AND_GEMINI).todo()).isEmpty();
    }

    // ------------------------------------------------------------------------------- where each tool looks

    // ------------------------------------------------------------------------------------------------ files it can't trust

    @Test
    void aCodexConfigThatCodexCantLoadIsLeftAsItIs() throws IOException {
        Files.createDirectories(codex);
        String older = "[mcp_servers.prompt-backup]\nurl = \"http://localhost:1/mcp\"\n";
        for (String broken : List.of(older + older, "model = \"a\"\nmodel = \"b\"\n", "x = 007\n",
                "x = 2026-13-45\n")) {
            write(CONFIG, broken);

            Integrations.Report install = integrations().install();
            Integrations.Report remove = integrations().remove(EnumSet.of(Integrations.Item.CODEX_MCP));

            assertThat(read(CONFIG)).as(broken).isEqualTo(broken);
            assertThat(home.resolve(CONFIG + ".bak")).doesNotExist();
            assertThat(install.todo()).as(broken).anyMatch(t -> t.startsWith("Codex CLI: ")
                    && t.contains("it is not valid TOML"));
            assertThat(install.added()).doesNotContain(Integrations.Item.CODEX_MCP);
            assertThat(said(install)).noneMatch(s -> s.contains("prompt-backup added") || s.contains("now points"));
            if (broken.contains("prompt-backup")) {
                assertThat(remove.todo()).anyMatch(t -> t.contains("it is not valid TOML"));
            }
        }
    }

    private static final String OUR_HEADING = "# Prompt Backup (MCP server `prompt-backup`)\n";

    @Test
    void aStrayMarkerLineNeverCostsThePersonTheirText() throws IOException {
        bothInstalled();
        String mine = "# Mine\n" + Integrations.MARK + "\nkeep this line\n";
        write(AGENTS, mine);
        write(GEMINI_MD, mine);

        integrations().install(); // adds our section below
        Integrations.Report second = integrations().install();

        for (String file : List.of(AGENTS, GEMINI_MD)) {
            assertThat(read(file)).as(file).startsWith(mine + "\n" + Integrations.MARK + "\n" + OUR_HEADING);
        }
        assertThat(second.done()).noneMatch(d -> d.contains("backup instructions"));

        // an update rewrites our section alone
        write(AGENTS, mine + "\n" + Integrations.MARK + "\n" + OUR_HEADING + "OUTDATED\n" + Integrations.MARK + "\n");
        integrations().install();
        assertThat(read(AGENTS)).startsWith(mine).contains(Integrations.codexInstructions().strip())
                .doesNotContain("OUTDATED");

        integrations().remove(CODEX_AND_GEMINI);
        assertThat(read(AGENTS)).isEqualTo(mine);
        assertThat(read(GEMINI_MD)).isEqualTo(mine);
    }

    @Test
    void markerLinesThatDontClearlyMarkOurSectionLeaveTheFileAndSaySo() throws IOException {
        Files.createDirectories(codex);
        String section = Integrations.MARK + "\n" + OUR_HEADING + "OUTDATED\n";
        for (String unclear : List.of(
                // its closing line was deleted, and their own text follows
                section + "my own text\n",
                // closed by nothing but the next section's opening
                section + "my own text\n" + section + Integrations.MARK + "\n",
                // a pair around text that is not ours
                Integrations.MARK + "\nmy own text\n" + Integrations.MARK + "\n",
                Integrations.MARK + "\n# Prompt Backup notes\nmy own text\n" + Integrations.MARK + "\n")) {
            write(AGENTS, unclear);

            Integrations.Report install = integrations().install();
            Integrations.Report remove = integrations().remove(EnumSet.of(Integrations.Item.CODEX_INSTRUCTIONS));

            assertThat(read(AGENTS)).as(unclear).isEqualTo(unclear);
            assertThat(install.todo()).as(unclear).anyMatch(t -> t.startsWith("add or update the backup instructions in ")
                    && t.contains("AGENTS.md by hand") && t.contains(Integrations.MARK));
            assertThat(install.added()).doesNotContain(Integrations.Item.CODEX_INSTRUCTIONS);
            assertThat(said(install)).noneMatch(s -> s.contains("backup instructions added to"));
            assertThat(remove.todo()).as(unclear).anyMatch(t -> t.startsWith("take the backup instructions out of ")
                    && t.contains("AGENTS.md by hand"));
            assertThat(remove.done()).noneMatch(d -> d.contains("instructions removed"));
        }
    }

    @Test
    void aSectionSavedWithAByteOrderMarkIsStillOurs() throws IOException {
        Files.createDirectories(codex);
        write(AGENTS, "\uFEFF" + Integrations.MARK + "\r\n" + OUR_HEADING.replace("\n", "\r\n") + "OUTDATED\r\n"
                + Integrations.MARK + "\r\nmine\r\n");

        integrations().install();

        assertThat(read(AGENTS)).startsWith("\uFEFF" + Integrations.MARK + "\r\n").endsWith("\r\nmine\r\n")
                .doesNotContain("OUTDATED");
        integrations().remove(EnumSet.of(Integrations.Item.CODEX_INSTRUCTIONS));
        assertThat(read(AGENTS)).isEqualTo("\uFEFFmine\r\n");
    }

    @Test
    void aVeryLongRunInAFileDoesNotStopTheSetup() throws IOException {
        bothInstalled();
        String mine = "# Mine\n" + Integrations.MARK + "\n" + "\n".repeat(100_000) + "the end\n";
        write(".claude/CLAUDE.md", mine);
        write(AGENTS, mine);
        write(CONFIG, "x = 1." + "1".repeat(100_000) + "\n");

        Integrations.Report report = integrations().install();

        assertThat(report.added()).contains(Integrations.Item.CLAUDE_INSTRUCTIONS, Integrations.Item.CODEX_MCP,
                Integrations.Item.CODEX_INSTRUCTIONS);
        assertThat(read(CONFIG)).endsWith("\n\n" + TABLE);
        integrations().remove(report.added());
        assertThat(read(".claude/CLAUDE.md")).isEqualTo(mine);
        assertThat(read(AGENTS)).isEqualTo(mine);
    }

    @Test
    void blankLinesBetweenTheMarkerAndOurHeadingDontHideOurSection() throws IOException {
        Files.createDirectories(codex);
        write(AGENTS, Integrations.MARK + "\r\n\r\n \t\r\n" + OUR_HEADING + "OUTDATED\n" + Integrations.MARK + "\n");

        integrations().install();

        assertThat(read(AGENTS)).doesNotContain("OUTDATED");
        assertThat(read(AGENTS).split(Pattern.quote(Integrations.MARK), -1)).hasSize(3);
    }

    @Test
    void takingOurSectionOutOfAFileWithTwoNamesEmptiesItAndKeepsBoth() throws IOException {
        // deleting one name would leave our section under the other
        write(".claude/CLAUDE.md", "");
        Files.createDirectories(codex);
        Files.createLink(home.resolve(AGENTS), home.resolve(".claude/CLAUDE.md"));
        Integrations.Report installed = integrations().install();

        integrations().remove(installed.added()); // the uninstall: only CLAUDE.md is recorded as ours

        assertThat(read(".claude/CLAUDE.md")).isEmpty();
        assertThat(read(AGENTS)).isEmpty();
    }

    @Test
    void takingOurSectionOutLeavesLinksAsTheyWere() throws IOException {
        // AGENTS.md leads to CLAUDE.md, and GEMINI.md to a file among their own
        write(".claude/CLAUDE.md", "");
        write("dotfiles/gemini.md", "");
        write("AppData/Roaming/npm/gemini.cmd", "@echo off");
        Files.createDirectories(codex);
        Files.createDirectories(gemini);
        try {
            Files.createSymbolicLink(home.resolve(AGENTS), home.resolve(".claude/CLAUDE.md"));
            Files.createSymbolicLink(home.resolve(GEMINI_MD), home.resolve("dotfiles/gemini.md"));
        } catch (IOException | UnsupportedOperationException e) {
            abort("This account can't make symbolic links: " + e.getMessage());
        }
        Integrations.Report installed = integrations().install();

        integrations().remove(installed.added());

        assertThat(read(AGENTS)).isEmpty(); // not a dead link
        assertThat(home.resolve(GEMINI_MD)).isSymbolicLink();
        assertThat(read("dotfiles/gemini.md")).isEmpty();
    }

    @Test
    void aBridgeThroughMcpRemoteIsKnownWithOrWithoutItsVersion() throws IOException {
        bothInstalled();
        for (String bridge : List.of("mcp-remote", "mcp-remote@0.21.1", "mcp-remote@latest")) {
            String config = "[mcp_servers.prompt-backup]\ncommand = \"npx\"\nargs = [\"-y\", \"" + bridge + "\", \"%s\"]\n";
            String settings = "{\"mcpServers\": {\"prompt-backup\": {\"command\": \"npx\", \"args\": [\"-y\", \""
                    + bridge + "\", \"%s\"]}}}";
            write(CONFIG, config.formatted("http://localhost:18080/mcp"));
            write(SETTINGS, settings.formatted("http://localhost:18080/mcp"));

            integrations().install();

            assertThat(read(CONFIG)).as(bridge).isEqualTo(TABLE);
            assertThat(geminiServers()).as(bridge).isEqualTo(Map.of("prompt-backup",
                    Map.of("url", "http://localhost:18080/mcp", "type", "http")));

            write(CONFIG, config.formatted("http://192.168.1.43:31880/mcp"));
            write(SETTINGS, settings.formatted("http://192.168.1.43:31880/mcp"));

            Integrations.Report kept = integrations().install();

            assertThat(read(CONFIG)).as(bridge).isEqualTo(config.formatted("http://192.168.1.43:31880/mcp"));
            assertThat(read(SETTINGS)).as(bridge).isEqualTo(settings.formatted("http://192.168.1.43:31880/mcp"));
            assertThat(kept.done()).as(bridge).contains(
                    "Codex CLI: prompt-backup kept as it is: it reaches 192.168.1.43, another computer",
                    "Gemini CLI: prompt-backup kept as it is: it reaches 192.168.1.43, another computer");
        }
        // another package is another program, whatever it is called
        assertThat(Integrations.elsewhere(Map.of("command", "npx", "args",
                List.of("-y", "mcp-remote-proxy", "http://localhost:18080/mcp")))).startsWith("starts npx");
    }

    @Test
    void aNumberTooLargeToReadIsNotQuotedInTheMessages() throws IOException {
        for (String number : List.of("1e9999999999", "-7.5e-9999999999", "9".repeat(5_000))) {
            write(SETTINGS, "{\"mcpServers\": {\"prompt-backup\": {\"url\": \"http://localhost:1/mcp\"}}, \"n\": "
                    + number + "}");
            String before = read(SETTINGS);

            Integrations.Report install = integrations().install();
            Integrations.Report remove = integrations().remove(EnumSet.of(Integrations.Item.GEMINI_MCP));

            assertThat(read(SETTINGS)).isEqualTo(before);
            assertThat(install.todo()).anyMatch(t -> t.contains("settings.json"));
            assertThat(Stream.concat(said(install).stream(), said(remove).stream()))
                    .noneMatch(s -> s.contains("9999999999") || s.contains("BigDecimal"));
        }
    }

    @Test
    void codexHomeSaysWhereCodexsFilesAre() throws IOException {
        codex = home.resolve("work/codex");
        Files.createDirectories(codex);

        Integrations.Report report = integrations().install();

        assertThat(read("work/codex/config.toml")).isEqualTo(TABLE);
        assertThat(read("work/codex/AGENTS.md")).contains("codex-mcp");
        assertThat(home.resolve(".codex")).doesNotExist();
        assertThat(report.done()).anyMatch(d -> d.contains(home.resolve("work/codex/config.toml").toString()));
    }

    @Test
    void codexsOverrideFileGetsTheInstructionTooWhenItHasText() throws IOException {
        // Codex reads AGENTS.override.md instead of AGENTS.md when it has text
        write(".codex/AGENTS.override.md", "Today: be brief.\n");

        integrations().install();

        assertThat(read(".codex/AGENTS.override.md")).startsWith("Today: be brief.\n").contains("codex-mcp");
        assertThat(read(AGENTS)).contains("codex-mcp");

        integrations().remove(CODEX_AND_GEMINI);
        assertThat(read(".codex/AGENTS.override.md")).isEqualTo("Today: be brief.\n");
        assertThat(home.resolve(AGENTS)).doesNotExist();
    }

    @Test
    void anEmptyOverrideFileStaysEmptyAsFillingItWouldHideAgentsMd() throws IOException {
        write(".codex/AGENTS.override.md", "\n");

        integrations().install();

        assertThat(read(".codex/AGENTS.override.md")).isEqualTo("\n");
    }

    @Test
    void theInstructionGoesIntoTheContextFileGeminiIsSetToRead() throws IOException {
        write(SETTINGS, "{ // comments here\n \"context\": { \"fileName\": \"AGENTS.md\" } }");

        integrations().install();

        assertThat(read(".gemini/AGENTS.md")).contains("gemini-cli-mcp");
        assertThat(home.resolve(GEMINI_MD)).doesNotExist();
        integrations().remove(CODEX_AND_GEMINI);
        assertThat(home.resolve(".gemini/AGENTS.md")).doesNotExist();

        write(SETTINGS, "{ \"context\": { \"fileName\": [\"CONTEXT.md\", \"GEMINI.md\"] } }");
        integrations().install();
        assertThat(read(GEMINI_MD)).contains("gemini-cli-mcp");
        assertThat(home.resolve(".gemini/CONTEXT.md")).doesNotExist();

        // never a path, nor a file that is no text file: the instruction stays in Gemini's GEMINI.md
        for (String name : List.of("../x.md", "settings.json")) {
            integrations().remove(CODEX_AND_GEMINI);
            write(SETTINGS, "{ \"context\": { \"fileName\": \"" + name + "\" } }");
            integrations().install();
            assertThat(read(GEMINI_MD)).as(name).contains("gemini-cli-mcp");
            assertThat(read(SETTINGS)).as(name).doesNotContain(Integrations.MARK);
        }
    }

    @Test
    void theSettingsThatHoldKeysAreReplacedNeverWrittenInto() throws IOException {
        // so that a full disk can't leave them half written
        write(CONFIG, THEIR_CONFIG);
        write(SETTINGS, THEIR_SETTINGS);
        Files.createLink(home.resolve("same-config"), home.resolve(CONFIG));
        Files.createLink(home.resolve("same-settings"), home.resolve(SETTINGS));

        integrations().install();

        assertThat(read("same-config")).isEqualTo(THEIR_CONFIG);
        assertThat(read("same-settings")).isEqualTo(THEIR_SETTINGS);
        assertThat(read(CONFIG)).contains("prompt-backup");
        assertThat(read(SETTINGS)).contains("prompt-backup");
    }
}
