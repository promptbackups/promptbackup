package com.kvn.promptstore.setup;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * One-off tasks for installers, run with the app's own Java instead of starting the server:
 *
 * <pre>
 * java -jar prompt-store.war setup integrations [--server http://localhost:18080] [--remove] [--all] [--log]
 *                                               [--installer] [--home DIR] [--no-claude-mcp]
 *                                               [--remove --only ITEM[,ITEM]]
 * java -jar prompt-store.war setup database --port 18432 --superuser postgres --superuser-password-file F
 *                                           --user promptbackup --password-file F --database promptbackup [--host H]
 * </pre>
 *
 * {@code integrations} connects the AI tools of the current user ({@link Integrations}). Installers
 * pass {@code --installer}: the install then records (per user) what it added, and {@code --remove --installer} removes
 * only that - settings that were there before PromptBackup was installed stay. Without it, {@code --remove} removes all.
 *
 * {@code database} creates the app's role and database in the bundled PostgreSQL ({@link DatabaseSetup}). Passwords
 * are read from files so they never appear on a command line. Exit code 0 on success.
 */
public final class SetupCli {

    private static final Set<String> FLAGS = Set.of("--remove", "--all", "--no-claude-mcp", "--log", "--installer");
    /** Per user: what an installer's {@code setup integrations --installer} added (one {@link Integrations.Item} a line). */
    private static final String RECORD = "integrations-added.txt";

    private SetupCli() {
    }

    public static boolean handles(String[] args) {
        return args.length > 0 && "setup".equals(args[0]);
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length < 2) {
            err.println("Usage: setup integrations|database [options]  (see SetupCli)");
            return 2;
        }
        try {
            Map<String, String> o = options(args);
            return switch (args[1]) {
                case "integrations" -> integrations(o, out);
                case "database" -> database(o, out);
                default -> {
                    err.println("Unknown setup task: " + args[1]);
                    yield 2;
                }
            };
        } catch (Exception e) {
            err.println("Setup " + args[1] + " failed: " + e.getMessage());
            return 1;
        }
    }

    private static int integrations(Map<String, String> o, PrintStream out) throws IOException {
        String sandbox = o.get("--home");
        Path home = Path.of(sandbox != null ? sandbox : System.getProperty("user.home")).toAbsolutePath();
        Path appData = sandbox != null ? home.resolve("AppData").resolve("Roaming") : env("APPDATA", home.resolve("AppData").resolve("Roaming"));
        Path localAppData = sandbox != null ? home.resolve("AppData").resolve("Local") : env("LOCALAPPDATA", home.resolve("AppData").resolve("Local"));
        // a sandbox home has its own folders for Copilot, Codex and Gemini, never the ones this person's variables name
        Path copilotFolder = copilotFolder(sandbox != null ? null : System.getenv("COPILOT_HOME"), home);
        Path codexFolder = codexFolder(sandbox != null ? null : System.getenv("CODEX_HOME"), home);
        Path geminiFolder = geminiFolder(sandbox != null ? null : System.getenv("GEMINI_CLI_HOME"), home);
        Integrations integrations = new Integrations(home, appData, localAppData, copilotFolder, codexFolder,
                geminiFolder, o.getOrDefault("--server", "http://localhost:18080"), o.containsKey("--all"),
                !o.containsKey("--no-claude-mcp"), bridgeCommand(System.getProperty("java.home"),
                        System.getProperty("java.class.path"), File.separatorChar == '\\'),
                command -> exec(command, home));
        boolean remove = o.containsKey("--remove");
        boolean installer = o.containsKey("--installer");
        Set<Integrations.Item> only = o.containsKey("--only") ? items(o.get("--only")) : null;
        if (only != null && !remove) {
            throw new IllegalArgumentException("--only goes with --remove");
        }
        Path record = localAppData.resolve("PromptBackup").resolve(RECORD);
        Integrations.Report report;
        Set<Integrations.Item> recorded = installer ? readRecord(record) : Set.of();
        if (only != null) { // e.g. the session hook taking itself out: the rest stays, and so does its record
            report = integrations.remove(only);
            // while something is left to do by hand, it stays recorded for the uninstall to try again
            if (installer && Files.exists(record) && report.todo().isEmpty()) {
                Set<Integrations.Item> rest = EnumSet.noneOf(Integrations.Item.class);
                rest.addAll(recorded);
                rest.removeAll(only);
                if (rest.isEmpty()) {
                    Files.delete(record);
                } else {
                    Files.write(record, rest.stream().map(Enum::name).toList(), StandardCharsets.UTF_8);
                }
            }
        } else if (remove) {
            report = installer ? integrations.remove(recorded) : integrations.remove();
            Files.deleteIfExists(record);
        } else {
            report = integrations.install();
            if (installer && !report.added().isEmpty()) { // kept across updates until the uninstall
                Set<Integrations.Item> all = EnumSet.noneOf(Integrations.Item.class);
                all.addAll(recorded);
                all.addAll(report.added());
                Files.createDirectories(record.getParent());
                Files.write(record, all.stream().map(Enum::name).toList(), StandardCharsets.UTF_8);
            }
        }
        List<String> lines = new ArrayList<>();
        report.done().forEach(d -> lines.add("done: " + d));
        if (report.sessionHook() != null && startKeeping(report.sessionHook(), o.getOrDefault("--server",
                "http://localhost:18080"), sandbox) && report.added().contains(Integrations.Item.CLAUDE_SESSION_HOOK)) {
            lines.add("done: Claude Code: the sessions still on this PC are being kept now, in the background");
        }
        report.todo().forEach(t -> lines.add("to do: " + t));
        if (only != null) {
            // said above, or nothing was there to remove
        } else if (remove && installer && recorded.isEmpty()) {
            lines.add("Claude Code / Copilot / Claude Desktop / Codex CLI / Gemini CLI settings left alone: "
                    + "PromptBackup's install did not add them (they were there before).");
        } else if (!remove && report.tools().isEmpty()) {
            lines.add("No Claude Code, VS Code, IntelliJ Copilot, Claude Desktop, Codex CLI or Gemini CLI settings found "
                    + "for " + home + " - nothing to connect (run this again after installing one; --all sets them up "
                    + "anyway).");
        } else if (report.done().isEmpty() && report.todo().isEmpty()) {
            lines.add(remove ? "Nothing to remove." : "Everything was already set up (" + String.join(", ", report.tools()) + ").");
        } else if (!remove) {
            lines.add("Next: restart Claude Code, Codex CLI and Gemini CLI / reload VS Code (Developer: Reload Window) / "
                    + "restart IntelliJ / quit Claude Desktop (from its icon by the clock) and open it again.");
        }
        lines.forEach(out::println);
        if (o.containsKey("--log")) { // the installer runs this hidden: keep the result where the user can find it
            Path log = localAppData.resolve("PromptBackup").resolve("setup-integrations.log");
            Files.createDirectories(log.getParent());
            Files.writeString(log, "---- " + java.time.LocalDateTime.now().withNano(0) + (remove ? " remove" : " install")
                    + "\n" + String.join("\n", lines) + "\n", StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
        }
        // the session hook, which calls --only, reads 0 as "taken out"
        return only != null && !report.todo().isEmpty() ? 1 : 0;
    }

    /** Copilot's folder: what {@code COPILOT_HOME} names, else {@code ~/.copilot}. */
    static Path copilotFolder(String copilotHome, Path home) {
        return namedFolder(copilotHome, home.resolve(".copilot"));
    }

    /** Codex's folder: what {@code CODEX_HOME} names, else {@code ~/.codex}. */
    static Path codexFolder(String codexHome, Path home) {
        return namedFolder(codexHome, home.resolve(".codex"));
    }

    /** Gemini CLI's folder: {@code .gemini}, which it makes in what {@code GEMINI_CLI_HOME} names or in the home folder. */
    static Path geminiFolder(String geminiHome, Path home) {
        return namedFolder(geminiHome, home).resolve(".gemini");
    }

    /**
     * The folder a tool's variable names by its full path, else {@code usual}. A value that is no full path is not
     * followed: what it means would depend on where the tool is started.
     */
    private static Path namedFolder(String value, Path usual) {
        if (value != null && !value.isBlank()) {
            try {
                Path folder = Path.of(value);
                if (folder.isAbsolute()) {
                    return folder;
                }
            } catch (InvalidPathException e) {
                // no path at all, e.g. one written in quotes: it must not stop the rest of the setup
            }
        }
        return usual;
    }

    /**
     * How Claude Desktop starts the stdio bridge: this Java and this app file ({@code java -jar <app> mcp-stdio}). Null
     * when not run as {@code java -jar <existing .war/.jar>} (a build or an IDE has a class path instead).
     */
    static List<String> bridgeCommand(String javaHome, String classPath, boolean windows) {
        if (javaHome == null || classPath == null || classPath.contains(File.pathSeparator)
                || !classPath.matches("(?i).+\\.(war|jar)")) {
            return null;
        }
        Path app = Path.of(classPath).toAbsolutePath();
        if (!Files.isRegularFile(app)) {
            return null;
        }
        Path java = Path.of(javaHome).resolve("bin").resolve(windows ? "java.exe" : "java");
        return List.of(java.toString(), "-jar", app.toString(), StdioBridge.COMMAND);
    }

    /**
     * Starts the hand-over of the sessions still on this PC: the session hook's own script, as Claude Code would run it
     * but with {@code -TurnOn} (keeping is on again, and PromptBackup may still be starting). It returns at once and
     * goes on hidden. {@code home}: the sandbox home of {@code --home}, whose sessions it then reads. False when it
     * couldn't be started (the next session's hook catches up).
     */
    private static boolean startKeeping(String script, String server, String home) {
        List<String> command = new ArrayList<>(List.of("powershell.exe", "-NoProfile", "-NonInteractive",
                "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-File", script, "-Server", server, "-TurnOn"));
        if (home != null) {
            command.addAll(List.of("-HomeDir", Path.of(home).toAbsolutePath().toString()));
        }
        try {
            Process process = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            process.getOutputStream().close(); // nothing on its input: it reads it to the end, like the hook's
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** {@code --only}: item names, separated by commas. */
    private static Set<Integrations.Item> items(String names) {
        Set<Integrations.Item> items = EnumSet.noneOf(Integrations.Item.class);
        for (String name : names.split(",")) {
            try {
                items.add(Integrations.Item.valueOf(name.strip()));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("--only " + name.strip() + ": not something the setup adds (one of "
                        + java.util.Arrays.toString(Integrations.Item.values()) + ")");
            }
        }
        return items;
    }

    /** The items an installer's install recorded; empty when there is no record (unknown names are skipped). */
    private static Set<Integrations.Item> readRecord(Path record) throws IOException {
        Set<Integrations.Item> items = EnumSet.noneOf(Integrations.Item.class);
        if (Files.exists(record)) {
            for (String line : Files.readAllLines(record, StandardCharsets.UTF_8)) {
                try {
                    items.add(Integrations.Item.valueOf(line.strip()));
                } catch (IllegalArgumentException e) {
                    // a name from another version: nothing of ours to remove for it
                }
            }
        }
        return items;
    }

    private static int database(Map<String, String> o, PrintStream out) throws Exception {
        List<String> done = DatabaseSetup.run(o.getOrDefault("--host", "127.0.0.1"), Integer.parseInt(required(o, "--port")),
                required(o, "--superuser"), secret(required(o, "--superuser-password-file")), required(o, "--user"),
                secret(required(o, "--password-file")), required(o, "--database"));
        done.forEach(d -> out.println("done: " + d));
        return 0;
    }

    private static Map<String, String> options(String[] args) {
        Map<String, String> o = new HashMap<>();
        for (int i = 2; i < args.length; i++) {
            String name = args[i];
            if (FLAGS.contains(name)) {
                o.put(name, "true");
            } else if (name.startsWith("--") && i + 1 < args.length) {
                o.put(name, args[++i]);
            } else {
                throw new IllegalArgumentException("Unexpected argument " + name);
            }
        }
        return o;
    }

    private static String required(Map<String, String> o, String name) {
        String value = o.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    /** First line of a password file (UTF-8, BOM and line break ignored). */
    private static String secret(String file) throws IOException {
        String text = Files.readString(Path.of(file), StandardCharsets.UTF_8).replace("﻿", "");
        int nl = text.indexOf('\n');
        return (nl < 0 ? text : text.substring(0, nl)).strip();
    }

    private static Path env(String name, Path fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : Path.of(value);
    }

    /**
     * Runs {@code command} in the user's home folder: the {@code claude} CLI reads the MCP servers of the folder it
     * runs in (a project's .mcp.json, local entries), which must not depend on where the installer was started.
     */
    private static Integrations.Commands.Result exec(List<String> command, Path home) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(new ArrayList<>(command)).redirectErrorStream(true);
        if (Files.isDirectory(home)) {
            builder.directory(home.toFile());
        }
        Process process = builder.start();
        process.getOutputStream().close();
        // read the output on its own thread: a command that never closes it must not block the time limit
        java.util.concurrent.FutureTask<byte[]> output = new java.util.concurrent.FutureTask<>(
                () -> process.getInputStream().readAllBytes());
        Thread.ofPlatform().daemon().name("setup-command-output").start(output);
        try {
            if (!process.waitFor(90, TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                return new Integrations.Commands.Result(124, "did not finish within 90 seconds and was stopped");
            }
            byte[] bytes;
            try {
                bytes = output.get(10, TimeUnit.SECONDS); // a child it started may still hold the output open
            } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e) {
                bytes = new byte[0];
            }
            return new Integrations.Commands.Result(process.exitValue(), new String(bytes, StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("interrupted", e);
        }
    }
}
