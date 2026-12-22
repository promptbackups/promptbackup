package com.kvn.promptstore.chatimport;

import com.kvn.promptstore.workspace.WorkspaceService;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a VS Code storage folder's {@code workspace.json} says about the window its Copilot chats came from:
 * {@code {"folder": uri}} for a folder, {@code {"workspace": uri}} for a .code-workspace file (VS Code writes the URI
 * with a lower-case drive and percent-escapes, e.g. {@code file:///c%3A/work/shop}). Chats go to the workspace named
 * after the folder's last part, the rule the Claude Code import follows too, so one project lands in one workspace
 * whichever AI tool it was used with.
 */
final class VsCodeFolder {

    /** The workspace for the chats of an untitled multi-root workspace (VS Code keeps those under Workspaces). */
    static final String UNTITLED = "Untitled workspace";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern URI = Pattern.compile("^([a-z][\\w+.-]*)://([^/]*)(/.*)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DRIVE = Pattern.compile("[A-Za-z]:");
    private static final Pattern DRIVE_PATH = Pattern.compile("^/([A-Za-z]):(/.*)?$");
    private static final String WORKSPACE_FILE = ".code-workspace";
    private static final String AGENTS_FILE = "agent-sessions.code-workspace";

    private VsCodeFolder() {
    }

    /**
     * The project of a storage folder. {@code name}: the workspace for its chats (null when none can be told, e.g. a
     * window opened on a drive); {@code path}: the folder on this PC, for a local folder; {@code identity}: the same
     * for every storage folder VS Code made for one folder or workspace file (it makes a new one when a folder is
     * renamed, moved or cloned again); {@code agents}: the Agents window, whose chats each name their own folder.
     */
    record Project(String name, String path, String identity, boolean agents) {
    }

    /** The project a workspace.json names; null when the text isn't one (missing, damaged or of another shape). */
    static Project read(String workspaceJson) {
        if (workspaceJson == null) {
            return null;
        }
        String text = workspaceJson.startsWith("\uFEFF") ? workspaceJson.substring(1) : workspaceJson;
        JsonNode meta;
        try {
            meta = JSON.readTree(text);
        } catch (JacksonException e) {
            return null;
        }
        if (meta == null || !meta.isObject()) {
            return null;
        }
        boolean folder = meta.path("folder").isString();
        String uri = folder ? meta.get("folder").stringValue()
                : meta.path("workspace").isString() ? meta.get("workspace").stringValue() : null;
        Matcher m = uri == null ? null : URI.matcher(uri.strip());
        if (m == null || !m.matches()) {
            return null;
        }
        String scheme = m.group(1).toLowerCase(Locale.ROOT);
        String authority = decode(m.group(2));
        List<String> parts = parts(m.group(3));
        String path = "/" + String.join("/", parts);
        String identity = scheme + "://" + authority + path;
        if ("file".equals(scheme)) {
            identity = identity.toLowerCase(Locale.ROOT);
        }
        String last = parts.isEmpty() ? null : parts.getLast();
        if (folder) {
            return new Project(usable(last), "file".equals(scheme) ? localPath(authority, path) : null, identity,
                    false);
        }
        if ("workspace.json".equals(last) && parts.size() >= 3
                && "workspaces".equalsIgnoreCase(parts.get(parts.size() - 3))) {
            return new Project(UNTITLED, null, identity, false);
        }
        if (last != null && last.equalsIgnoreCase(AGENTS_FILE)) {
            return new Project(null, null, identity, true);
        }
        String name = last != null && last.toLowerCase(Locale.ROOT).endsWith(WORKSPACE_FILE)
                ? last.substring(0, last.length() - WORKSPACE_FILE.length()) : last;
        return new Project(usable(name), null, identity, false);
    }

    /**
     * The folder's name for a working directory a chat gives (the Agents window): a URI or a path, as written; null
     * for a drive, a root or nothing.
     */
    static String nameOf(String uriOrPath) {
        if (uriOrPath == null || uriOrPath.isBlank()) {
            return null;
        }
        Matcher m = URI.matcher(uriOrPath.strip());
        if (m.matches()) {
            List<String> parts = parts(m.group(3));
            return parts.isEmpty() ? null : usable(parts.getLast());
        }
        String[] parts = uriOrPath.strip().split("[\\\\/]+");
        return parts.length == 0 ? null : usable(parts[parts.length - 1]);
    }

    /** The path's parts, each decoded, without empty ones. */
    private static List<String> parts(String path) {
        List<String> parts = new ArrayList<>();
        if (path != null) {
            for (String part : path.split("/")) {
                if (!part.isEmpty()) {
                    parts.add(decode(part));
                }
            }
        }
        return parts;
    }

    /** A name a workspace can have: not blank, not a drive, not longer than a workspace name may be. */
    private static String usable(String name) {
        if (name == null || name.isBlank() || DRIVE.matcher(name.strip()).matches()
                || name.length() > WorkspaceService.MAX_NAME) {
            return null;
        }
        return name;
    }

    /** "/c:/work/shop" as Windows writes it ("C:\work\shop"); a share keeps its server; other paths stay. */
    private static String localPath(String authority, String path) {
        Matcher drive = DRIVE_PATH.matcher(path);
        if (!authority.isEmpty()) {
            return "\\\\" + authority + path.replace('/', '\\');
        }
        if (drive.matches()) {
            String rest = drive.group(2) == null ? "\\" : drive.group(2).replace('/', '\\');
            return drive.group(1).toUpperCase(Locale.ROOT) + ":" + rest;
        }
        return path;
    }

    /** Percent-escapes decoded as UTF-8 ("%20" a space; "+" stays a plus); a broken escape is kept as it is. */
    static String decode(String text) {
        if (text.indexOf('%') < 0) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        ByteArrayOutputStream escaped = new ByteArrayOutputStream();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int hi = c == '%' && i + 2 < text.length() ? hex(text.charAt(i + 1)) : -1;
            int lo = hi >= 0 ? hex(text.charAt(i + 2)) : -1;
            if (hi >= 0 && lo >= 0) {
                escaped.write(hi * 16 + lo); // the bytes of one character can take several escapes
                i += 2;
            } else {
                out.append(escaped.toString(StandardCharsets.UTF_8)).append(c);
                escaped.reset();
            }
        }
        return out.append(escaped.toString(StandardCharsets.UTF_8)).toString();
    }

    private static int hex(char c) {
        return Character.digit(c, 16);
    }
}
