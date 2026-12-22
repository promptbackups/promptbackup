package com.kvn.promptstore.chatimport;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** A VS Code storage folder's workspace.json, read into the workspace its Copilot chats go to. */
class VsCodeFolderTest {

    @Test
    void aLocalFolderIsNamedAfterItsLastPartAndKeepsItsPath() {
        VsCodeFolder.Project p = VsCodeFolder.read(
                "{\"folder\":\"file:///c%3A/Users/someone/projects/promptbackup\"}");

        assertThat(p.name()).isEqualTo("promptbackup");
        assertThat(p.path()).isEqualTo("C:\\Users\\someone\\projects\\promptbackup");
        assertThat(p.agents()).isFalse();
    }

    @Test
    void percentEncodedPartsAreDecoded() {
        assertThat(VsCodeFolder.read("{\"folder\":\"file:///c%3A/work/my%20app%20%2B%20api\"}").name())
                .isEqualTo("my app + api");
        assertThat(VsCodeFolder.read("{\"folder\":\"file:///home/someone/%C3%BCber\"}").name()).isEqualTo("über");
        assertThat(VsCodeFolder.read("{\"folder\":\"file:///home/someone/shop\"}").path())
                .isEqualTo("/home/someone/shop");
        // a broken escape stays as it is
        assertThat(VsCodeFolder.read("{\"folder\":\"file:///work/100%25%zz\"}").name()).isEqualTo("100%%zz");
    }

    @Test
    void aWorkspaceFileIsNamedWithoutItsExtension() {
        VsCodeFolder.Project p = VsCodeFolder.read(
                "{\"workspace\":\"file:///c%3A/work/shop/Shop.code-workspace\"}");

        assertThat(p.name()).isEqualTo("Shop");
        assertThat(p.path()).isNull();
    }

    @Test
    void anUntitledWorkspaceAndTheAgentsWindowAreToldApart() {
        assertThat(VsCodeFolder.read("{\"workspace\":\"file:///c%3A/Users/someone/AppData/Roaming/Code/Workspaces/"
                + "1765400000000/workspace.json\"}").name()).isEqualTo(VsCodeFolder.UNTITLED);
        VsCodeFolder.Project agents = VsCodeFolder.read("{\"workspace\":\"file:///c%3A/Users/someone/AppData/Roaming/"
                + "Code/User/agent-sessions.code-workspace\"}");
        assertThat(agents.agents()).isTrue();
        assertThat(agents.name()).isNull();
    }

    @Test
    void aRemoteFolderIsNamedLikeALocalOneButHasNoPathHere() {
        VsCodeFolder.Project p = VsCodeFolder.read("{\"folder\":\"vscode-remote://wsl%2Bubuntu-24.04/home/someone/shop\"}");

        assertThat(p.name()).isEqualTo("shop");
        assertThat(p.path()).isNull();
    }

    @Test
    void theSameFolderIsTheSameProjectWhateverTheCaseOfALocalPath() {
        assertThat(VsCodeFolder.read("{\"folder\":\"file:///c%3A/Work/Shop\"}").identity())
                .isEqualTo(VsCodeFolder.read("{\"folder\":\"file:///C%3A/work/shop/\"}").identity());
        assertThat(VsCodeFolder.read("{\"folder\":\"file:///c%3A/work/shop\"}").identity())
                .isNotEqualTo(VsCodeFolder.read("{\"folder\":\"file:///d%3A/work/shop\"}").identity());
        assertThat(VsCodeFolder.read("{\"folder\":\"vscode-remote://wsl%2Bubuntu/home/me/Shop\"}").identity())
                .isNotEqualTo(VsCodeFolder.read("{\"folder\":\"vscode-remote://wsl%2Bubuntu/home/me/shop\"}").identity());
    }

    @Test
    void aDriveOrAnUnreadableFileNamesNoProject() {
        assertThat(VsCodeFolder.read("{\"folder\":\"file:///d%3A/\"}").name()).isNull();
        assertThat(VsCodeFolder.read("\uFEFF{\"folder\":\"file:///c%3A/work/shop\"}").name()).isEqualTo("shop");
        assertThat(VsCodeFolder.read("{\"folder\":")).isNull();
        assertThat(VsCodeFolder.read("{}")).isNull();
        assertThat(VsCodeFolder.read("{\"folder\":42}")).isNull();
        assertThat(VsCodeFolder.read("{\"folder\":\"not a uri\"}")).isNull();
        assertThat(VsCodeFolder.read("[]")).isNull();
        assertThat(VsCodeFolder.read(null)).isNull();
        assertThat(VsCodeFolder.read("{\"folder\":\"file:///work/" + "x".repeat(300) + "\"}").name()).isNull();
    }

    @Test
    void aWorkingDirectoryNamesTheChatsOfTheAgentsWindow() {
        assertThat(VsCodeFolder.nameOf("file:///c%3A/work/shop-api")).isEqualTo("shop-api");
        assertThat(VsCodeFolder.nameOf("C:\\work\\blog\\")).isEqualTo("blog");
        assertThat(VsCodeFolder.nameOf("/home/someone/notes")).isEqualTo("notes");
        assertThat(VsCodeFolder.nameOf("C:\\")).isNull();
        assertThat(VsCodeFolder.nameOf(" ")).isNull();
        assertThat(VsCodeFolder.nameOf(null)).isNull();
    }
}
