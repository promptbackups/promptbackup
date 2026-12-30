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
 * {@code setup integrations --remove --only CLAUDE_SESSION_HOOK}: what the session hook runs when keeping was turned
 * off in PromptBackup. It takes out the hook alone; the rest stays, and an uninstall still removes it.
 */
class SessionHookSetupCliTest {

    private static final String HOOK = "powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass "
            + "-WindowStyle Hidden -File \\\"C:/PB/scripts/keep-claude-code-sessions.ps1\\\" -Server http://localhost:18080";

    @TempDir
    Path home;

    private int run(ByteArrayOutputStream out, String... extra) {
        List<String> args = new ArrayList<>(List.of("setup", "integrations", "--home", home.toString(), "--no-claude-mcp"));
        args.addAll(List.of(extra));
        return SetupCli.run(args.toArray(String[]::new), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(out, true, StandardCharsets.UTF_8));
    }

    private Path record() {
        return home.resolve("AppData/Local/PromptBackup/integrations-added.txt");
    }

    @Test
    void turningKeepingOffRemovesTheHookAloneAndKeepsTheRestOfTheRecord() throws IOException {
        Files.createDirectories(home.resolve(".claude"));
        Files.writeString(home.resolve(".claude/settings.json"), "{\"permissions\": {\"allow\": [\"mcp__prompt-backup\"]}, "
                + "\"hooks\": {\"SessionEnd\": [{\"hooks\": [{\"type\": \"command\", \"command\": \"" + HOOK + "\"}]}, "
                + "{\"hooks\": [{\"type\": \"command\", \"command\": \"echo bye\"}]}]}}", StandardCharsets.UTF_8);
        Files.createDirectories(record().getParent());
        Files.write(record(), List.of("CLAUDE_PERMISSION", "CLAUDE_SESSION_HOOK"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        int code = run(out, "--remove", "--installer", "--only", "CLAUDE_SESSION_HOOK");

        assertThat(code).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8))
                .contains("done: Claude Code: sessions are no longer kept automatically (hook removed)");
        String settings = Files.readString(home.resolve(".claude/settings.json"), StandardCharsets.UTF_8);
        assertThat(settings).doesNotContain("keep-claude-code-sessions").contains("echo bye")
                .contains("mcp__prompt-backup");
        assertThat(Files.readAllLines(record())).containsExactly("CLAUDE_PERMISSION");
    }

    @Test
    void aHookThatCouldNotBeTakenOutIsSaidToTheHookAndStaysRecorded() throws IOException {
        // the hook reads exit code 0 as "taken out" and tells PromptBackup so; the uninstall goes by the record
        Files.createDirectories(home.resolve(".claude/settings.json.bak/in the way")); // no copy can be put there
        String settings = "{\"hooks\": {\"SessionEnd\": [{\"hooks\": [{\"type\": \"command\", \"command\": \"" + HOOK
                + "\"}]}]}}";
        Files.writeString(home.resolve(".claude/settings.json"), settings, StandardCharsets.UTF_8);
        Files.createDirectories(record().getParent());
        Files.write(record(), List.of("CLAUDE_PERMISSION", "CLAUDE_SESSION_HOOK"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        int code = run(out, "--remove", "--installer", "--only", "CLAUDE_SESSION_HOOK");

        assertThat(code).isEqualTo(1);
        assertThat(out.toString(StandardCharsets.UTF_8))
                .contains("to do: Claude Code: take PromptBackup's permission and hook out of ");
        assertThat(Files.readString(home.resolve(".claude/settings.json"), StandardCharsets.UTF_8)).isEqualTo(settings);
        assertThat(Files.readAllLines(record())).containsExactly("CLAUDE_PERMISSION", "CLAUDE_SESSION_HOOK");
    }

    @Test
    void onlyNamesWhatTheSetupCanRemove() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        assertThat(run(out, "--remove", "--only", "EVERYTHING")).isEqualTo(1);
        assertThat(run(new ByteArrayOutputStream(), "--only", "CLAUDE_SESSION_HOOK")).as("--only goes with --remove")
                .isEqualTo(1);
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("EVERYTHING");
    }
}
