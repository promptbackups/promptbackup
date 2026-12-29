package com.kvn.promptstore.setup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code setup integrations --installer}: an uninstall takes away only what its install added, never settings that were
 * there before (in a sandbox home, without the real claude CLI).
 */
class SetupCliTest {

    @TempDir
    Path home;

    private String run(String... extra) {
        List<String> args = new ArrayList<>(List.of("setup", "integrations", "--home", home.toString(), "--no-claude-mcp"));
        args.addAll(List.of(extra));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int code = SetupCli.run(args.toArray(String[]::new), new PrintStream(out, true, StandardCharsets.UTF_8), System.err);
        assertThat(code).isZero();
        return out.toString(StandardCharsets.UTF_8);
    }

    private String read(String relative) throws IOException {
        return Files.readString(home.resolve(relative), StandardCharsets.UTF_8);
    }

    private Path record() {
        return home.resolve("AppData/Local/PromptBackup/integrations-added.txt");
    }

    @Test
    void anInstallerUninstallRemovesOnlyWhatItsInstallAdded() throws IOException {
        Files.createDirectories(home.resolve(".claude"));
        run(); // Claude Code connected by hand before PromptBackup was installed: nothing recorded
        assertThat(record()).doesNotExist();
        Files.createDirectories(home.resolve("AppData/Roaming/Code/User")); // then VS Code arrives

        run("--installer"); // the installer adds VS Code only
        assertThat(Files.readAllLines(record()))
                .containsExactlyInAnyOrder("VSCODE_MCP", "COPILOT_MCP", "VSCODE_INSTRUCTIONS");
        run("--installer"); // an update adds nothing and keeps the record
        assertThat(Files.readAllLines(record()))
                .containsExactlyInAnyOrder("VSCODE_MCP", "COPILOT_MCP", "VSCODE_INSTRUCTIONS");

        String removed = run("--installer", "--remove");

        assertThat(removed).contains("VS Code: prompt-backup removed", "Copilot: prompt-backup removed")
                .doesNotContain("Claude Code");
        assertThat(read("AppData/Roaming/Code/User/mcp.json")).doesNotContain("prompt-backup");
        assertThat(read(".copilot/mcp-config.json")).doesNotContain("prompt-backup");
        assertThat(home.resolve(".copilot/copilot-instructions.md")).doesNotExist();
        assertThat(read(".claude/settings.json")).contains(Integrations.PERMISSION);
        assertThat(read(".claude/CLAUDE.md")).contains(Integrations.MARK);
        assertThat(record()).doesNotExist();
    }

    @Test
    void settingsThatWereThereBeforeAreLeftAlone() throws IOException {
        Files.createDirectories(home.resolve(".claude"));
        Files.createDirectories(home.resolve("AppData/Roaming/Code/User"));
        run(); // everything connected before PromptBackup was installed
        String claudeMd = read(".claude/CLAUDE.md");

        assertThat(run("--installer")).contains("Everything was already set up");
        assertThat(record()).doesNotExist();
        String removed = run("--installer", "--remove");

        assertThat(removed).contains("left alone");
        assertThat(read(".claude/CLAUDE.md")).isEqualTo(claudeMd);
        assertThat(read(".claude/settings.json")).contains(Integrations.PERMISSION);
        assertThat(read("AppData/Roaming/Code/User/mcp.json")).contains("prompt-backup");
    }

    @Test
    void aCopilotEntryTheirOwnBeforeTheInstallStaysThroughTheUninstall() throws IOException {
        Files.createDirectories(home.resolve("AppData/Roaming/Code/User"));
        Files.createDirectories(home.resolve(".copilot"));
        String theirs = "{\"mcpServers\":{\"prompt-backup\":{\"type\":\"http\",\"url\":\"http://localhost:18080/mcp\"}}}";
        Files.writeString(home.resolve(".copilot/mcp-config.json"), theirs, StandardCharsets.UTF_8);

        run("--installer");
        assertThat(Files.readAllLines(record())).doesNotContain("COPILOT_MCP");
        run("--installer", "--remove");

        assertThat(read(".copilot/mcp-config.json")).isEqualTo(theirs);
    }

    @Test
    void theSetupsLogNeverHoldsTheSecretsOfAnAddressElsewhere() throws IOException {
        String theirs = "{\"type\":\"http\",\"url\":"
                + "\"https://s3cretuser:s3cretpassword@pb.example.com/s3cretpath/mcp?key=s3cretkey\"}";
        Files.createDirectories(home.resolve("AppData/Roaming/Code/User"));
        Files.createDirectories(home.resolve(".copilot"));
        Files.writeString(home.resolve("AppData/Roaming/Code/User/mcp.json"),
                "{\"servers\":{\"prompt-backup\":" + theirs + "}}", StandardCharsets.UTF_8);
        Files.writeString(home.resolve(".copilot/mcp-config.json"),
                "{\"mcpServers\":{\"prompt-backup\":" + theirs + "}}", StandardCharsets.UTF_8);

        String printed = run("--installer", "--log");

        String log = read("AppData/Local/PromptBackup/setup-integrations.log");
        assertThat(log).contains("VS Code: prompt-backup kept as it is: it reaches pb.example.com, another computer",
                "Copilot: prompt-backup kept as it is: it reaches pb.example.com, another computer")
                .doesNotContain("s3cret");
        assertThat(printed).doesNotContain("s3cret");
    }

