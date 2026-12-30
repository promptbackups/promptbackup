package com.kvn.promptstore.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.abort;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Connect AI tools adds a Claude Code SessionEnd hook that hands every session to PromptBackup before Claude Code
 * deletes it (PBACKUP-10): once, beside the person's own hooks, and removed again on its own (in a sandbox home).
 */
class SessionHookIntegrationsTest {

    private static final String COMMAND = "powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass "
            + "-WindowStyle Hidden -File \"C:/Program Files/PromptBackup/scripts/keep-claude-code-sessions.ps1\" "
            + "-Server http://localhost:18080";
    private static final String OTHERS = """
            {
              "hooks": {
                "SessionEnd": [ { "matcher": "clear", "hooks": [ { "type": "command", "command": "echo bye" } ] } ],
                "Stop": [ { "hooks": [ { "type": "command", "command": "echo stop" } ] } ]
              },
              "model": "opus"
            }""";

    @TempDir
    Path home;

    private String server = "http://localhost:18080";
    private List<String> bridge = installedAt("C:\\Program Files\\PromptBackup");

    private static List<String> installedAt(String dir) {
        return List.of(dir + "\\jre\\bin\\java.exe", "-jar", dir + "\\prompt-store.war", "mcp-stdio");
    }

    private Integrations integrations() {
        return new Integrations(home, home.resolve("AppData/Roaming"), home.resolve("AppData/Local"),
                home.resolve(".copilot"), home.resolve(".codex"), home.resolve(".gemini"), server, false, false, bridge,
                command -> new Integrations.Commands.Result(9009, ""));
    }

    private void settings(String content) throws IOException {
        Files.createDirectories(home.resolve(".claude"));
        Files.writeString(home.resolve(".claude/settings.json"), content, StandardCharsets.UTF_8);
    }

