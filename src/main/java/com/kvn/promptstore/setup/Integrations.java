package com.kvn.promptstore.setup;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Connects PromptBackup to the current user's AI tools, for every project: the {@code prompt-backup} MCP server plus
 * the instructions to back up every answer (and save notes on request).
 * <ul>
 * <li>Claude Code (CLI, VS Code and JetBrains plugins): MCP server for all projects ({@code claude mcp add --scope user},
 * or {@code ~/.claude.json} when the CLI is not on the PATH), instructions in {@code ~/.claude/CLAUDE.md}, tools
 * pre-approved in {@code ~/.claude/settings.json}; the Stop hook of early versions is removed. When the setup runs from
 * an installed app on Windows, a SessionEnd hook there hands every session to PromptBackup ({@link #KEEP_SCRIPT}).</li>
 * <li>GitHub Copilot in VS Code: Copilot's own {@code ~/.copilot/mcp-config.json} (the Copilot CLI reads it too) and
 * VS Code's {@code %APPDATA%/Code/User/mcp.json}, which older VS Code reads, + {@code ~/.copilot/copilot-instructions.md}.
 * {@code COPILOT_HOME} moves Copilot's folder (docs/adr/0007-copilot-own-mcp-file.md).</li>
 * <li>GitHub Copilot in IntelliJ: {@code %LOCALAPPDATA%/github-copilot/intellij/mcp.json} +
 * {@code global-copilot-instructions.md}.</li>
 * <li>Claude Desktop: {@code mcpServers.prompt-backup} in {@code claude_desktop_config.json}, which starts the app's
 * own stdio bridge ({@link StdioBridge}; Claude Desktop only starts programs). The file lives in
 * {@code %APPDATA%/Claude} (classic installer), {@code %LOCALAPPDATA%/Claude-Data/<package>} (Microsoft Store app) or,
 * for older Store versions, {@code %LOCALAPPDATA%/Packages/Claude_<id>/LocalCache/Roaming/Claude}. Its instructions
 * live in the Claude account, so the setup can't write them: the MCP server's own instructions ask for the backups.</li>
 * <li>Codex CLI (its IDE extension and app read the same files): {@code [mcp_servers.prompt-backup]} in
 * {@code ~/.codex/config.toml} ({@link CodexConfig}) + {@code ~/.codex/AGENTS.md}. {@code CODEX_HOME} moves the
 * folder.</li>
 * <li>Gemini CLI: {@code mcpServers.prompt-backup} in {@code ~/.gemini/settings.json} + {@code ~/.gemini/GEMINI.md}.
 * {@code GEMINI_CLI_HOME} moves the folder (docs/adr/0015-codex-and-gemini-settings.md).</li>
 * </ul>
 * Only tools that look installed are touched (unless {@code all}). Idempotent; every changed file is first copied to
 * {@code *.bak}; a settings file with comments is never rewritten (the step is reported for doing by hand).
 * {@link #remove()} undoes it; {@link #remove(Set)} undoes only some {@link Item}s (what an install reported as
 * {@link Report#added()}).
 */
final class Integrations {

    /** What the setup can add, each removable on its own. */
    enum Item {
        CLAUDE_PERMISSION, CLAUDE_INSTRUCTIONS, CLAUDE_MCP, VSCODE_MCP, VSCODE_INSTRUCTIONS, INTELLIJ_MCP,
        INTELLIJ_INSTRUCTIONS, CLAUDE_DESKTOP_MCP, CLAUDE_SESSION_HOOK, COPILOT_MCP, CODEX_MCP, CODEX_INSTRUCTIONS,
        GEMINI_MCP, GEMINI_INSTRUCTIONS, GEMINI_SETTINGS_FILE
    }

    static final String DESKTOP_CONFIG = "claude_desktop_config.json";
    /** Copilot's own list of MCP servers, in its folder: the new Copilot in VS Code and the Copilot CLI read it. */
    static final String COPILOT_CONFIG = "mcp-config.json";
    private static final String COPILOT_INSTRUCTIONS = "copilot-instructions.md";
    static final String CODEX_CONFIG = "config.toml";
    /** Codex's instructions; Gemini CLI can be set to read a file of this name too. */
    private static final String AGENTS_FILE = "AGENTS.md";
    /** When it has text, Codex reads it instead of AGENTS.md. */
    private static final String CODEX_OVERRIDE_FILE = "AGENTS.override.md";
    static final String GEMINI_SETTINGS = "settings.json";
    private static final String GEMINI_CONTEXT_FILE = "GEMINI.md";
    /** A text file's name, never a path: what Gemini CLI's settings may name for its instructions. */
    private static final Pattern FILE_NAME = Pattern.compile("[\\w][\\w .-]{0,99}\\.(?i:md|markdown|txt)");
    /**
     * Claude Code's SessionEnd hook, in the installed app's scripts folder: it hands every session to PromptBackup
     * before Claude Code deletes it (installer/scripts/keep-claude-code-sessions.ps1).
     */
    static final String KEEP_SCRIPT = "keep-claude-code-sessions.ps1";
    /** Seconds Claude Code waits for the session hook at most (it starts the hand-over hidden and returns). */
    static final int HOOK_TIMEOUT = 10;

    static final String MARK = "<!-- prompt-backup -->";
    static final String SERVER = "prompt-backup";
    static final String PERMISSION = "mcp__prompt-backup";
    private static final String LEADS_NOWHERE = "it is a link to a file that isn't there";
    /** The marker at the end of a line, with that line's break. */
    private static final Pattern MARK_END = Pattern.compile(Pattern.quote(MARK) + "[ \\t]*(?:\\r\\n|\\r|\\n|\\z)");
    /** The heading that every section the setup has written starts with. */
    private static final Pattern SECTION_HEADING = Pattern.compile("#{1,6}[ \\t]+Prompt Backup"
            + "(?:[ \\t]+\\(MCP server `prompt-backup`\\))?[ \\t]*(?=[\\r\\n]|\\z)");
    private static final String UNCLEAR_MARKS = "its " + MARK
            + " lines don't clearly mark the section the setup writes, so it was not changed";
    /** "claude mcp get" also reports a project's .mcp.json or a local entry; only the user-scope one serves every project. */
    private static final Pattern USER_SCOPE = Pattern.compile("(?im)^\\s*Scope:\\s*User\\b");
    private static final Pattern CLI_URL = Pattern.compile("(?im)^\\s*URL:\\s*(\\S+)");
    private static final Pattern CLI_COMMAND = Pattern.compile("(?im)^\\s*Command:\\s*(.+?)\\s*$");
    private static final Pattern CLI_ARGS = Pattern.compile("(?im)^\\s*Args:\\s*(.*?)\\s*$");
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]", "::1");
    /** The mcp-remote bridge as npx is given it: bare, or pinned to a version. */
    private static final Pattern MCP_REMOTE = Pattern.compile("mcp-remote(@.+)?");
    private static final Pattern PROGRAM_NAME = Pattern.compile("[\\w.+-]{1,64}");
    private static final Pattern PROGRAM_FILE = Pattern.compile("(?i)\\.(exe|cmd|bat|com|ps1|sh)$");
    private static final List<String> OLD_HOOK_FILES = List.of("promptbackup-hook.mjs", "claude-code-hook.json",
            "claude-code-hook.log");

    /** Runs a command line; exit code 9009 (cmd.exe) or an IOException means "not installed". */
    interface Commands {
        Result run(List<String> command) throws IOException;

        record Result(int exitCode, String output) {
        }
    }

    private final Path home;
    private final Path appData;
    private final Path localAppData;
    private final Path copilotFolder;
    private final Path codexFolder;
    private final Path geminiFolder;
    private final String server;
    private final boolean all;
    private final boolean claudeMcp;
    private final List<String> bridge;
    private final Commands commands;
    private final List<String> done = new ArrayList<>();
    private final List<String> todo = new ArrayList<>();
    /** The instruction files handled in this run, each with the section meant for it. */
    private final Map<Path, String> sections = new LinkedHashMap<>();
    private final Set<Item> added = EnumSet.noneOf(Item.class);
    private String sessionHook;

    /**
     * @param copilotFolder where Copilot keeps its files: {@code ~/.copilot}, or what {@code COPILOT_HOME} names
     * @param codexFolder   where Codex keeps its files: {@code ~/.codex}, or what {@code CODEX_HOME} names
     * @param geminiFolder  where Gemini CLI keeps its files: {@code .gemini} in the home folder, or in the folder
     *                      {@code GEMINI_CLI_HOME} names
     * @param bridge        how Claude Desktop starts the stdio bridge (java, -jar, the app file, mcp-stdio), without
     *                      {@code --server}; null when the setup doesn't run from an installed app (Claude Desktop is
     *                      then a to-do)
     */
    Integrations(Path home, Path appData, Path localAppData, Path copilotFolder, Path codexFolder, Path geminiFolder,
            String server, boolean all, boolean claudeMcp, List<String> bridge, Commands commands) {
        this.home = home;
        this.appData = appData;
        this.localAppData = localAppData;
        this.copilotFolder = copilotFolder;
        this.codexFolder = codexFolder;
        this.geminiFolder = geminiFolder;
        this.server = server.replaceAll("/+$", "");
        this.all = all;
        this.claudeMcp = claudeMcp;
        this.bridge = bridge == null ? null : List.copyOf(bridge);
        this.commands = commands;
    }

    /**
     * What was changed ("done"), what the user has to do by hand ("todo"), the tools found, and which items did not
     * exist before and were added now ("added"; an item that was there and only got updated is not in it), and the
     * session hook's script when the hook is in Claude Code's settings after an install ("sessionHook", else null).
     */
    record Report(List<String> done, List<String> todo, List<String> tools, Set<Item> added, String sessionHook) {
    }

    // ------------------------------------------------------------------------------------------------ install

    Report install() {
        List<String> tools = new ArrayList<>();
        if (all || Files.exists(home.resolve(".claude")) || Files.exists(home.resolve(".claude.json"))) {
            tools.add("Claude Code");
            installClaudeCode();
        }
        if (all || Files.isDirectory(appData.resolve("Code").resolve("User"))) {
            tools.add("VS Code");
            mcpEntry(vsCodeMcp(), "servers", ordered("type", "http", "url", server + "/mcp"),
                    "VS Code: prompt-backup added to the user MCP config", "VS Code", Item.VSCODE_MCP);
            installCopilotMcp();
            installInstructions("VS Code", "Copilot", instructionFiles(), copilotInstructions(),
                    Item.VSCODE_INSTRUCTIONS);
        }
        if (all || Files.isDirectory(localAppData.resolve("github-copilot"))) {
            tools.add("IntelliJ Copilot");
            mcpEntry(intellijDir().resolve("mcp.json"), "servers", ordered("type", "http", "url", server + "/mcp"),
                    "IntelliJ Copilot: prompt-backup added to github-copilot/intellij/mcp.json", "IntelliJ Copilot",
                    Item.INTELLIJ_MCP);
            Path instructions = intellijDir().resolve("global-copilot-instructions.md");
            if (orSay("IntelliJ Copilot: add the backup instructions to " + instructions,
                    () -> upsertSection(instructions, copilotInstructions(), Item.INTELLIJ_INSTRUCTIONS))) {
                done.add("IntelliJ Copilot: backup instructions added to global-copilot-instructions.md");
            }
        }
        List<Path> desktop = claudeDesktopConfigs();
        if (!desktop.isEmpty()) {
            tools.add("Claude Desktop");
            installClaudeDesktop(desktop);
        }
        // a folder of its own, or installed with npm and not run yet
        if (all || Files.isDirectory(codexFolder) || npmHas("codex")) {
            tools.add("Codex CLI");
            installCodex();
        }
        // not by the folder alone: Antigravity keeps its files in ~/.gemini too
        if (all || Files.exists(geminiFolder.resolve(GEMINI_SETTINGS)) || npmHas("gemini")) {
            tools.add("Gemini CLI");
            installGemini();
        }
        return new Report(List.copyOf(done), List.copyOf(todo), List.copyOf(tools), Set.copyOf(added), sessionHook);
    }

    private void installClaudeCode() {
        String script = keepScript();
        String hook = script == null ? null : hookCommand(script, server);
        boolean[] removedHook = {false};
        boolean[] approved = {false};
        int[] keeping = {-1}; // the session hook: -1 not handled, 0 already there, 1 added, 2 updated
        Path settings = home.resolve(".claude").resolve("settings.json");
        String byHand = hook == null ? "allow \"" + PERMISSION + "\" in permissions.allow of"
                : "allow \"" + PERMISSION + "\" in permissions.allow, and add a SessionEnd hook that runs " + hook + ", to";
        boolean written = orSay("Claude Code: " + byHand + " " + settings, () -> mergeJson(settings, s -> {
            removedHook[0] = removeOldHook(s);
            Map<String, Object> permissions = object(s, "permissions");
            List<Object> allow = list(permissions, "allow");
            if (!allow.contains(PERMISSION)) {
                allow.add(PERMISSION);
                approved[0] = true;
            }
            if (hook != null) {
                keeping[0] = putSessionHook(s, hook);
            }
            return s;
        }, null, byHand));
        if (written) {
            if (removedHook[0]) {
                done.add("Claude Code: old PromptBackup Stop hook removed from ~/.claude/settings.json");
            }
            if (approved[0]) {
                done.add("Claude Code: prompt-backup tools pre-approved in ~/.claude/settings.json");
                added.add(Item.CLAUDE_PERMISSION);
            }
            if (keeping[0] == 1) {
                done.add("Claude Code: every session is now kept when it ends (SessionEnd hook in ~/.claude/settings.json)");
                added.add(Item.CLAUDE_SESSION_HOOK);
            } else if (keeping[0] == 2) {
                done.add("Claude Code: the session hook now hands sessions to " + server);
            }
        }
        // only a hook that is in the file starts keeping: there already, or added or changed and written
        if (keeping[0] == 0 || keeping[0] > 0 && written) {
            sessionHook = script;
        }
        removeOldHookFiles();
        Path instructions = home.resolve(".claude").resolve("CLAUDE.md");
        if (orSay("Claude Code: add the backup instructions to " + instructions,
                () -> upsertSection(instructions, claudeInstructions(), Item.CLAUDE_INSTRUCTIONS))) {
            done.add("Claude Code: backup + notes instructions written to ~/.claude/CLAUDE.md");
        }
        if (claudeMcp) {
            addClaudeMcpServer();
        }
    }

    private void addClaudeMcpServer() {
        String url = server + "/mcp";
        Commands.Result get = claude("mcp", "get", SERVER);
        boolean moved = false;
        if (get != null && get.exitCode() == 0 && USER_SCOPE.matcher(get.output()).find()) {
            String other = elsewhere(get.output());
            if (other != null) {
                done.add(kept("Claude Code", other));
                return;
            }
            if (get.output().contains(url) && !get.output().contains("Type: sse")) {
                return; // already configured (streamable HTTP at this address)
            }
            claude("mcp", "remove", "--scope", "user", SERVER); // another address (port) or the older SSE transport
            moved = true;
        }
        if (get != null) {
            Commands.Result add = claude("mcp", "add", "--scope", "user", "--transport", "http", SERVER, url);
            if (add != null && add.exitCode() == 0) {
                done.add(moved ? "Claude Code: MCP server prompt-backup now points at " + url
                        : "Claude Code: MCP server prompt-backup added for all projects");
                if (!moved) {
                    added.add(Item.CLAUDE_MCP);
                }
                return;
            }
        }
        // no CLI on the PATH (e.g. only the VS Code / JetBrains plugin): the user-level servers live in ~/.claude.json
        Path state = home.resolve(".claude.json");
        if (Files.exists(state)) {
            mcpEntry(state, "mcpServers", ordered("type", "http", "url", url),
                    "Claude Code: MCP server prompt-backup added for all projects (~/.claude.json)", "Claude Code",
                    Item.CLAUDE_MCP);
        } else {
            todo.add("Claude Code: run  claude mcp add --scope user --transport http " + SERVER + " " + url);
        }
    }

    /** prompt-backup in Copilot's own file. */
    private void installCopilotMcp() {
        String url = server + "/mcp";
        installKeyedMcp("Copilot", copilotFolder.resolve(COPILOT_CONFIG),
                "\"" + SERVER + "\": {\"type\": \"http\", \"url\": \"" + url + "\", \"tools\": [\"*\"]}",
                servers -> putCopilotEntry(servers, url),
                file -> "Copilot: prompt-backup added to " + shown(file)
                        + ", for VS Code; the Copilot CLI reads this file too, so it is connected as well",
                file -> "Copilot: prompt-backup in " + shown(file) + " now points at " + url
                        + " (VS Code and the Copilot CLI read this file)",
                Item.COPILOT_MCP);
    }

    /**
     * prompt-backup in a tool's JSON settings that can hold other servers and their keys: only our entry is touched, and
     * a file the setup can't safely rewrite is left as it is, with what to add by hand.
     *
     * @param put puts our entry among the file's servers, or changes the one there; true when one existed
     */
    private void installKeyedMcp(String tool, Path file, String byHandEntry, Predicate<Map<String, Object>> put,
            Function<Path, String> addedMessage, Function<Path, String> movedMessage, Item item) {
        // comments are no bar to reading: what is there decides what to say, if the file can't be rewritten
        Object entry = entryAsRead(file);
        String byHand = tool + (entry instanceof Map<?, ?>
                ? ": replace the \"" + SERVER + "\" in \"mcpServers\" of " + file + " with " + byHandEntry
                : ": add " + byHandEntry + " to \"mcpServers\" in " + file) + " by hand (";
        String problem = settingsProblem(file);
        if (problem != null) {
            // ours already there, or another computer's, leaves nothing to do by hand
            String elsewhere = elsewhere(entry);
            if (elsewhere != null) {
                done.add(kept(tool, elsewhere));
            } else if (!isAt(entry, server + "/mcp")) {
                todo.add(byHand + problem + ")");
            }
            return;
        }
        boolean[] existed = {false};
        String[] other = {null};
        boolean written;
        try {
            written = mergeJson(file, config -> {
                Map<String, Object> servers = object(config, "mcpServers");
                if ((other[0] = elsewhere(servers.get(SERVER))) == null) {
                    existed[0] = put.test(servers);
                }
                return config;
            }, null, null);
        } catch (UncheckedIOException e) {
            todo.add(byHand + "it couldn't be written)");
            return;
        }
        if (other[0] != null) {
            done.add(kept(tool, other[0]));
        } else if (written && existed[0]) {
            done.add(movedMessage.apply(file));
        } else if (written) {
            done.add(addedMessage.apply(file));
            added.add(item);
        }
    }

    /**
     * Why a JSON settings file must not be rewritten, or null when it can be. Never with any text of the file (the
     * parser's own message quotes it): it can hold keys, and this goes into the setup's log.
     */
    private static String settingsProblem(Path file) {
        if (leadsNowhere(file)) {
            return LEADS_NOWHERE;
        }
        try {
            Object servers = asObject(read(file), file).get("mcpServers");
            if (servers != null && !(servers instanceof Map<?, ?>)) {
                return "its \"mcpServers\" is not a list of named servers";
            }
            if (servers instanceof Map<?, ?> map && map.get(SERVER) != null && !(map.get(SERVER) instanceof Map<?, ?>)) {
                return "its \"" + SERVER + "\" is not a server's settings";
            }
            return null;
        } catch (Json.Unwritable e) {
            return e.getMessage() + ", so it was not rewritten";
        } catch (IllegalArgumentException e) {
            return "it is " + e.getMessage(); // "not valid JSON" or "not a JSON object"
        } catch (UncheckedIOException e) {
            return "it couldn't be read";
        }
    }

    /**
     * Our entry among Copilot's servers: a new one offers every tool; an existing one keeps its own settings (tools,
     * headers) and becomes this web address (one that started a bridge to this computer loses its command). True when
     * one existed.
     */
    @SuppressWarnings("unchecked")
    private static boolean putCopilotEntry(Map<String, Object> servers, String url) {
        if (!(servers.get(SERVER) instanceof Map<?, ?> current)) {
            Map<String, Object> entry = ordered("type", "http", "url", url);
            entry.put("tools", List.of("*"));
            servers.put(SERVER, entry);
            return false;
        }
        Map<String, Object> entry = (Map<String, Object>) current;
        entry.put("type", "http");
        entry.put("url", url);
        entry.remove("command");
        entry.remove("args");
        return true;
    }

    /** Takes our prompt-backup out of such a file; one that reaches another computer is not ours and stays. */
    private void removeKeyedMcp(String tool, Path file) {
        if (!Files.exists(file)) {
            return;
        }
        String byHand = tool + ": take \"" + SERVER + "\" out of \"mcpServers\" in " + file + " by hand (";
        String problem = settingsProblem(file);
        if (problem != null) {
            if (mayName(file, SERVER) && elsewhere(entryAsRead(file)) == null) {
                todo.add(byHand + problem + ")");
            }
            return;
        }
        try {
            mergeJson(file, config -> {
                if (config.get("mcpServers") instanceof Map<?, ?> servers && elsewhere(servers.get(SERVER)) == null) {
                    servers.remove(SERVER);
                }
                return config;
            }, tool + ": prompt-backup removed from " + shown(file), null);
        } catch (UncheckedIOException e) {
            todo.add(byHand + "it couldn't be written)");
        }
    }

    /** A settings file the setup made goes again when all that is left in it is an empty list of servers. */
    private void deleteIfLeftEmpty(String tool, Path file) {
        if (!Files.exists(file) || settingsProblem(file) != null
                || !Map.of("mcpServers", Map.of()).equals(asRead(file))) {
            return;
        }
        try {
            writeOrDelete(file, "");
            done.add(tool + ": " + shown(file) + " removed (the setup had made it)");
        } catch (UncheckedIOException e) {
            todo.add(tool + ": delete " + file + " by hand (it couldn't be deleted)");
        }
    }

    /** A JSON settings file's content for reading only (comments are fine); empty when it can't be read. */
    private static Map<?, ?> asRead(Path file) {
        try {
            String text = read(file);
            return text != null && Json.parseWithComments(text) instanceof Map<?, ?> map ? map : Map.of();
        } catch (UncheckedIOException | IllegalArgumentException e) {
            return Map.of();
        }
    }

    private static Object entryAsRead(Path file) {
        return asRead(file).get("mcpServers") instanceof Map<?, ?> servers ? servers.get(SERVER) : null;
    }

    /** Whether a JSON entry already reaches {@code url} over streamable HTTP ({@code httpUrl} wins over {@code url}). */
    private static boolean isAt(Object entry, String url) {
        return entry instanceof Map<?, ?> map && (map.containsKey("httpUrl") ? url.equals(map.get("httpUrl"))
                : url.equals(map.get("url")) && !"sse".equals(map.get("type")));
    }

    // ------------------------------------------------------------------------------------------------ Codex, Gemini

    /** Whether npm installed this command for the person (a tool that has not run yet has no folder of its own). */
    private boolean npmHas(String command) {
        return Files.isRegularFile(appData.resolve("npm").resolve(command + ".cmd"));
    }

    private void installCodex() {
        installCodexMcp();
        Path usual = codexFolder.resolve(AGENTS_FILE);
        Path override = codexFolder.resolve(CODEX_OVERRIDE_FILE);
        // Codex reads the override instead when it has text; filling an empty one would hide AGENTS.md
        installInstructions("Codex CLI", "Codex CLI", hasText(override) ? List.of(usual, override) : List.of(usual),
                codexInstructions(), Item.CODEX_INSTRUCTIONS);
    }

    private static boolean hasText(Path file) {
        try {
            String text = read(file);
            return text != null && !text.isBlank();
        } catch (UncheckedIOException e) {
            return true; // said when the instruction can't be added to it
        }
    }

    private void installCodexMcp() {
        Path file = codexFolder.resolve(CODEX_CONFIG);
        String url = server + "/mcp";
        if (leadsNowhere(file)) {
            todo.add(codexByHand(file, url, null) + LEADS_NOWHERE + ")");
            return;
        }
        String text;
        CodexConfig config = null;
        boolean existed;
        String next;
        try {
            text = read(file);
            config = CodexConfig.read(text);
            existed = config.hasTable();
            String other = elsewhere(config.server());
            if (other != null) {
                done.add(kept("Codex CLI", other));
                return;
            }
            next = config.connected(url);
        } catch (UncheckedIOException e) {
            todo.add(codexByHand(file, url, config) + "it couldn't be read)");
            return;
        } catch (CodexConfig.ByHand e) {
            todo.add(codexByHand(file, url, config) + e.getMessage() + ")");
            return;
        } catch (IllegalArgumentException e) {
            todo.add(codexByHand(file, url, config) + "it is " + e.getMessage() + ")"); // "not valid TOML"
            return;
        }
        if (next.equals(text)) {
            return;
        }
        try {
            writeWithBackup(file, next);
        } catch (UncheckedIOException e) {
            todo.add(codexByHand(file, url, config) + "it couldn't be written)");
            return;
        }
        if (existed) {
            done.add("Codex CLI: prompt-backup in " + shown(file) + " now points at " + url);
        } else {
            done.add("Codex CLI: prompt-backup added to " + shown(file)
                    + " (the Codex IDE extension and app read this file too)");
            added.add(Item.CODEX_MCP);
        }
    }

    /**
     * What to do by hand in Codex's settings, so that following it leaves the file valid TOML: an entry that is there
     * is never to be written a second time, and {@code mcp_servers} written as one value takes no table.
     *
     * @param config the file as read, null when it couldn't be: nothing is known about what it holds
     */
    private static String codexByHand(Path file, String url, CodexConfig config) {
        String address = "url = \"" + url + "\"";
        String header = "[mcp_servers." + SERVER + "]";
        String what;
        if (config == null) {
            what = "set " + address + " for " + SERVER + " in " + file + ", under the line " + header
                    + " (add that line only if " + SERVER + " is not in the file yet),";
        } else if (config.hasEntry()) {
            what = "set " + address + " in the " + SERVER + " entry of " + file
                    + " and take command, args, env, env_vars and cwd out of it,";
        } else if (config.serversInOneValue()) {
            what = "add " + SERVER + " = { " + address + " } inside the value of mcp_servers in " + file;
        } else {
            what = "add the line " + header + " and below it " + address + " at the end of " + file;
        }
        return "Codex CLI: " + what + " by hand (";
    }

    /** Takes our table out of Codex's settings; one that reaches another computer is not ours and stays. */
    private void removeCodexMcp() {
        Path file = codexFolder.resolve(CODEX_CONFIG);
        if (!Files.exists(file)) {
            return;
        }
        String byHand = "Codex CLI: take [mcp_servers." + SERVER + "] out of " + file + " by hand (";
        try {
            String text = read(file);
            CodexConfig config = CodexConfig.read(text);
            if (elsewhere(config.server()) != null) {
                return;
            }
            String next = config.removed();
            if (!next.equals(text)) {
                writeOrDelete(file, next);
                done.add("Codex CLI: prompt-backup removed from " + shown(file));
            }
        } catch (UncheckedIOException e) {
            todo.add(byHand + "it couldn't be read or written)");
        } catch (CodexConfig.ByHand e) {
            todo.add(byHand + e.getMessage() + ")");
        } catch (IllegalArgumentException e) {
            if (mayName(file, SERVER)) {
                todo.add(byHand + "it is " + e.getMessage() + ")");
            }
        }
    }

    private void installGemini() {
        String url = server + "/mcp";
        Path settings = geminiFolder.resolve(GEMINI_SETTINGS);
        boolean theirs = Files.exists(settings);
        installKeyedMcp("Gemini CLI", settings,
                "\"" + SERVER + "\": {\"url\": \"" + url + "\", \"type\": \"http\"}",
                servers -> putGeminiEntry(servers, url),
                file -> "Gemini CLI: prompt-backup added to " + shown(file),
                file -> "Gemini CLI: prompt-backup in " + shown(file) + " now points at " + url, Item.GEMINI_MCP);
        if (!theirs && Files.exists(settings)) {
            added.add(Item.GEMINI_SETTINGS_FILE); // ours to take away again: the file makes Gemini CLI look installed
        }
        installInstructions("Gemini CLI", "Gemini CLI", List.of(geminiContextFile()), geminiInstructions(),
                Item.GEMINI_INSTRUCTIONS);
    }

    /**
     * Our entry among Gemini CLI's servers, written as {@code gemini mcp add --transport http} writes it: {@code url}
     * with {@code "type": "http"} (Gemini CLI 0.21.0 and later; it calls {@code httpUrl} deprecated). One that already
     * reaches this address is left as it is, in either spelling; a repointed one loses its {@code httpUrl}, which would
     * win over {@code url}. Its other settings (headers, trust) are kept. True when one existed.
     */
    @SuppressWarnings("unchecked")
    private static boolean putGeminiEntry(Map<String, Object> servers, String url) {
        if (!(servers.get(SERVER) instanceof Map<?, ?> current)) {
            servers.put(SERVER, ordered("url", url, "type", "http"));
            return false;
        }
        if (!isAt(current, url)) {
            Map<String, Object> entry = (Map<String, Object>) current;
            List.of("httpUrl", "command", "args").forEach(entry::remove);
            entry.put("url", url);
            entry.put("type", "http");
        }
        return true;
    }

    /** The names Gemini CLI is set to read its instructions from ({@code context.fileName}); none when it says nothing. */
    private List<String> geminiContextNames() {
        Map<?, ?> settings = asRead(geminiFolder.resolve(GEMINI_SETTINGS));
        Object name = settings.get("context") instanceof Map<?, ?> context ? context.get("fileName")
                : settings.get("contextFileName"); // what older versions call it
        List<?> names = name instanceof List<?> list ? list : name == null ? List.of() : List.of(name);
        return names.stream().map(String::valueOf).filter(n -> FILE_NAME.matcher(n).matches()).toList();
    }

    private Path geminiContextFile() {
        List<String> names = geminiContextNames();
        return geminiFolder.resolve(names.isEmpty() || names.contains(GEMINI_CONTEXT_FILE) ? GEMINI_CONTEXT_FILE
                : names.getFirst());
    }

    /** Every file the setup may have put Gemini's instruction into. */
    private List<Path> geminiInstructionFiles() {
        return Stream.concat(Stream.of(GEMINI_CONTEXT_FILE, AGENTS_FILE), geminiContextNames().stream())
                .distinct().map(geminiFolder::resolve).toList();
    }

    /** Whether {@code file} mentions {@code word}; true too when it can't be read, so that nothing is passed over. */
    private static boolean mayName(Path file, String word) {
        try {
            String text = read(file);
            return text != null && text.contains(word);
        } catch (UncheckedIOException e) {
            return true;
        }
    }

    /**
     * Where Copilot's instructions go: {@code ~/.copilot}, VS Code's place, and, when {@code COPILOT_HOME} moved
     * Copilot's folder, there too (the Copilot CLI reads them from there).
     */
    private List<Path> instructionFiles() {
        Path usual = home.resolve(".copilot");
        List<Path> folders = copilotFolder.equals(usual) ? List.of(usual) : List.of(usual, copilotFolder);
        return folders.stream().map(folder -> folder.resolve(COPILOT_INSTRUCTIONS)).toList();
    }

    /** Puts the instruction into each file; one that can't be changed is said, and the setup goes on. */
    private void installInstructions(String tool, String byHandTool, List<Path> files, String section, Item item) {
        for (Path file : files) {
            try {
                if (upsertSection(file, section, item)) {
                    done.add(tool + ": backup instructions added to " + shown(file));
                }
            } catch (UncheckedIOException e) {
                todo.add(byHandTool + ": add the backup instructions to " + file + " by hand (it couldn't be written)");
            }
        }
    }

    private void removeInstructions(String tool, String byHandTool, List<Path> files) {
        boolean removed = false;
        for (Path file : files) {
            try {
                removed |= removeSection(file);
            } catch (UncheckedIOException e) {
                todo.add(byHandTool + ": take the backup instructions out of " + file
                        + " by hand (it couldn't be changed)");
            }
        }
        if (removed) {
            done.add(tool + ": backup instructions removed");
        }
    }

    /** A file as the messages name it: {@code ~/.codex/...} in a tool's usual folder, its full path elsewhere. */
    private String shown(Path file) {
        for (String folder : List.of(".copilot", ".codex", ".gemini")) {
            if (home.resolve(folder).equals(file.getParent())) {
                return "~/" + folder + "/" + file.getFileName();
            }
        }
        return file.toString();
    }

    private void installClaudeDesktop(List<Path> configs) {
        if (bridge == null) {
            todo.add("Claude Desktop: add prompt-backup to " + DESKTOP_CONFIG + " (mcpServers: command <PromptBackup>\\jre\\"
                    + "bin\\java.exe, args -jar <PromptBackup>\\prompt-store.war " + StdioBridge.COMMAND + " --server "
                    + server + ") - run the setup from the installed PromptBackup to do it for you");
            return;
        }
        List<Object> args = new ArrayList<>(bridge.subList(1, bridge.size()));
        args.addAll(List.of("--server", server));
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("command", bridge.get(0));
        entry.put("args", args);
        for (Path config : configs) {
            boolean[] existed = {false};
            String[] other = {null};
            String byHand = "add prompt-backup (command " + bridge.get(0) + ") to mcpServers in";
            if (orSay("Claude Desktop: " + byHand + " " + config, () -> mergeJson(config, s -> {
                Map<String, Object> servers = object(s, "mcpServers");
                if ((other[0] = elsewhere(servers.get(SERVER))) != null) {
                    return s; // it reaches another computer: the person's choice
                }
                existed[0] = servers.containsKey(SERVER);
                servers.put(SERVER, new LinkedHashMap<>(entry)); // whole: an older url or mcp-remote entry must not linger
                return s;
            }, null, byHand))) {
                done.add(existed[0] ? "Claude Desktop: prompt-backup now starts PromptBackup's own bridge to " + server
                        : "Claude Desktop: prompt-backup added to " + DESKTOP_CONFIG);
                if (!existed[0]) {
                    added.add(Item.CLAUDE_DESKTOP_MCP);
                }
            } else if (other[0] != null) {
                done.add(kept("Claude Desktop", other[0]));
            }
        }
    }

    /**
     * Where an existing prompt-backup entry leads ("reaches ...", "starts ..."), or null when it reaches the PromptBackup
     * on this computer: an address on this computer (any port), or PromptBackup's own bridge or mcp-remote aimed at one.
     * Only those may the setup point at this installation; an entry that reaches another computer (a PromptBackup on
     * the network, a cluster through kubectl) is the person's choice, and updates leave it alone. It names no more than
     * the other computer or the program: see {@link #reaches} and {@link #starts}.
     */
    static String elsewhere(Object entry) {
        if (!(entry instanceof Map<?, ?> map)) {
            return null;
        }
        for (String key : List.of("httpUrl", "url")) { // Gemini CLI takes httpUrl first
            if (map.get(key) instanceof String url) {
                return onThisPc(url) ? null : reaches(url);
            }
        }
        if (map.get("command") instanceof String command) {
            List<String> args = map.get("args") instanceof List<?> list
                    ? list.stream().map(String::valueOf).toList() : List.of();
            return elsewhere(command, args);
        }
        return null;
    }

    private static String elsewhere(String command, List<String> args) {
        String program = command.replace('\\', '/');
        program = program.substring(program.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        String target = null;
        if (args.stream().anyMatch(arg -> MCP_REMOTE.matcher(arg).matches())) {
            target = args.stream().filter(a -> a.startsWith("http://") || a.startsWith("https://")).findFirst()
                    .orElse(null);
        } else if (program.matches("javaw?(\\.exe)?") && args.contains(StdioBridge.COMMAND)) {
            int at = args.indexOf("--server");
            target = at >= 0 && at + 1 < args.size() ? args.get(at + 1) : null;
        } else {
            return starts(command);
        }
        return target == null || onThisPc(target) ? null : reaches(target);
    }

    /**
     * An address elsewhere by its host alone: its user name, password, path and query can be secrets, and this goes into
     * the setup's log. The host is said only when there is no "@", or a single one that ends the user's part: otherwise
     * (a password that should have been encoded) what reads as the host can be a piece of the password.
     */
    private static String reaches(String address) {
        String host = null;
        try {
            URI uri = URI.create(address.strip());
            int at = address.indexOf('@');
            if (at < 0 || (at == address.lastIndexOf('@') && uri.getRawUserInfo() != null)) {
                host = uri.getHost();
            }
        } catch (IllegalArgumentException e) {
            // not an address: said below, without it
        }
        return host == null ? "reaches an address the setup can't read" : "reaches " + host + ", another computer";
    }

    /**
     * Another program by its file name alone, and only when that is clearly all it is: a command line can hold keys.
     */
    private static String starts(String command) {
        String name = command.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        boolean plain = PROGRAM_NAME.matcher(name).matches() && !command.contains("://")
                && (command.indexOf(' ') < 0 || PROGRAM_FILE.matcher(name).find()); // "C:/Program Files/..."
        return "starts " + (plain ? name : "another program") + ", not PromptBackup on this computer";
    }

    /** {@link #elsewhere(Object)} for what {@code claude mcp get} prints. */
    private static String elsewhere(String cliOutput) {
        Matcher url = CLI_URL.matcher(cliOutput);
        if (url.find()) {
            return onThisPc(url.group(1)) ? null : reaches(url.group(1));
        }
        Matcher command = CLI_COMMAND.matcher(cliOutput);
        if (command.find()) {
            Matcher args = CLI_ARGS.matcher(cliOutput);
            return elsewhere(command.group(1),
                    args.find() && !args.group(1).isBlank() ? List.of(args.group(1).split("\\s+")) : List.of());
        }
        return null;
    }

    private static boolean onThisPc(String url) {
        try {
            String host = URI.create(url.strip()).getHost();
            return host != null && LOOPBACK.contains(host.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String kept(String tool, String where) {
        return tool + ": prompt-backup kept as it is: it " + where;
    }

    /**
     * Every Claude Desktop settings file of this user: in each folder where a Claude Desktop keeps its settings (the
     * file is created there if it's missing), plus an older Store app's folder only where the file already exists
     * (newer versions moved out of it and leave only a marker behind).
     */
    private List<Path> claudeDesktopConfigs() {
        List<Path> configs = new ArrayList<>();
        if (Files.isDirectory(appData.resolve("Claude"))) {
            configs.add(appData.resolve("Claude").resolve(DESKTOP_CONFIG));
        }
        configs.addAll(children(localAppData.resolve("Claude-Data"), "claude_").stream()
                .map(dir -> dir.resolve(DESKTOP_CONFIG)).toList());
        for (Path pkg : children(localAppData.resolve("Packages"), "Claude_")) {
            Path config = pkg.resolve("LocalCache").resolve("Roaming").resolve("Claude").resolve(DESKTOP_CONFIG);
            if (Files.exists(config)) {
                configs.add(config);
            }
        }
        if (all && configs.isEmpty()) {
            configs.add(appData.resolve("Claude").resolve(DESKTOP_CONFIG));
        }
        return configs;
    }

    /** The folders in {@code dir} whose names start with {@code prefix} (ignoring case), sorted; none if it's missing. */
    private static List<Path> children(Path dir, String prefix) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (var list = Files.list(dir)) {
            return list.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().toLowerCase().startsWith(prefix.toLowerCase()))
                    .sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------------------------------------------ remove

    /**
     * Removes everything the setup can add. Not a settings file it made: only the installer's record says that it did,
     * and without that an empty one may well be the person's.
     */
    Report remove() {
        return remove(EnumSet.complementOf(EnumSet.of(Item.GEMINI_SETTINGS_FILE)));
    }

    /** Removes only {@code items} (e.g. what an installer's install added); the rest stays as it is. */
    Report remove(Set<Item> items) {
        boolean permission = items.contains(Item.CLAUDE_PERMISSION);
        boolean keeping = items.contains(Item.CLAUDE_SESSION_HOOK);
        if (permission || keeping) {
            boolean[] unapproved = {false};
            boolean[] unhooked = {false};
            Path settings = home.resolve(".claude").resolve("settings.json");
            if (orSay("Claude Code: take PromptBackup's permission and hook out of " + settings,
                    () -> mergeJson(settings, s -> {
                        if (permission) {
                            if (s.get("permissions") instanceof Map<?, ?> p && p.get("allow") instanceof List<?> allow) {
                                unapproved[0] = allow.remove(PERMISSION);
                            }
                            removeOldHook(s);
                        }
                        if (keeping) {
                            unhooked[0] = removeHooks(s, "SessionEnd", Integrations::isKeepHook);
                        }
                        return s;
                    }, null, null))) {
                if (unapproved[0]) {
                    done.add("Claude Code: prompt-backup tools no longer pre-approved");
                }
                if (unhooked[0]) {
                    done.add("Claude Code: sessions are no longer kept automatically (hook removed)");
                }
            }
        }
        Path claudeMd = home.resolve(".claude").resolve("CLAUDE.md");
        if (items.contains(Item.CLAUDE_INSTRUCTIONS) && orSay(
                "Claude Code: take the backup instructions out of " + claudeMd, () -> removeSection(claudeMd))) {
            done.add("Claude Code: instructions removed from ~/.claude/CLAUDE.md");
        }
        if (items.contains(Item.CLAUDE_MCP)) {
            if (claudeMcp) {
                Commands.Result removed = claude("mcp", "remove", "--scope", "user", SERVER);
                if (removed != null && removed.exitCode() == 0) {
                    done.add("Claude Code: MCP server prompt-backup removed");
                }
            }
            takeServerOut("Claude Code", home.resolve(".claude.json"), "mcpServers",
                    "Claude Code: prompt-backup removed from ~/.claude.json");
        }
        if (items.contains(Item.VSCODE_MCP)) {
            takeServerOut("VS Code", vsCodeMcp(), "servers", "VS Code: prompt-backup removed from the user MCP config");
        }
        if (items.contains(Item.COPILOT_MCP)) {
            removeKeyedMcp("Copilot", copilotFolder.resolve(COPILOT_CONFIG));
        }
        if (items.contains(Item.VSCODE_INSTRUCTIONS)) {
            removeInstructions("VS Code", "Copilot", instructionFiles());
        }
        if (items.contains(Item.CODEX_MCP)) {
            removeCodexMcp();
        }
        if (items.contains(Item.CODEX_INSTRUCTIONS)) {
            removeInstructions("Codex CLI", "Codex CLI", List.of(codexFolder.resolve(AGENTS_FILE),
                    codexFolder.resolve(CODEX_OVERRIDE_FILE)));
        }
        if (items.contains(Item.GEMINI_MCP)) {
            removeKeyedMcp("Gemini CLI", geminiFolder.resolve(GEMINI_SETTINGS));
        }
        if (items.contains(Item.GEMINI_INSTRUCTIONS)) {
            removeInstructions("Gemini CLI", "Gemini CLI", geminiInstructionFiles());
        }
        if (items.contains(Item.GEMINI_SETTINGS_FILE)) {
            deleteIfLeftEmpty("Gemini CLI", geminiFolder.resolve(GEMINI_SETTINGS));
        }
        if (items.contains(Item.INTELLIJ_MCP)) {
            takeServerOut("IntelliJ Copilot", intellijDir().resolve("mcp.json"), "servers",
                    "IntelliJ Copilot: prompt-backup removed from mcp.json");
        }
        if (items.contains(Item.CLAUDE_DESKTOP_MCP)) {
            for (Path config : claudeDesktopConfigs()) {
                if (Files.exists(config)) {
                    takeServerOut("Claude Desktop", config, "mcpServers",
                            "Claude Desktop: prompt-backup removed from " + DESKTOP_CONFIG);
                }
            }
        }
        Path intellijInstructions = intellijDir().resolve("global-copilot-instructions.md");
        if (items.contains(Item.INTELLIJ_INSTRUCTIONS) && orSay(
                "IntelliJ Copilot: take the backup instructions out of " + intellijInstructions,
                () -> removeSection(intellijInstructions))) {
            done.add("IntelliJ Copilot: backup instructions removed");
        }
        return new Report(List.copyOf(done), List.copyOf(todo), List.of(), Set.of(), null);
    }

    /** Takes prompt-backup out of {@code section} of a JSON settings file. */
    private void takeServerOut(String tool, Path file, String section, String removedMessage) {
        orSay(tool + ": take prompt-backup out of " + file, () -> mergeJson(file, s -> {
            if (s.get(section) instanceof Map<?, ?> servers) {
                servers.remove(SERVER);
            }
            return s;
        }, removedMessage, null));
    }

    /** Makes one change; a file it can't read or write becomes {@code byHand}, and the setup goes on. */
    private boolean orSay(String byHand, BooleanSupplier change) {
        try {
            return change.getAsBoolean();
        } catch (UncheckedIOException e) {
            todo.add(byHand + " by hand (it couldn't be read or written)");
            return false;
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private Path vsCodeMcp() {
        return appData.resolve("Code").resolve("User").resolve("mcp.json");
    }

    private Path intellijDir() {
        return localAppData.resolve("github-copilot").resolve("intellij");
    }

    /** {@code claude <args>}; null when the CLI is not installed (or cannot be run). */
    private Commands.Result claude(String... args) {
        List<String> command = new ArrayList<>();
        if (System.getProperty("os.name", "").toLowerCase().startsWith("windows")) {
            command.addAll(List.of("cmd.exe", "/d", "/c"));
        }
        command.add("claude");
        command.addAll(List.of(args));
        try {
            Commands.Result result = commands.run(command);
            return result.exitCode() == 9009 ? null : result;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * The installed hand-over script (a Windows path) when the setup runs from an installed app on Windows and
     * PromptBackup answers on this computer; null otherwise: the hook sends sessions to this computer only.
     */
    private String keepScript() {
        if (bridge == null || bridge.size() < 3 || !bridge.get(0).toLowerCase(Locale.ROOT).endsWith("java.exe")
                || !onThisPc(server)) {
            return null;
        }
        String app = bridge.get(2);
        int cut = Math.max(app.lastIndexOf('\\'), app.lastIndexOf('/'));
        return cut < 0 ? null : app.substring(0, cut) + "\\scripts\\" + KEEP_SCRIPT;
    }

    /**
     * The hook's command line. Claude Code runs it in Git Bash, PowerShell or cmd, so it is written to mean the same in
     * each: forward slashes, the path in double quotes.
     */
    static String hookCommand(String script, String server) {
        return "powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File \""
                + script.replace('\\', '/') + "\" -Server " + server;
    }

    /** Puts the session hook into hooks.SessionEnd: 0 already there, 1 added (a group of its own), 2 updated in place. */
    @SuppressWarnings("unchecked")
    private static int putSessionHook(Map<String, Object> settings, String command) {
        List<Object> groups = list(object(settings, "hooks"), "SessionEnd");
        for (Object group : groups) {
            if (group instanceof Map<?, ?> g && g.get("hooks") instanceof List<?> list) {
                for (Object entry : list) {
                    if (isKeepHook(entry)) {
                        Map<String, Object> hook = (Map<String, Object>) entry;
                        if (command.equals(hook.get("command"))) {
                            return 0;
                        }
                        hook.put("command", command); // another folder or port: the person's other fields stay
                        return 2;
                    }
                }
            }
        }
        Map<String, Object> hook = ordered("type", "command", "command", command);
        // it returns in about a second, but Windows PowerShell starts slowly on a busy PC: more than the 1.5 seconds
        // Claude Code gives SessionEnd hooks by default (a hook's own timeout gives it more, and only it)
        hook.put("timeout", HOOK_TIMEOUT);
        Map<String, Object> group = new LinkedHashMap<>();
        group.put("hooks", new ArrayList<>(List.of(hook)));
        groups.add(group);
        return 1;
    }

    private static boolean isKeepHook(Object hook) {
        return hook instanceof Map<?, ?> h && String.valueOf(h.get("command")).contains(KEEP_SCRIPT);
    }

    /** Removes the Stop hook that early versions installed; true if one was there. */
    private static boolean removeOldHook(Map<String, Object> settings) {
        return removeHooks(settings, "Stop", Integrations::isOldHook);
    }

    /**
     * Removes the hooks that are {@code ours} from {@code hooks.<event>}; a group left empty goes, and so do the event
     * and {@code hooks} when nothing is left in them. True if one was there.
     */
    @SuppressWarnings("unchecked")
    private static boolean removeHooks(Map<String, Object> settings, String event, Predicate<Object> ours) {
        if (!(settings.get("hooks") instanceof Map<?, ?> hooksRaw)
                || !(hooksRaw.get(event) instanceof List<?> eventRaw)) {
            return false;
        }
        Map<String, Object> hooks = (Map<String, Object>) hooksRaw;
        boolean removed = false;
        List<Object> kept = new ArrayList<>();
        for (Object group : eventRaw) {
            if (group instanceof Map<?, ?> g && g.get("hooks") instanceof List<?> list && list.stream().anyMatch(ours)) {
                removed = true;
                List<Object> rest = list.stream().filter(h -> !ours.test(h)).map(h -> (Object) h).toList();
                if (!rest.isEmpty()) {
                    Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) g);
                    copy.put("hooks", new ArrayList<>(rest));
                    kept.add(copy);
                }
            } else {
                kept.add(group);
            }
        }
        if (!removed) {
            return false;
        }
        if (kept.isEmpty()) {
            hooks.remove(event);
        } else {
            hooks.put(event, kept);
        }
        if (hooks.isEmpty()) {
            settings.remove("hooks");
        }
        return true;
    }

    private static boolean isOldHook(Object hook) {
        return hook instanceof Map<?, ?> h && String.valueOf(h.get("command")).contains("promptbackup-hook.mjs");
    }

    private void removeOldHookFiles() {
        Path dir = home.resolve(".promptbackup");
        boolean any = false;
        for (String name : OLD_HOOK_FILES) {
            try {
                any |= Files.deleteIfExists(dir.resolve(name));
            } catch (IOException e) {
                todo.add("Claude Code: delete " + dir.resolve(name) + " (" + e.getMessage() + ")");
            }
        }
        if (any) {
            try {
                Files.deleteIfExists(dir); // only when nothing else is left in it
            } catch (IOException e) {
                // other files: keep the folder
            }
            done.add("Claude Code: old hook files removed from ~/.promptbackup");
        }
    }

    /**
     * Reads {@code file} (missing or blank = {}), applies {@code update} and writes the result when it changed. A
     * file with comments is left alone and {@code manualStep} (if given) is reported as a to-do; true when written.
     */
    private boolean mergeJson(Path file, UnaryOperator<Map<String, Object>> update, String doneMessage,
            String manualStep) {
        String text = read(file);
        Map<String, Object> before;
        Map<String, Object> after;
        try {
            before = asObject(text, file);
            after = update.apply(asObject(text, file));
        } catch (Json.Unwritable e) {
            if (manualStep != null) {
                todo.add(manualStep + " " + file + " by hand (" + e.getMessage() + ", so it was not rewritten)");
            }
            return false;
        } catch (IllegalArgumentException e) {
            todo.add(file + " is " + e.getMessage() + " - fix it, then run the setup again");
            return false;
        }
        if (before.equals(after) || (text == null && after.isEmpty())) {
            return false;
        }
        if (leadsNowhere(file)) {
            todo.add(manualStep != null ? manualStep + " " + file + " by hand (" + LEADS_NOWHERE + ")"
                    : file + " was left alone: " + LEADS_NOWHERE);
            return false;
        }
        writeWithBackup(file, Json.write(after));
        if (doneMessage != null) {
            done.add(doneMessage);
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(String text, Path file) {
        if (text != null && text.startsWith("\uFEFF")) {
            text = text.substring(1); // a byte-order mark: Notepad and Windows PowerShell write one
        }
        if (text == null || text.isBlank()) {
            return new LinkedHashMap<>();
        }
        Object value = Json.parse(text);
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("not a JSON object");
        }
        return (Map<String, Object>) map;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        Map<String, Object> created = new LinkedHashMap<>();
        parent.put(key, created);
        return created;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        if (value instanceof List<?> list) {
            return (List<Object>) list;
        }
        List<Object> created = new ArrayList<>();
        parent.put(key, created);
        return created;
    }

    /**
     * Makes {@code <section>.prompt-backup} in an MCP config file match {@code entry} (streamable HTTP at the current
     * address): added when missing; an existing entry keeps its other settings (e.g. headers) and gets entry's type and
     * url (the app moved to another port, or the entry used the older SSE endpoint). An entry that reaches another
     * computer stays as it is ({@link #elsewhere(Object)}).
     */
    private void mcpEntry(Path file, String section, Map<String, Object> entry, String addedMessage, String tool,
            Item item) {
        boolean[] existed = {false};
        String[] other = {null};
        String byHand = "point the prompt-backup server at " + entry.get("url") + " in";
        if (orSay(tool + ": " + byHand + " " + file, () -> mergeJson(file, s -> {
            if (s.get(section) instanceof Map<?, ?> servers && (other[0] = elsewhere(servers.get(SERVER))) != null) {
                return s; // it reaches another computer: the person's choice
            }
            existed[0] = pointAt(object(s, section), SERVER, entry);
            return s;
        }, null, byHand))) {
            done.add(existed[0] ? tool + ": prompt-backup now points at " + entry.get("url") : addedMessage);
            if (!existed[0]) {
                added.add(item);
            }
        } else if (other[0] != null) {
            done.add(kept(tool, other[0]));
        }
    }

    /** Puts {@code entry} under {@code key}, or its fields into an existing entry; true when one existed. */
    @SuppressWarnings("unchecked")
    private static boolean pointAt(Map<String, Object> servers, String key, Map<String, Object> entry) {
        if (!(servers.get(key) instanceof Map<?, ?> current)) {
            servers.put(key, entry);
            return false;
        }
        ((Map<String, Object>) current).putAll(entry);
        return true;
    }

    private static Map<String, Object> ordered(String... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    /** Appends (or replaces) the marked prompt-backup section of a Markdown instructions file; true when written. */
    private boolean upsertSection(Path file, String section, Item item) {
        if (leadsNowhere(file)) {
            todo.add("add the backup instructions to " + file + " by hand (" + LEADS_NOWHERE + ")");
            return false;
        }
        for (Map.Entry<Path, String> earlier : sections.entrySet()) {
            if (sameFile(file, earlier.getKey())) { // linked: a second section would replace the first on every run
                if (!earlier.getValue().equals(section)) {
                    done.add(shown(file) + " is the same file as " + shown(earlier.getKey())
                            + ", so it keeps the instructions written there");
                }
                return false;
            }
        }
        String current = read(file);
        Section there = current == null ? null : section(current);
        if (there == Section.UNCLEAR) {
            todo.add("add or update the backup instructions in " + file + " by hand (" + UNCLEAR_MARKS + ")");
            return false;
        }
        sections.put(file, section);
        boolean existed = there != null;
        String nl = lineEnd(current == null ? "" : existed ? without(current, there) : current);
        String lines = MARK + "\n" + section.strip() + "\n" + MARK + "\n";
        String block = lines.replace("\n", nl);
        String next;
        if (existed && current.substring(there.start(), there.end()).replace("\r\n", "\n").strip()
                .equals(lines.strip())) {
            return false; // there already, however its lines end
        } else if (existed) {
            next = current.substring(0, there.start()) + block + current.substring(there.end());
        } else {
            next = (current == null || current.isEmpty() ? "" : current.stripTrailing() + nl + nl) + block;
        }
        boolean written = writeWithBackup(file, next);
        if (written && !existed) {
            added.add(item);
        }
        return written;
    }

    private boolean removeSection(Path file) {
        String current = read(file);
        Section there = current == null ? null : section(current);
        if (there == null) {
            return false;
        }
        if (there == Section.UNCLEAR) {
            todo.add("take the backup instructions out of " + file + " by hand (" + UNCLEAR_MARKS + ")");
            return false;
        }
        String theirs = without(current, there);
        String next = theirs.stripTrailing();
        if (next.isEmpty() && hasAnotherName(file)) {
            return writeWithBackup(file, ""); // deleting one name would leave our section under another, or a dead link
        }
        return writeOrDelete(file, next.isEmpty() ? "" : next + lineEnd(theirs));
    }

    /** Whether an instruction file is a link, or another instruction file is the same file. */
    private boolean hasAnotherName(Path file) {
        Stream<Path> others = Stream.of(
                Stream.of(home.resolve(".claude").resolve("CLAUDE.md"),
                        intellijDir().resolve("global-copilot-instructions.md"), codexFolder.resolve(AGENTS_FILE),
                        codexFolder.resolve(CODEX_OVERRIDE_FILE)),
                instructionFiles().stream(), geminiInstructionFiles().stream()).flatMap(Function.identity());
        return Files.isSymbolicLink(file) || others.anyMatch(other -> !other.equals(file) && sameFile(file, other));
    }

    /** Where the section the setup wrote stands in a file's text, from its first marker to the end of its last line. */
    private record Section(int start, int end) {
        /** The markers don't say for sure: replacing what is between two of them could take the person's text. */
        static final Section UNCLEAR = new Section(-1, -1);
    }

    /**
     * The section the setup wrote: a marker, its heading, and the next marker, which opens no section itself. Null when
     * there is none, though one stray marker may be there. A section that is never closed, or markers around other text
     * only, are {@link Section#UNCLEAR}.
     */
    private static Section section(String text) {
        List<MatchResult> marks = MARK_END.matcher(text).results().toList();
        List<Boolean> opens = marks.stream().map(mark -> headingFollows(text, mark.end())).toList();
        Section ours = null;
        for (int i = 0; i < marks.size(); i++) {
            if (!opens.get(i)) {
                continue;
            }
            if (i + 1 == marks.size() || opens.get(i + 1)) {
                return Section.UNCLEAR;
            }
            if (ours == null) {
                ours = new Section(marks.get(i).start(), marks.get(i + 1).end());
            }
        }
        return ours == null && marks.size() > 1 ? Section.UNCLEAR : ours;
    }

    /**
     * Whether the first line from {@code from} that isn't blank is the section's heading. The blank lines are passed by
     * hand: a repeated group in the pattern would overflow the stack on a long run of them.
     */
    private static boolean headingFollows(String text, int from) {
        int line = from;
        for (int at = from; at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0; at++) {
            if (text.charAt(at) == '\n') {
                line = at + 1;
            }
        }
        return SECTION_HEADING.matcher(text).region(line, text.length()).lookingAt();
    }

    private static String without(String text, Section section) {
        return text.substring(0, section.start()) + text.substring(section.end());
    }

    /** How the person's own lines in a file end (ours aside), so that what is added ends the same way. */
    private static String lineEnd(String theirs) {
        return theirs.contains("\r\n") ? "\r\n" : "\n";
    }

    /** Writes what is left of a file after taking ours out; nothing left: the file goes (its .bak holds it). */
    private boolean writeOrDelete(Path file, String content) {
        if (!content.isEmpty() && !content.equals("\uFEFF")) {
            return writeWithBackup(file, content);
        }
        try {
            keepCopy(file);
            Files.delete(file);
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Writes UTF-8 when the content differs; the previous version is kept as {@code <file>.bak}. */
    private boolean writeWithBackup(Path file, String content) {
        try {
            if (Files.exists(file)) {
                if (Files.readString(file, StandardCharsets.UTF_8).equals(content)) {
                    return false;
                }
                keepCopy(file);
            } else {
                Files.createDirectories(file.toAbsolutePath().getParent());
            }
            if (holdsKeys(file)) {
                replace(file, content); // other tools' servers and keys: never half written
            } else {
                Files.writeString(file, content, StandardCharsets.UTF_8);
            }
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The settings files that can hold other servers' keys. */
    private boolean holdsKeys(Path file) {
        return file.equals(copilotFolder.resolve(COPILOT_CONFIG)) || file.equals(codexFolder.resolve(CODEX_CONFIG))
                || file.equals(geminiFolder.resolve(GEMINI_SETTINGS));
    }

    /** Replaces {@code file}'s text. A linked file stays a link: what it leads to is replaced. */
    private static void replace(Path file, String content) throws IOException {
        Path target = Files.exists(file) ? file.toRealPath() : file.toAbsolutePath();
        putInPlace(target, Files.exists(target) ? target : null,
                StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(content)));
    }

    /** Keeps {@code file} as it is now in {@code <file>.bak}, for no more people to read than the file. */
    private static void keepCopy(Path file) throws IOException {
        putInPlace(file.toAbsolutePath().resolveSibling(file.getFileName() + ".bak"), file,
                ByteBuffer.wrap(Files.readAllBytes(file)));
    }

    /**
     * Writes a new file beside {@code target}, with the access list of {@code original} (null: none to follow), and
     * moves it over the target: a full disk, a refused access list or a stopped setup leaves what was there, never a
     * part of the new content.
     */
    private static void putInPlace(Path target, Path original, ByteBuffer content) throws IOException {
        Path beside = Files.createTempFile(target.getParent(), target.getFileName() + ".", ".tmp");
        try {
            fill(beside, original, content);
            try {
                Files.move(beside, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(beside, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(beside); // nothing to delete once it was moved
        }
    }

    /**
     * Fills {@code target}, a file just made, after giving it the access list of {@code original} (null: none to
     * follow). On Windows a new file gets its folder's list, which can let more people read keys than could read the
     * file they are from.
     */
    private static void fill(Path target, Path original, ByteBuffer content) throws IOException {
        // opened first: an access list that forbids writing doesn't stop what is open already
        try (FileChannel out = FileChannel.open(target, StandardOpenOption.WRITE)) {
            if (original != null) {
                copyAccess(original, target);
            }
            while (content.hasRemaining()) {
                out.write(content);
            }
        }
    }

    private static void copyAccess(Path from, Path to) throws IOException {
        PosixFileAttributeView posix = Files.getFileAttributeView(from, PosixFileAttributeView.class);
        if (posix != null) {
            Files.setPosixFilePermissions(to, posix.readAttributes().permissions());
        } else if (Files.getFileStore(from).supportsFileAttributeView(AclFileAttributeView.class)) {
            Files.getFileAttributeView(to, AclFileAttributeView.class)
                    .setAcl(Files.getFileAttributeView(from, AclFileAttributeView.class).getAcl());
        }
    }

    /** A link to a file that isn't there reads as no file: writing would put a file of ours in the link's place. */
    private static boolean leadsNowhere(Path file) {
        return Files.isSymbolicLink(file) && !Files.exists(file);
    }

    private static boolean sameFile(Path one, Path other) {
        try {
            return Files.exists(one) && Files.exists(other) && Files.isSameFile(one, other);
        } catch (IOException e) {
            return false; // said when it can't be read or written
        }
    }

    /** Claude Code instructions: integrations/claude-code/CLAUDE.md, copied into the app at build time. */
    static String claudeInstructions() {
        return resource("/integrations/claude-code/CLAUDE.md");
    }

    /**
     * Copilot instructions: mcp/copilot-instructions-template.md with its own heading, asking backup_prompt for
     * Copilot's source, copilot-mcp, so that Import from VS Code knows Copilot's chats from other tools' (see
     * ChatService.COPILOT). The template names no source: it is for Cursor, Gemini and AGENTS.md as well.
     */
    static String copilotInstructions() {
        return instructions("copilot-mcp", "Copilot's");
    }

    /** The same for Codex's AGENTS.md. */
    static String codexInstructions() {
        return instructions("codex-mcp", "Codex's");
    }

    /** The same for Gemini CLI's GEMINI.md. */
    static String geminiInstructions() {
        return instructions("gemini-cli-mcp", "Gemini CLI's");
    }

    private static String instructions(String source, String whose) {
        String template = resource("/integrations/mcp/copilot-instructions-template.md");
        String named = template.replaceFirst("(?m)^(- `model`: [^\\r\\n]*)(\\r?\\n)",
                "$1$2- `source`: `" + source + "` (so PromptBackup knows the chat is " + whose + ")$2");
        if (named.equals(template)) {
            throw new IllegalStateException("The instructions template no longer lists backup_prompt's `model`");
        }
        return named.replaceFirst("^# [^\\n]*\\n",
                Matcher.quoteReplacement("# Prompt Backup (MCP server `prompt-backup`)\n"));
    }

    private static String resource(String name) {
        try (InputStream in = Integrations.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("Missing resource " + name + " (build with mvn package)");
            }
            // LF, whatever the build's checkout made of it: a file gets its own line ending when it is written
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
