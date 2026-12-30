package com.kvn.promptstore.web;

import com.kvn.promptstore.PromptStoreApplication;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.boot.system.ApplicationHome;
import org.springframework.stereotype.Component;

/**
 * Tells the page, as {@code windowsSetup} in {@code /actuator/info}, whether the Windows setup installed this
 * PromptBackup: only then is there a "PromptBackup - Connect AI tools" in the Start menu to point people to. The setup
 * puts that item's script beside the app; a container, a build from source and a war run by hand have none.
 */
@Component
class WindowsSetupInfo implements InfoContributor {

    private final boolean installed;

    @Autowired
    WindowsSetupInfo() {
        this(new ApplicationHome(PromptStoreApplication.class).getDir().toPath());
    }

    WindowsSetupInfo(Path appFolder) {
        installed = Files.isRegularFile(appFolder.resolve("scripts").resolve("connect-ai-tools.ps1"));
    }

    @Override
    public void contribute(Info.Builder builder) {
        builder.withDetail("windowsSetup", installed);
    }
}