    private String settingsText() throws IOException {
        return Files.readString(home.resolve(".claude/settings.json"), StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> hooks() throws IOException {
        return (Map<String, Object>) ((Map<String, Object>) Json.parse(settingsText())).get("hooks");
    }

    @SuppressWarnings("unchecked")
    private List<Object> sessionEnd() throws IOException {
        return (List<Object>) hooks().get("SessionEnd");
    }

    /** PromptBackup's hook, in a group of its own, with time to start PowerShell on a busy PC. */
    private static Map<String, Object> ours(String command) {
        return Map.of("hooks", List.of(Map.of("type", "command", "command", command, "timeout", 10)));
    }

    @Test
    void addsTheHookOnceBesideThePersonsOwnHooks() throws IOException {
        settings(OTHERS);

        Integrations.Report first = integrations().install();

        assertThat(first.added()).contains(Integrations.Item.CLAUDE_SESSION_HOOK);
        assertThat(first.done()).anyMatch(d -> d.equals("Claude Code: every session is now kept when it ends "
                + "(SessionEnd hook in ~/.claude/settings.json)"));
        assertThat(first.sessionHook()).isEqualTo("C:\\Program Files\\PromptBackup\\scripts\\keep-claude-code-sessions.ps1");
        assertThat(sessionEnd()).containsExactly(
                Map.of("matcher", "clear", "hooks", List.of(Map.of("type", "command", "command", "echo bye"))),
                ours(COMMAND));
        assertThat(hooks().get("Stop")).isEqualTo(List.of(Map.of("hooks", List.of(Map.of("type", "command",
                "command", "echo stop")))));
        String once = settingsText();

        Integrations.Report again = integrations().install();

        assertThat(settingsText()).isEqualTo(once);
        assertThat(again.added()).doesNotContain(Integrations.Item.CLAUDE_SESSION_HOOK);
        assertThat(again.done()).noneMatch(d -> d.contains("session"));
        assertThat(again.sessionHook()).as("still in place: the hand-over of the sessions on this PC runs again")
                .isEqualTo(first.sessionHook());
    }

    @Test
    void anInstallationInAnotherFolderOrOnAnotherPortUpdatesTheHookInPlace() throws IOException {
        settings(OTHERS);
        integrations().install();
        bridge = installedAt("D:\\Apps\\PromptBackup");
        server = "http://localhost:18093/";

        Integrations.Report moved = integrations().install();

        assertThat(sessionEnd()).hasSize(2).last().isEqualTo(ours(COMMAND
                .replace("C:/Program Files/PromptBackup", "D:/Apps/PromptBackup").replace("18080", "18093")));
        assertThat(moved.added()).doesNotContain(Integrations.Item.CLAUDE_SESSION_HOOK);
        assertThat(moved.done()).contains("Claude Code: the session hook now hands sessions to http://localhost:18093");
    }

    @Test
    void turningOffOrUninstallingRemovesOnlyPromptBackupsHook() throws IOException {
        settings(OTHERS);
        integrations().install();

        Integrations.Report off = integrations().remove(EnumSet.of(Integrations.Item.CLAUDE_SESSION_HOOK));

        assertThat(off.done()).contains("Claude Code: sessions are no longer kept automatically (hook removed)");
        assertThat(settingsText()).doesNotContain("keep-claude-code-sessions").contains("echo bye").contains("echo stop")
                .contains(Integrations.PERMISSION);
        assertThat(sessionEnd()).hasSize(1);

        settings("{\"hooks\": {\"SessionEnd\": [" + Json.write(ours(COMMAND)) + "]}, \"model\": \"opus\"}");
        integrations().remove();

        assertThat(settingsText()).doesNotContain("hooks").contains("\"model\": \"opus\"");
    }

    @Test
    void aGroupSharedWithAnotherHookKeepsTheOther() throws IOException {
        settings("{\"hooks\": {\"SessionEnd\": [{\"hooks\": [{\"type\": \"command\", \"command\": \"echo mine\"}, "
                + "{\"type\": \"command\", \"command\": " + Json.write(COMMAND) + "}]}]}}");

        Integrations.Report again = integrations().install();
        assertThat(again.added()).doesNotContain(Integrations.Item.CLAUDE_SESSION_HOOK);
        assertThat(sessionEnd()).hasSize(1);

        integrations().remove(EnumSet.of(Integrations.Item.CLAUDE_SESSION_HOOK));

        assertThat(sessionEnd()).containsExactly(Map.of("hooks", List.of(Map.of("type", "command",
                "command", "echo mine"))));
    }

    @Test
    void noHookWithoutAnInstalledAppOnWindowsThatAnswersOnThisComputer() throws IOException {
        settings("{}");
        bridge = null; // run from a build: no installed script to point at
        assertThat(integrations().install().sessionHook()).isNull();
        bridge = List.of("/opt/pb/jre/bin/java", "-jar", "/opt/pb/prompt-store.war", "mcp-stdio"); // not Windows
        assertThat(integrations().install().sessionHook()).isNull();
        bridge = installedAt("C:\\PB");
        server = "http://192.168.1.43:18080"; // sessions go only to this computer
        Integrations.Report elsewhere = integrations().install();

        assertThat(elsewhere.sessionHook()).isNull();
        assertThat(elsewhere.added()).doesNotContain(Integrations.Item.CLAUDE_SESSION_HOOK);
        assertThat(settingsText()).doesNotContain("SessionEnd");
    }

    @Test
    void aSettingsFileWithCommentsIsLeftAloneAndTheHookIsAStepByHand() throws IOException {
        settings("{\n  // mine\n  \"model\": \"opus\"\n}");

        Integrations.Report report = integrations().install();

        assertThat(settingsText()).contains("// mine");
        assertThat(report.sessionHook()).isNull();
        assertThat(report.todo()).singleElement().asString().contains("SessionEnd hook").contains(COMMAND)
                .contains("by hand");
    }

    @Test
    void aHookThatCouldNotBeWrittenStartsNoKeeping() throws IOException {
        settings(OTHERS);
        Files.createDirectories(home.resolve(".claude/settings.json.bak/in the way")); // no copy can be put there

        Integrations.Report report = integrations().install();

        assertThat(report.sessionHook()).isNull();
        assertThat(report.added()).doesNotContain(Integrations.Item.CLAUDE_SESSION_HOOK);
        assertThat(report.todo()).anyMatch(t -> t.contains("SessionEnd hook") && t.contains("settings.json"));
    }

    @Test
    void aSettingsLinkThatLeadsNowhereStartsNoKeeping() throws IOException {
        Files.createDirectories(home.resolve(".claude"));
        try {
            Files.createSymbolicLink(home.resolve(".claude/settings.json"), home.resolve("dotfiles/gone"));
        } catch (IOException | UnsupportedOperationException e) {
            abort("This account can't make symbolic links: " + e.getMessage());
        }

        Integrations.Report report = integrations().install();

        assertThat(report.sessionHook()).isNull();
        assertThat(report.todo()).anyMatch(t -> t.contains("SessionEnd hook"));
    }
}
