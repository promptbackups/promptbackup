package com.kvn.promptstore.setup;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The per-user AI-tool setup, in a sandbox home with a fake {@code claude} CLI. */
class IntegrationsTest {

    @TempDir
    Path home;

    private Path appData;
    private Path localAppData;
    /** Copilot's folder: ~/.copilot, or where COPILOT_HOME says. */
    private Path copilotHome;
    private final List<String> calls = new ArrayList<>();
    /** Exit code of "claude mcp get" (1 = not configured); null = no CLI installed. */
    private Integer mcpGet = 1;
    /** What "claude mcp get" prints. */
    private String mcpGetOutput = "";
    private String server = "http://localhost:18080/";
    /** How Claude Desktop starts the bridge; null = the setup can't tell (not run from an installed app). */
    private List<String> bridge = List.of("C:\\PB\\jre\\bin\\java.exe", "-jar", "C:\\PB\\prompt-store.war", "mcp-stdio");

    @BeforeEach
    void dirs() {
        appData = home.resolve("AppData/Roaming");
        localAppData = home.resolve("AppData/Local");
        copilotHome = home.resolve(".copilot");
    }

    private Integrations integrations() {
        return new Integrations(home, appData, localAppData, copilotHome, server, false, true, bridge, command -> {
            String line = String.join(" ", command.subList(command.indexOf("claude"), command.size()));
            calls.add(line);
            if (mcpGet == null) {
                throw new IOException("claude: not found");
            }
            boolean get = line.startsWith("claude mcp get");
            return new Integrations.Commands.Result(get ? mcpGet : 0, get ? mcpGetOutput : "");
        });
    }

