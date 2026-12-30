package com.kvn.promptstore.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.actuate.info.Info;

/** The page names "PromptBackup - Connect AI tools" only where the Windows setup installed it. */
class WindowsSetupInfoTest {

    @Test
    void saysSoOnlyBesideTheScriptTheSetupInstalls(@TempDir Path folder) throws IOException {
        assertThat(told(folder)).isEqualTo(false);
        Files.createDirectories(folder.resolve("scripts"));
        Files.writeString(folder.resolve("scripts").resolve("connect-ai-tools.ps1"), "# the Start menu item's script");
        assertThat(told(folder)).isEqualTo(true);
    }

    @Test
    void theSetupStillShipsThatScript() {
        // build.ps1 copies installer/scripts beside the app: renaming the script would silently end the note
        assertThat(Path.of("installer", "scripts", "connect-ai-tools.ps1")).exists();
    }

    private static Object told(Path appFolder) {
        var info = new Info.Builder();
        new WindowsSetupInfo(appFolder).contribute(info);
        return info.build().getDetails().get("windowsSetup");
    }
}