    @Test
    void copilotHomeIsHonouredWhenItNamesAFolderByItsFullPath() {
        Path usual = home.resolve(".copilot");
        String full = home.resolve("work").resolve("copilot").toString();

        assertThat(SetupCli.copilotFolder(full, home)).isEqualTo(Path.of(full));
        for (String unusable : new String[] {null, "", "  ", "copilot", "~/copilot", "%USERPROFILE%/x", "a\0b"}) {
            assertThat(SetupCli.copilotFolder(unusable, home)).as(unusable).isEqualTo(usual);
        }
    }

    @Test
    void anInstallerUninstallTakesCodexAndGeminiOutAgainAndLeavesTheirOwnSettings() throws IOException {
        Files.createDirectories(home.resolve(".codex"));
        Files.createDirectories(home.resolve(".gemini"));
        Files.writeString(home.resolve(".codex/config.toml"), "model = \"x\"\n", StandardCharsets.UTF_8);
        Files.writeString(home.resolve(".gemini/settings.json"), "{\n  \"theme\": \"Dracula\"\n}\n",
                StandardCharsets.UTF_8);

        assertThat(run("--installer")).contains("done: Codex CLI: prompt-backup added",
                "done: Gemini CLI: prompt-backup added");
        assertThat(Files.readAllLines(record()))
                .containsExactlyInAnyOrder("CODEX_MCP", "CODEX_INSTRUCTIONS", "GEMINI_MCP", "GEMINI_INSTRUCTIONS");
        assertThat(run("--installer")).contains("Everything was already set up (Codex CLI, Gemini CLI).");

        run("--installer", "--remove");

        assertThat(read(".codex/config.toml")).isEqualTo("model = \"x\"\n");
        assertThat(read(".gemini/settings.json")).contains("\"theme\": \"Dracula\"").doesNotContain("prompt-backup");
        assertThat(home.resolve(".codex/AGENTS.md")).doesNotExist();
        assertThat(home.resolve(".gemini/GEMINI.md")).doesNotExist();
        assertThat(record()).doesNotExist();
    }

    @Test
    void anInstallerUninstallAlsoTakesAwayTheSettingsFileItMadeForGeminiCli() throws IOException {
        Files.createDirectories(home.resolve("AppData/Roaming/npm"));
        Files.writeString(home.resolve("AppData/Roaming/npm/gemini.cmd"), "@echo off", StandardCharsets.UTF_8);
        run("--installer");
        assertThat(home.resolve(".gemini/settings.json")).exists();
        run("--installer"); // an update: still remembered

        run("--installer", "--remove");

        assertThat(home.resolve(".gemini/settings.json")).doesNotExist();
    }

    @Test
    void whenNoToolIsFoundTheAnswerNamesCodexAndGeminiToo() {
        assertThat(run()).startsWith("No Claude Code, VS Code, IntelliJ Copilot, Claude Desktop, Codex CLI or Gemini CLI "
                + "settings found for ");
    }

    @Test
    void codexHomeAndGeminiCliHomeAreHonouredWhenTheyNameAFolderByItsFullPath() {
        String full = home.resolve("work").toString();

        assertThat(SetupCli.codexFolder(full, home)).isEqualTo(Path.of(full));
        assertThat(SetupCli.geminiFolder(full, home)).isEqualTo(Path.of(full).resolve(".gemini")); // it makes .gemini in it
        for (String unusable : new String[] {null, "", "  ", "codex", "~/codex", "a\0b"}) {
            assertThat(SetupCli.codexFolder(unusable, home)).as(unusable).isEqualTo(home.resolve(".codex"));
            assertThat(SetupCli.geminiFolder(unusable, home)).as(unusable).isEqualTo(home.resolve(".gemini"));
        }
    }

    @Test
    void aRemoveByHandStillRemovesEverything() throws IOException {
        Files.createDirectories(home.resolve(".claude"));
        run();

        run("--remove");

        assertThat(read(".claude/settings.json")).doesNotContain(Integrations.PERMISSION);
        assertThat(home.resolve(".claude/CLAUDE.md")).doesNotExist();
    }

    @Test
    void claudeDesktopStartsTheBridgeWithTheAppsOwnJavaAndAppFile() throws IOException {
        Path app = Files.createFile(home.resolve("prompt-store.war"));
        Path javaHome = home.resolve("jre");

        assertThat(SetupCli.bridgeCommand(javaHome.toString(), app.toString(), true))
                .containsExactly(javaHome.resolve("bin").resolve("java.exe").toString(), "-jar", app.toString(), "mcp-stdio");
        assertThat(SetupCli.bridgeCommand(javaHome.toString(), app.toString(), false).get(0))
                .isEqualTo(javaHome.resolve("bin").resolve("java").toString());
        // run from a build or an IDE (a class path, not the app file): no command to give Claude Desktop
        assertThat(SetupCli.bridgeCommand(javaHome.toString(), "target/classes" + java.io.File.pathSeparator + app, true)).isNull();
        assertThat(SetupCli.bridgeCommand(javaHome.toString(), home.resolve("missing.war").toString(), true)).isNull();
    }
}