    private void write(String relative, String content) throws IOException {
        Path file = home.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private String read(String relative) throws IOException {
        return Files.readString(home.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void setsUpEveryInstalledToolKeepsEverythingElseAndIsIdempotent() throws IOException {
        write(".claude/settings.json", """
                {
                  "permissions": { "allow": ["Bash", "PowerShell"] },
                  "hooks": {
                    "Stop": [
                      { "hooks": [ { "type": "command", "command": "node \\"C:/x/.promptbackup/promptbackup-hook.mjs\\"", "timeout": 30 } ] },
                      { "hooks": [ { "type": "command", "command": "echo other-stop-hook" } ] }
                    ],
                    "PostToolUse": [ { "matcher": "Write", "hooks": [ { "type": "command", "command": "echo fmt" } ] } ]
                  },
                  "model": "opus", "ratio": 0.0001
                }""");
        write(".claude/CLAUDE.md", "# My rules\n\nKeep this.\n\n" + Integrations.MARK + "\n## Prompt Backup\n\nold hook text\n"
                + Integrations.MARK + "\n\nAnd this after.\n");
        write(".promptbackup/promptbackup-hook.mjs", "hook");
        write("AppData/Roaming/Code/User/mcp.json", "{\"servers\": {\"other\": {\"url\": \"http://x\"}}}");

        Integrations.Report first = integrations().install();

        assertThat(first.tools()).containsExactly("Claude Code", "VS Code");
        assertThat(first.todo()).isEmpty();
        assertThat(first.done()).anyMatch(d -> d.contains("Stop hook removed")).anyMatch(d -> d.contains("pre-approved"))
                .anyMatch(d -> d.contains("MCP server prompt-backup added")).anyMatch(d -> d.contains("VS Code"));
        @SuppressWarnings("unchecked")
        Map<String, Object> settings = (Map<String, Object>) Json.parse(read(".claude/settings.json"));
        assertThat(settings).containsEntry("model", "opus").containsKey("ratio");
        assertThat(read(".claude/settings.json")).contains("\"ratio\": 0.0001").doesNotContain("promptbackup-hook")
                .contains("echo other-stop-hook").contains("echo fmt");
        assertThat(((Map<?, ?>) settings.get("permissions")).get("allow"))
                .isEqualTo(List.of("Bash", "PowerShell", "mcp__prompt-backup"));
        assertThat(home.resolve(".claude/settings.json.bak")).exists();
        String claudeMd = read(".claude/CLAUDE.md");
        assertThat(claudeMd).startsWith("# My rules\n\nKeep this.\n\n" + Integrations.MARK + "\n")
                .endsWith("\n\nAnd this after.\n").doesNotContain("old hook text")
                .contains(Integrations.claudeInstructions().strip());
        assertThat(home.resolve(".promptbackup")).doesNotExist();
        assertThat(read("AppData/Roaming/Code/User/mcp.json")).contains("\"other\"")
                .contains("\"prompt-backup\": {\n      \"type\": \"http\",\n      \"url\": \"http://localhost:18080/mcp\"\n    }");
        assertThat(read(".copilot/copilot-instructions.md")).startsWith(Integrations.MARK + "\n# Prompt Backup (MCP server `prompt-backup`)\n");
        assertThat(home.resolve("AppData/Local/github-copilot")).doesNotExist();
        assertThat(calls).containsExactly("claude mcp get prompt-backup",
                "claude mcp add --scope user --transport http prompt-backup http://localhost:18080/mcp");

        mcpGet = 0; // now configured, as the real CLI reports it
        mcpGetOutput = "prompt-backup:\n  Scope: User config (available in all your projects)\n  Type: http\n"
                + "  URL: http://localhost:18080/mcp\n";
        Integrations.Report second = integrations().install();
        assertThat(second.done()).isEmpty();
        assertThat(second.todo()).isEmpty();
    }

    @Test
    void aSettingsFileWithCommentsIsNotRewrittenButReported() throws IOException {
        String jsonc = "{\n  // my servers\n  \"servers\": {},\n}\n";
        write("AppData/Roaming/Code/User/mcp.json", jsonc);

        Integrations.Report report = integrations().install();

        assertThat(read("AppData/Roaming/Code/User/mcp.json")).isEqualTo(jsonc);
        assertThat(report.todo()).singleElement().asString().contains("mcp.json").contains("by hand")
                .contains("http://localhost:18080/mcp");
    }

    @Test
    void withoutTheCliTheServerGoesIntoClaudeJson() throws IOException {
        mcpGet = null;
        write(".claude.json", "{\"numStartups\": 12, \"projects\": {\"C:/x\": {\"allowedTools\": []}}, \"mcpServers\": {}}");

        Integrations.Report report = integrations().install();

        assertThat(report.done()).anyMatch(d -> d.contains("~/.claude.json"));
        assertThat(read(".claude.json")).contains("\"numStartups\": 12").contains("\"allowedTools\": []")
                .contains("\"prompt-backup\": {\n      \"type\": \"http\",\n      \"url\": \"http://localhost:18080/mcp\"");
    }

    @Test
    void anEntryWithAnOldAddressIsUpdated() throws IOException {
        mcpGet = null;
        server = "http://localhost:18095";
        write("AppData/Roaming/Code/User/mcp.json", "{\"servers\":{\"prompt-backup\":{\"type\":\"http\",\"url\":"
                + "\"http://localhost:18080/mcp\"},\"other\":{\"url\":\"x\"}}}");
        write("AppData/Local/github-copilot/intellij/mcp.json",
                "{\"servers\":{\"prompt-backup\":{\"url\":\"http://localhost:18080/mcp\"}}}");
        write(".claude.json", "{\"mcpServers\":{\"prompt-backup\":{\"type\":\"http\",\"url\":\"http://localhost:18080/mcp\"}}}");

        Integrations.Report report = integrations().install();

        for (String file : List.of("AppData/Roaming/Code/User/mcp.json", "AppData/Local/github-copilot/intellij/mcp.json",
                ".claude.json")) {
            assertThat(read(file)).as(file).contains("\"url\": \"http://localhost:18095/mcp\"").doesNotContain("18080");
        }
        assertThat(read("AppData/Roaming/Code/User/mcp.json")).contains("\"other\"")
                .contains("\"prompt-backup\": {\n      \"type\": \"http\",");
        assertThat(report.done()).anyMatch(d -> d.contains("now points at http://localhost:18095/mcp"));
    }

    @Test
    void everyClientIsSetToStreamableHttpEvenWhereItUsedSse() throws IOException {
        write("AppData/Roaming/Code/User/mcp.json",
                "{\"servers\":{\"prompt-backup\":{\"type\":\"sse\",\"url\":\"http://localhost:18080/sse\"}}}");
        write("AppData/Local/github-copilot/intellij/mcp.json",
                "{\"servers\":{\"prompt-backup\":{\"url\":\"http://localhost:18080/mcp\"}}}");
        mcpGet = 0;
        mcpGetOutput = "prompt-backup:\n  Scope: User config (available in all your projects)\n  Type: sse\n"
                + "  URL: http://localhost:18080/mcp\n";
        write(".claude/settings.json", "{}");

        integrations().install();

        assertThat(read("AppData/Roaming/Code/User/mcp.json"))
                .contains("\"type\": \"http\"").contains("\"url\": \"http://localhost:18080/mcp\"").doesNotContain("sse");
        assertThat(read("AppData/Local/github-copilot/intellij/mcp.json")).contains("\"type\": \"http\"");
        assertThat(calls).containsExactly("claude mcp get prompt-backup", "claude mcp remove --scope user prompt-backup",
                "claude mcp add --scope user --transport http prompt-backup http://localhost:18080/mcp");
    }

    @Test
    void aFreshIntellijEntryUsesStreamableHttp() throws IOException {
        Files.createDirectories(localAppData.resolve("github-copilot/intellij"));

        integrations().install();

        assertThat(read("AppData/Local/github-copilot/intellij/mcp.json"))
                .contains("\"prompt-backup\": {\n      \"type\": \"http\",\n      \"url\": \"http://localhost:18080/mcp\"");
    }

    @Test
    void theCliEntryIsReplacedWhenItPointsElsewhere() throws IOException {
        server = "http://localhost:18095";
        mcpGet = 0;
        mcpGetOutput = "prompt-backup:\n  Scope: User config (available in all your projects)\n  Type: http\n"
                + "  URL: http://localhost:18080/mcp\n";
        write(".claude/settings.json", "{}");

        integrations().install();

        assertThat(calls).containsExactly("claude mcp get prompt-backup", "claude mcp remove --scope user prompt-backup",
                "claude mcp add --scope user --transport http prompt-backup http://localhost:18095/mcp");

        calls.clear();
        mcpGetOutput = "prompt-backup:\n  Scope: User config (available in all your projects)\n  Type: http\n"
                + "  URL: http://localhost:18095/mcp\n";
        integrations().install();
        assertThat(calls).containsExactly("claude mcp get prompt-backup");
    }

    @Test
    void aProjectEntryDoesNotCountAsTheUserServer() throws IOException {
        // "claude mcp get" also reports a project's .mcp.json (here: one the user rejected) - that is not the
        // user-scope server every project needs, so it is added and the project entry is left alone
        mcpGet = 0;
        mcpGetOutput = "prompt-backup:\n  Scope: Project config (shared via .mcp.json)\n"
                + "  Status: ✘ Rejected (see disabledMcpjsonServers in settings)\n  Type: http\n"
                + "  URL: http://localhost:18080/mcp\n";
        write(".claude/settings.json", "{}");

        Integrations.Report report = integrations().install();

        assertThat(calls).containsExactly("claude mcp get prompt-backup",
                "claude mcp add --scope user --transport http prompt-backup http://localhost:18080/mcp");
        assertThat(report.done()).contains("Claude Code: MCP server prompt-backup added for all projects");
    }

    @Test
    void nothingIsCreatedForToolsThatAreNotInstalled() throws IOException {
        Integrations.Report report = integrations().install();

        assertThat(report.tools()).isEmpty();
        assertThat(report.done()).isEmpty();
        try (var files = Files.list(home)) {
            assertThat(files.toList()).isEmpty();
        }
        assertThat(calls).isEmpty();
    }

    @Test
    void removeUndoesTheSetupAndKeepsTheUsersOwnContent() throws IOException {
        write(".claude/settings.json", "{\"permissions\": {\"allow\": [\"Bash\"]}}");
        write(".claude/CLAUDE.md", "# Mine\n");
        Files.createDirectories(localAppData.resolve("github-copilot/intellij"));
        Files.createDirectories(appData.resolve("Code/User"));
        integrations().install();
        calls.clear();

        Integrations.Report report = integrations().remove();

        assertThat(report.done()).isNotEmpty();
        assertThat(read(".claude/settings.json")).doesNotContain("prompt-backup").contains("Bash");
        assertThat(read(".claude/CLAUDE.md")).isEqualTo("# Mine\n");
        assertThat(read("AppData/Roaming/Code/User/mcp.json")).doesNotContain("prompt-backup");
        assertThat(read(COPILOT_CONFIG)).doesNotContain("prompt-backup");
        assertThat(read("AppData/Local/github-copilot/intellij/mcp.json")).doesNotContain("prompt-backup");
        assertThat(home.resolve(".copilot/copilot-instructions.md")).doesNotExist();
        assertThat(home.resolve("AppData/Local/github-copilot/intellij/global-copilot-instructions.md")).doesNotExist();
        assertThat(calls).containsExactly("claude mcp remove --scope user prompt-backup");
    }

    @Test
    void installReportsOnlyWhatItAdded() throws IOException {
        // VS Code already had the server and the instructions (set up before); updating them is not adding them
        write("AppData/Roaming/Code/User/mcp.json",
                "{\"servers\":{\"prompt-backup\":{\"type\":\"http\",\"url\":\"http://localhost:18080/mcp\"}}}");
        write(".copilot/copilot-instructions.md", Integrations.MARK + "\nolder instructions\n" + Integrations.MARK + "\n");
        write(".claude/settings.json", "{}");

        Integrations.Report report = integrations().install();

        assertThat(report.done()).anyMatch(d -> d.contains("VS Code: backup instructions")); // rewritten, though
        // Copilot's own file is new in this version: an update adds it, though VS Code itself was connected before
        assertThat(report.added()).containsExactlyInAnyOrder(Integrations.Item.CLAUDE_PERMISSION,
                Integrations.Item.CLAUDE_INSTRUCTIONS, Integrations.Item.CLAUDE_MCP, Integrations.Item.CLAUDE_SESSION_HOOK,
                Integrations.Item.COPILOT_MCP);

        mcpGet = 0;
        mcpGetOutput = "prompt-backup:\n  Scope: User config (available in all your projects)\n  Type: http\n"
                + "  URL: http://localhost:18080/mcp\n";
        assertThat(integrations().install().added()).isEmpty(); // everything there now
    }

    @Test
    void removeTakesOnlyTheGivenItems() throws IOException {
        write(".claude/settings.json", "{}");
        Files.createDirectories(appData.resolve("Code/User"));
        integrations().install();
        calls.clear();

        integrations().remove(EnumSet.of(Integrations.Item.VSCODE_MCP, Integrations.Item.CLAUDE_INSTRUCTIONS));

        assertThat(read("AppData/Roaming/Code/User/mcp.json")).doesNotContain("prompt-backup");
        assertThat(home.resolve(".claude/CLAUDE.md")).doesNotExist();
        assertThat(read(".claude/settings.json")).contains(Integrations.PERMISSION);
        assertThat(read(".copilot/copilot-instructions.md")).contains(Integrations.MARK);
        assertThat(calls).isEmpty(); // the Claude Code MCP server stays
    }

    // ------------------------------------------------------------------------------------------------ Copilot's file

    private static final String COPILOT_CONFIG = ".copilot/mcp-config.json";

    /** Someone's own Copilot file: two servers and a setting, none of them ours. */
    private static final String THEIR_COPILOT_CONFIG = """
            {
              "mcpServers": {
                "github": { "type": "http", "url": "https://api.githubcopilot.com/mcp/", "headers": { "X": "1" }, "tools": ["get_me"] },
                "files": { "type": "local", "command": "npx", "args": ["-y", "server-files"], "env": { "ROOT": "C:/x" }, "tools": ["*"] }
              },
              "theirSetting": { "keep": true, "ratio": 0.0001 }
            }
            """;

    private void vsCodeIsInstalled() throws IOException {
        Files.createDirectories(appData.resolve("Code/User"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> copilotServers(String relative) throws IOException {
        Map<String, Object> config = (Map<String, Object>) Json.parse(read(relative));
        return (Map<String, Object>) config.get("mcpServers");
    }

    private static Map<String, Object> ours(String url) {
        return Map.of("type", "http", "url", url, "tools", List.of("*"));
    }

    @Test
    void vsCodeGetsPromptBackupInCopilotsOwnFileTooAndKeepsTheOldEntry() throws IOException {
        vsCodeIsInstalled();

        Integrations.Report first = integrations().install();

        assertThat(copilotServers(COPILOT_CONFIG))
                .isEqualTo(Map.of(Integrations.SERVER, ours("http://localhost:18080/mcp")));
        assertThat(read("AppData/Roaming/Code/User/mcp.json")).contains("\"prompt-backup\""); // older VS Code
        assertThat(first.added()).contains(Integrations.Item.COPILOT_MCP, Integrations.Item.VSCODE_MCP);
        assertThat(first.done()).contains("Copilot: prompt-backup added to ~/.copilot/mcp-config.json, for VS Code; "
                + "the Copilot CLI reads this file too, so it is connected as well");
        assertThat(first.todo()).isEmpty();

        String written = read(COPILOT_CONFIG);
        mcpGet = 0;
        mcpGetOutput = "prompt-backup:\n  Scope: User config (available in all your projects)\n  Type: http\n"
                + "  URL: http://localhost:18080/mcp\n";
        Integrations.Report second = integrations().install();
        assertThat(second.done()).noneMatch(d -> d.startsWith("Copilot"));
        assertThat(second.added()).isEmpty();
        assertThat(read(COPILOT_CONFIG)).isEqualTo(written);
        assertThat(home.resolve(COPILOT_CONFIG + ".bak")).doesNotExist(); // nothing was rewritten
    }

    @Test
    void theOtherServersAndSettingsOfCopilotsFileStay() throws IOException {
        vsCodeIsInstalled();
        write(COPILOT_CONFIG, THEIR_COPILOT_CONFIG);

        integrations().install();

        @SuppressWarnings("unchecked")
        Map<String, Object> before = (Map<String, Object>) Json.parse(THEIR_COPILOT_CONFIG);
        @SuppressWarnings("unchecked")
        Map<String, Object> after = (Map<String, Object>) Json.parse(read(COPILOT_CONFIG));
        Map<String, Object> servers = copilotServers(COPILOT_CONFIG);
        assertThat(servers.remove(Integrations.SERVER)).isEqualTo(ours("http://localhost:18080/mcp"));
        assertThat(servers).isEqualTo(before.get("mcpServers"));
        assertThat(after.get("theirSetting")).isEqualTo(before.get("theirSetting"));
        assertThat(after.keySet()).containsExactly("mcpServers", "theirSetting");
        assertThat(read(COPILOT_CONFIG + ".bak")).isEqualTo(THEIR_COPILOT_CONFIG);
    }

    @Test
    void anEntryOfCopilotsForThisPcIsRepointedAndKeepsItsOwnSettings() throws IOException {
        vsCodeIsInstalled();
        server = "http://localhost:18095";
        write(COPILOT_CONFIG, "{\"mcpServers\":{\"prompt-backup\":{\"type\":\"sse\",\"url\":\"http://127.0.0.1:18080/sse\","
                + "\"tools\":[\"backup_prompt\"],\"headers\":{\"X\":\"1\"}}}}");

        Integrations.Report report = integrations().install();

        assertThat(copilotServers(COPILOT_CONFIG)).isEqualTo(Map.of(Integrations.SERVER, Map.of("type", "http", "url",
                "http://localhost:18095/mcp", "tools", List.of("backup_prompt"), "headers", Map.of("X", "1"))));
        assertThat(report.done()).contains("Copilot: prompt-backup in ~/.copilot/mcp-config.json now points at "
                + "http://localhost:18095/mcp (VS Code and the Copilot CLI read this file)");
        assertThat(report.added()).doesNotContain(Integrations.Item.COPILOT_MCP); // it was there before
    }

    @Test
    void anEntryOfCopilotsThatStartsABridgeToThisPcBecomesAWebAddress() throws IOException {
        vsCodeIsInstalled();
        write(COPILOT_CONFIG, "{\"mcpServers\":{\"prompt-backup\":{\"type\":\"local\",\"command\":\"npx\",\"args\":"
                + "[\"-y\",\"mcp-remote\",\"http://localhost:18080/mcp\"],\"tools\":[\"*\"]}}}");

        integrations().install();

        assertThat(copilotServers(COPILOT_CONFIG))
                .isEqualTo(Map.of(Integrations.SERVER, ours("http://localhost:18080/mcp")));
    }

    @Test
    void anEntryOfCopilotsForAnotherComputerStays() throws IOException {
        vsCodeIsInstalled();
        for (String entry : List.of("{\"type\":\"http\",\"url\":\"http://192.168.1.43:31880/mcp\"}",
                "{\"type\":\"http\",\"url\":\"http://localhost:${PB_PORT}/mcp\"}",
                "{\"type\":\"local\",\"command\":\"docker\",\"args\":[\"exec\",\"-i\",\"pb\",\"mcp\"]}")) {
            String theirs = "{ \"mcpServers\": { \"prompt-backup\": " + entry + " } }";
            write(COPILOT_CONFIG, theirs);

            Integrations.Report report = integrations().install();

            assertThat(read(COPILOT_CONFIG)).as(entry).isEqualTo(theirs);
            assertThat(report.done()).as(entry).anyMatch(d -> d.startsWith("Copilot: prompt-backup kept as it is: it "));
            assertThat(report.added()).as(entry).doesNotContain(Integrations.Item.COPILOT_MCP);

            integrations().remove(); // nor does removing take it: it is not ours
            assertThat(read(COPILOT_CONFIG)).as(entry).isEqualTo(theirs);
        }
    }

    @Test
    void aCopilotFileTheSetupCantReadIsLeftAsItIsAndSaysWhatToAddByHand() throws IOException {
        vsCodeIsInstalled();
        Path file = home.resolve(COPILOT_CONFIG);
        Files.createDirectories(file.getParent());
        Map<String, byte[]> unreadable = new LinkedHashMap<>();
        unreadable.put("comments", "{\n  // mine\n  \"mcpServers\": {},\n}\n".getBytes(StandardCharsets.UTF_8));
        unreadable.put("broken", "{\"mcpServers\": {\"x\": {\"headers\": {\"Authorization\": s3cretvalue".getBytes(StandardCharsets.UTF_8));
        unreadable.put("a list", "[1, 2]".getBytes(StandardCharsets.UTF_8));
        unreadable.put("servers are a list", "{\"mcpServers\": [\"x\"]}".getBytes(StandardCharsets.UTF_8));
        unreadable.put("our entry is text", "{\"mcpServers\": {\"prompt-backup\": \"x\"}}".getBytes(StandardCharsets.UTF_8));
        unreadable.put("UTF-16, as Windows PowerShell writes it", "{\"mcpServers\": {}}".getBytes(StandardCharsets.UTF_16));

        for (var theirs : unreadable.entrySet()) {
            Files.write(file, theirs.getValue());

            Integrations.Report report = integrations().install();

            assertThat(Files.readAllBytes(file)).as(theirs.getKey()).isEqualTo(theirs.getValue());
            assertThat(report.todo()).as(theirs.getKey()).singleElement().asString()
                    .startsWith("Copilot: add \"prompt-backup\": {\"type\": \"http\", \"url\": \"http://localhost:18080/mcp\", "
                            + "\"tools\": [\"*\"]} to \"mcpServers\" in " + file + " by hand (")
                    .doesNotContain("s3cretvalue"); // the file can hold keys: none of it goes into the setup's log
            assertThat(report.added()).as(theirs.getKey()).doesNotContain(Integrations.Item.COPILOT_MCP);
            assertThat(report.tools()).contains("VS Code");
        }
    }

    @Test
    void aCopilotFileThatCantBeOpenedOrWrittenDoesNotStopTheSetup() throws IOException {
        vsCodeIsInstalled();
        Files.createDirectories(home.resolve(COPILOT_CONFIG)); // a folder where the file should be: it can't be read
        Files.createDirectories(localAppData.resolve("github-copilot/intellij"));

        Integrations.Report report = integrations().install();

        assertThat(report.todo()).singleElement().asString().startsWith("Copilot: add \"prompt-backup\"")
                .contains("by hand (it couldn't be read");
        assertThat(read("AppData/Local/github-copilot/intellij/mcp.json")).contains("prompt-backup"); // the rest is done

        copilotHome = home.resolve("not-a-folder"); // COPILOT_HOME names a file: nothing can be written in it
        write("not-a-folder", "x");
        Files.delete(home.resolve(COPILOT_CONFIG));
        Integrations.Report second = integrations().install();

        assertThat(second.todo()).anyMatch(t -> t.startsWith("Copilot: add \"prompt-backup\"") && t.contains("by hand ("));
        assertThat(read("not-a-folder")).isEqualTo("x");
    }

    @Test
    void withoutVsCodeCopilotsFileIsNotTouched() throws IOException {
        String theirs = "{\"mcpServers\":{\"prompt-backup\":{\"type\":\"http\",\"url\":\"http://localhost:1/mcp\"}}}";
        write(COPILOT_CONFIG, theirs);

        integrations().install();

        assertThat(read(COPILOT_CONFIG)).isEqualTo(theirs);
    }

    @Test
    void copilotHomeSaysWhereCopilotsFileAndItsInstructionsAre() throws IOException {
        vsCodeIsInstalled();
        copilotHome = home.resolve("work/copilot");

        Integrations.Report report = integrations().install();

        assertThat(copilotServers("work/copilot/mcp-config.json"))
                .isEqualTo(Map.of(Integrations.SERVER, ours("http://localhost:18080/mcp")));
        assertThat(home.resolve(COPILOT_CONFIG)).doesNotExist(); // Copilot would not read it
        assertThat(report.done()).anyMatch(d -> d.startsWith("Copilot: prompt-backup added to "
                + home.resolve("work/copilot/mcp-config.json")));
        // the Copilot CLI reads its instructions from that folder, VS Code from ~/.copilot
        assertThat(read("work/copilot/copilot-instructions.md")).contains(Integrations.copilotInstructions().strip());
        assertThat(read(".copilot/copilot-instructions.md")).contains(Integrations.copilotInstructions().strip());

        Integrations.Report removed = integrations().remove();

        assertThat(copilotServers("work/copilot/mcp-config.json")).isEmpty();
        assertThat(home.resolve("work/copilot/copilot-instructions.md")).doesNotExist();
        assertThat(home.resolve(".copilot/copilot-instructions.md")).doesNotExist();
        assertThat(removed.done()).containsOnlyOnce("VS Code: backup instructions removed");
    }

    @Test
    void removeTakesOnlyOurEntryOutOfCopilotsFile() throws IOException {
        vsCodeIsInstalled();
        write(COPILOT_CONFIG, THEIR_COPILOT_CONFIG);
        integrations().install();

        Integrations.Report removed = integrations().remove(EnumSet.of(Integrations.Item.COPILOT_MCP));

        assertThat(removed.done()).containsExactly("Copilot: prompt-backup removed from ~/.copilot/mcp-config.json");
        assertThat(Json.parse(read(COPILOT_CONFIG))).isEqualTo(Json.parse(THEIR_COPILOT_CONFIG));
    }

    @Test
    void removingFromACopilotFileThatCantBeReadSaysWhatToTakeOutByHand() throws IOException {
        String jsonc = "{\n  // mine\n  \"mcpServers\": {\"prompt-backup\": {\"url\": \"http://localhost:18080/mcp\"}}\n}\n";
        write(COPILOT_CONFIG, jsonc);

        Integrations.Report removed = integrations().remove(EnumSet.of(Integrations.Item.COPILOT_MCP));

        assertThat(read(COPILOT_CONFIG)).isEqualTo(jsonc);
        assertThat(removed.todo()).singleElement().asString().startsWith(
                "Copilot: take \"prompt-backup\" out of \"mcpServers\" in " + home.resolve(COPILOT_CONFIG) + " by hand (");

        write(COPILOT_CONFIG, "{\n  // nothing of ours\n}\n");
        assertThat(integrations().remove(EnumSet.of(Integrations.Item.COPILOT_MCP)).todo()).isEmpty();
    }

    // ------------------------------------------------------------------------------------------------ Claude Desktop

    private static final String STORE_CONFIG = "AppData/Local/Claude-Data/claude_pzs8sxrjxfjjc/claude_desktop_config.json";
    private static final String CLASSIC_CONFIG = "AppData/Roaming/Claude/claude_desktop_config.json";

    @SuppressWarnings("unchecked")
    private Map<String, Object> desktopServer(String relative) throws IOException {
        Map<String, Object> config = (Map<String, Object>) Json.parse(read(relative));
        return (Map<String, Object>) ((Map<String, Object>) config.get("mcpServers")).get(Integrations.SERVER);
    }

    @Test
    void claudeDesktopStartsTheBridgeWhereverItKeepsItsSettings() throws IOException {
        write(STORE_CONFIG, """
                {
                  "coworkUserFilesPath": "C:\\\\Users\\\\me\\\\Claude",
                  "preferences": { "sidebarMode": "chat" },
                  "mcpServers": { "other": { "command": "other.exe" } }
                }""");
        Files.createDirectories(home.resolve("AppData/Roaming/Claude")); // the classic installer's folder, no settings yet

        Integrations.Report first = integrations().install();

        assertThat(first.tools()).contains("Claude Desktop");
        assertThat(first.added()).contains(Integrations.Item.CLAUDE_DESKTOP_MCP);
        assertThat(first.done()).contains("Claude Desktop: prompt-backup added to claude_desktop_config.json");
        for (String config : List.of(STORE_CONFIG, CLASSIC_CONFIG)) {
            assertThat(desktopServer(config)).isEqualTo(Map.of("command", "C:\\PB\\jre\\bin\\java.exe",
                    "args", List.of("-jar", "C:\\PB\\prompt-store.war", "mcp-stdio", "--server", "http://localhost:18080")));
        }
        assertThat(read(STORE_CONFIG)).contains("\"coworkUserFilesPath\"").contains("\"sidebarMode\": \"chat\"")
                .contains("\"other\"");
        assertThat(home.resolve(STORE_CONFIG + ".bak")).exists();

        Integrations.Report again = integrations().install();
        assertThat(again.done()).noneMatch(d -> d.startsWith("Claude Desktop"));
    }

    @Test
    void anUpdateKeepsAClaudeCodeConnectionToAnotherComputer() throws IOException {
        mcpGet = 0;
        mcpGetOutput = "prompt-backup:\n  Scope: User config (available in all your projects)\n  Type: http\n"
                + "  URL: http://192.168.1.43:31880/mcp\n";
        write(".claude/settings.json", "{}");

        Integrations.Report report = integrations().install();

        assertThat(calls).containsExactly("claude mcp get prompt-backup");
        assertThat(report.done()).contains("Claude Code: prompt-backup kept as it is: it reaches "
                + "http://192.168.1.43:31880/mcp, another computer");
        assertThat(report.added()).doesNotContain(Integrations.Item.CLAUDE_MCP);
    }

    @Test
    void anUpdateKeepsToolSettingsThatReachAnotherComputer() throws IOException {
        mcpGet = null; // no CLI: Claude Code's own servers are in ~/.claude.json
        String vscode = "{\"servers\":{\"prompt-backup\":{\"type\":\"http\",\"url\":\"http://192.168.1.43:31880/mcp\"}}}";
        String intellij = "{\"servers\":{\"prompt-backup\":{\"url\":\"https://pb.example.com/mcp\"}}}";
        String claudeJson = "{\"mcpServers\":{\"prompt-backup\":{\"type\":\"http\",\"url\":\"http://pb-server:18080/mcp\"}}}";
        write("AppData/Roaming/Code/User/mcp.json", vscode);
        write("AppData/Local/github-copilot/intellij/mcp.json", intellij);
        write(".claude.json", claudeJson);

        Integrations.Report report = integrations().install();

        assertThat(read("AppData/Roaming/Code/User/mcp.json")).isEqualTo(vscode);
        assertThat(read("AppData/Local/github-copilot/intellij/mcp.json")).isEqualTo(intellij);
        assertThat(read(".claude.json")).isEqualTo(claudeJson);
        assertThat(report.done()).anyMatch(d -> d.startsWith("VS Code: prompt-backup kept as it is") && d.contains("192.168.1.43"))
                .anyMatch(d -> d.contains("kept as it is") && d.contains("pb.example.com"))
                .anyMatch(d -> d.startsWith("Claude Code: prompt-backup kept as it is") && d.contains("pb-server"));
    }

    @Test
    void anUpdateKeepsAClaudeDesktopEntryThatReachesAnotherComputer() throws IOException {
        String kubectl = """
                { "mcpServers": { "prompt-backup": { "command": "C:/Program Files/Docker/kubectl.exe", "args": ["--context", "home", "exec", "-i", "deploy/promptbackup", "--", "java", "-jar", "/app/prompt-store.war", "mcp-stdio"] } } }""";
        String remoteBridge = """
                { "mcpServers": { "prompt-backup": { "command": "C:/PB/jre/bin/java.exe", "args": ["-jar", "C:/PB/prompt-store.war", "mcp-stdio", "--server", "http://192.168.1.43:31880"] } } }""";
        String store = "AppData/Local/Packages/Claude_pzs8sxrjxfjjc/LocalCache/Roaming/Claude/";
        write(CLASSIC_CONFIG, kubectl);
        write(store + "claude_desktop_config.json", remoteBridge);

        Integrations.Report report = integrations().install();

        assertThat(read(CLASSIC_CONFIG)).isEqualTo(kubectl);
        assertThat(read(store + "claude_desktop_config.json")).isEqualTo(remoteBridge);
        assertThat(report.done()).anyMatch(d -> d.startsWith("Claude Desktop: prompt-backup kept as it is") && d.contains("kubectl.exe"))
                .anyMatch(d -> d.startsWith("Claude Desktop: prompt-backup kept as it is") && d.contains("192.168.1.43"));
        assertThat(report.added()).doesNotContain(Integrations.Item.CLAUDE_DESKTOP_MCP);
    }

    @Test
    void anOldClaudeDesktopEntryIsReplacedWhole() throws IOException {
        write(CLASSIC_CONFIG, """
                { "mcpServers": { "prompt-backup": { "command": "npx", "args": ["-y", "mcp-remote", "http://localhost:18080/mcp"], "env": {"X": "1"} } } }""");
        server = "http://localhost:18090";

        Integrations.Report report = integrations().install();

        assertThat(desktopServer(CLASSIC_CONFIG)).isEqualTo(Map.of("command", "C:\\PB\\jre\\bin\\java.exe",
                "args", List.of("-jar", "C:\\PB\\prompt-store.war", "mcp-stdio", "--server", "http://localhost:18090")));
        assertThat(report.done()).contains("Claude Desktop: prompt-backup now starts PromptBackup's own bridge to http://localhost:18090");
        assertThat(report.added()).doesNotContain(Integrations.Item.CLAUDE_DESKTOP_MCP); // it was there before
    }

    @Test
    void theStoreAppsOlderSettingsFolderCountsOnlyWhenItHasSettings() throws IOException {
        String older = "AppData/Local/Packages/Claude_pzs8sxrjxfjjc/LocalCache/Roaming/Claude/";
        write(older + ".user-data-left.claude_pzs8sxrjxfjjc", "");

        assertThat(integrations().install().tools()).doesNotContain("Claude Desktop");
        assertThat(home.resolve(older + "claude_desktop_config.json")).doesNotExist();

        write(older + "claude_desktop_config.json", "{}");
        assertThat(integrations().install().tools()).contains("Claude Desktop");
        assertThat(desktopServer(older + "claude_desktop_config.json")).containsKey("command");
    }

    @Test
    void withoutTheBridgeCommandClaudeDesktopIsLeftForDoingByHand() throws IOException {
        write(STORE_CONFIG, "{}");
        bridge = null;

        Integrations.Report report = integrations().install();

        assertThat(report.todo()).anyMatch(t -> t.startsWith("Claude Desktop:") && t.contains("mcp-stdio"));
        assertThat(read(STORE_CONFIG)).isEqualTo("{}");
    }

    @Test
    void removeTakesPromptBackupOutOfClaudeDesktopOnly() throws IOException {
        write(STORE_CONFIG, "{ \"preferences\": {}, \"mcpServers\": { \"other\": { \"command\": \"other.exe\" } } }");
        integrations().install();

        Integrations.Report removed = integrations().remove(java.util.Set.of(Integrations.Item.CLAUDE_DESKTOP_MCP));

        assertThat(removed.done()).contains("Claude Desktop: prompt-backup removed from claude_desktop_config.json");
        assertThat(read(STORE_CONFIG)).contains("\"other\"").doesNotContain(Integrations.SERVER).contains("\"preferences\"");
    }

    @Test
    void jsonIsWrittenLikeNodesJsonStringify() {
        Object value = Json.parse("{\"a\":[],\"b\":{},\"c\":[1,\"x\\\"y\"],\"d\":null,\"e\":true,\"f\":1.50,\"g\":\"ü\"}");
        assertThat(Json.write(value)).isEqualTo("""
                {
                  "a": [],
                  "b": {},
                  "c": [
                    1,
                    "x\\"y"
                  ],
                  "d": null,
                  "e": true,
                  "f": 1.50,
                  "g": "ü"
                }
                """);
    }

    @Test
    void copilotIsToldItsSourceAndAnUpdateRewritesOnlyOurSectionOfItsInstructions() throws IOException {
        // the user's own Copilot instructions around the section an older PromptBackup wrote, which asked for no source
        String mine = "# My Copilot rules\n\nAnswer in British English.\n\n";
        String theirsAfter = "\n\n- Never commit secrets.\n";
        write("AppData/Roaming/Code/User/mcp.json", "{\"servers\": {}}");
        write(".copilot/copilot-instructions.md", mine + Integrations.MARK + "\n# Prompt Backup (MCP server `prompt-backup`)"
                + "\n\nCall `backup_prompt` with `workspace`, `prompt`, `response` and `model`.\n" + Integrations.MARK
                + theirsAfter);

        integrations().install();

        String file = read(".copilot/copilot-instructions.md");
        assertThat(file).startsWith(mine + Integrations.MARK + "\n").endsWith(Integrations.MARK + theirsAfter)
                .doesNotContain("`response` and `model`.").contains(Integrations.copilotInstructions().strip());
        assertThat(file.split(java.util.regex.Pattern.quote(Integrations.MARK), -1)).hasSize(3); // still one section
        // so that the Copilot import knows its own chats from other tools' (ChatService.COPILOT)
        assertThat(Integrations.copilotInstructions()).contains("- `source`: `copilot-mcp`");
        assertThat("copilot-mcp").startsWith(com.kvn.promptstore.chatimport.ChatService.COPILOT.tools());
        assertThat(Files.readString(Path.of("integrations/copilot/.github/copilot-instructions.md")))
                .contains("- `source`: `copilot-mcp`");
        // the generic template is for Cursor, Gemini and AGENTS.md as well: it never says it is Copilot
        try (var in = Integrations.class.getResourceAsStream("/integrations/mcp/copilot-instructions-template.md")) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).doesNotContain("copilot-mcp");
        }
    }

    @Test
    void theCopilotInstructionsPeopleCopyByHandSayWhatTheSetupWrites() throws IOException {
        // integrations/copilot/.github/copilot-instructions.md: the same as the setup writes for Copilot, but its heading
        assertThat(body(Files.readString(Path.of("integrations/copilot/.github/copilot-instructions.md"))))
                .isEqualTo(body(Integrations.copilotInstructions()));
    }

    /** Instructions without their heading (the first line), whatever their line ends. */
    private static String body(String instructions) {
        String text = instructions.replace("\r\n", "\n");
        return text.substring(text.indexOf('\n') + 1).strip();
    }

    @Test
    void theSourceClaudeCodeIsToldToSaveWithIsOneItsImportPairsWith() {
        // the Claude Code import takes only Claude Code's own chats for its exchanges: those whose source starts so
        assertThat(Integrations.claudeInstructions()).contains("`claude-code-mcp`");
        assertThat("claude-code-mcp").startsWith(com.kvn.promptstore.chatimport.ChatService.CLAUDE_CODE.tools());
    }
}
