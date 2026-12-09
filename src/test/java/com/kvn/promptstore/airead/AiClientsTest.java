package com.kvn.promptstore.airead;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** The AI tool's name, from how it calls itself when it connects (its User-Agent). */
class AiClientsTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "claude-cli/2.1.331 (external, cli)|Claude Code",
            "claude-code/2.1.331|Claude Code",
            "Claude Code/2.1|Claude Code",
            "claude-ai/0.1.0 (PromptBackup stdio bridge)|Claude Desktop",
            "Claude-Desktop/1.0|Claude Desktop",
            "GitHub-Copilot/1.380.0|GitHub Copilot",
            "copilot-cli/0.0.354|GitHub Copilot",
            "Visual Studio Code/1.107.0|VS Code",
            "vscode/1.107.0|VS Code",
            "Cursor/2.1.7|Cursor",
            "windsurf/1.12|Windsurf",
            "codex_cli_rs/0.63.0 (Windows 10.0.26200; x86_64)|Codex",
            "GeminiCLI/0.18.0|Gemini CLI",
            "gemini-cli-mcp-client/0.18|Gemini CLI",
            "JetBrains-AI-Assistant/253|JetBrains",
            "IntelliJ IDEA/2026.2|JetBrains",
            "Zed/0.212.4|Zed",
            "Cline/3.38|Cline",
            "LM Studio/0.3.31|LM Studio",
            "ChatGPT/1.2025.330|ChatGPT",
            "Claude/0.14 (PromptBackup stdio bridge)|Claude",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Code/1.107.0 "
                    + "Chrome/138.0.7204.251 Electron/37.7.0 Safari/537.36|VS Code",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Cursor/2.1.7 "
                    + "Chrome/138.0.7204.251 Electron/37.7.0 Safari/537.36|Cursor",
    })
    void knowsTheToolsPeopleConnect(String userAgent, String name) {
        assertThat(AiClients.name(userAgent)).isEqualTo(name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"node", "Java-http-client/21.0.11", "python-httpx/0.28.1", "curl/8.11.1", "undici",
            "PromptBackup stdio bridge", "Mozilla/5.0"})
    void aGenericProgramIsNotAToolName(String userAgent) {
        assertThat(AiClients.name(userAgent)).isNull();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void noUserAgentNoName(String userAgent) {
        assertThat(AiClients.name(userAgent)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"zedboard-client/1", "decline/2.0", "precursor/1", "codexpert/1"})
    void aNameInsideAnotherWordIsNotThatTool(String userAgent) {
        assertThat(AiClients.name(userAgent)).isNull();
    }
}
