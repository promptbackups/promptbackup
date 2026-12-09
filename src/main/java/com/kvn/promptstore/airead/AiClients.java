package com.kvn.promptstore.airead;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The AI tool's name, from how it calls itself when it connects (the User-Agent of its requests; PromptBackup's
 * stdio bridge passes on the name Claude Desktop gives it). Its words are matched whole, so "zedboard" is not Zed.
 * A program that names only itself, such as Node's or Java's HTTP client, has no tool name: null.
 */
public final class AiClients {

    /** A tool's name and the runs of words that say it, the first rule that matches wins. */
    private record Rule(String name, List<List<String>> phrases) {
        boolean matches(List<String> words) {
            return phrases.stream().anyMatch(phrase -> Collections.indexOfSubList(words, phrase) >= 0);
        }
    }

    private static final List<Rule> RULES = List.of(
            rule("Claude Code", "claude code", "claude cli", "claudecode"),
            rule("Claude Desktop", "claude ai", "claude desktop"),
            rule("GitHub Copilot", "copilot"),
            // an Electron app names itself before "Chrome": VS Code is "Code"
            rule("VS Code", "visual studio code", "vscode", "vs code", "code chrome"),
            rule("Cursor", "cursor"),
            rule("Windsurf", "windsurf"),
            rule("Codex", "codex"),
            rule("Gemini CLI", "gemini", "geminicli"),
            rule("JetBrains", "jetbrains", "intellij", "pycharm", "webstorm"),
            rule("Zed", "zed"),
            rule("Cline", "cline"),
            rule("LM Studio", "lm studio", "lmstudio"),
            rule("ChatGPT", "chatgpt"),
            rule("Claude", "claude"));

    private AiClients() {
    }

    private static Rule rule(String name, String... phrases) {
        return new Rule(name, Arrays.stream(phrases).map(p -> List.of(p.split(" "))).toList());
    }

    /** The AI tool's name, or null when how it calls itself names no tool PromptBackup knows. */
    public static String name(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) {
            return null;
        }
        List<String> words = Arrays.stream(userAgent.toLowerCase(Locale.ROOT).split("[^a-z]+"))
                .filter(w -> !w.isEmpty()).toList();
        return RULES.stream().filter(r -> r.matches(words)).map(Rule::name).findFirst().orElse(null);
    }
}
