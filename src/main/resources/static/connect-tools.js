// Connect your AI tool: where each tool keeps its MCP settings, the instruction that makes it save every turn, and how
// to check it. This is the one source of these settings: the app's page draws it (app.js), so does the cloud account
// page with a new token (cloud-static/tool-guide.js), the ready-made files under integrations/ must match it
// (scripts/test-markdown.js) and docs/connect-ai-tools.md explains it. Pure functions with no dependencies and no
// network, so any page that knows the server's address can use it.
//
//   connectGuide(id, { server, token, serverName, windowsSetup }) -> { id, name, source,
//       tested: { connected, label, detail }, settings: [{ title, where, language, text, file?, warning? }],
//       instruction: { where, language, text }, merge: { settings, instruction }, check: [], notes: [],
//       files: [{ path, text }], noToken? }
//
// In where, merge, check and notes, `backticks` mark code; `text` is what gets copied, exactly. merge says how to add
// the settings and the instruction to files that already exist (settings: '' where nothing is pasted into a file).
// windowsSetup: the Windows setup installed the server (/actuator/info); it is named only when the address is this
// computer's too, since it connects the tools of the computer the app is on.
//
// With a token the settings send it as `Authorization: Bearer`, in a form the tool's documentation or source shows
// (sources: docs/adr/0017-token-settings.md). A tool with none has `noToken`, which says so, and no settings. The token
// is only ever in `text`: never in an address or an install link, and such a block carries a `warning`.

export const SERVER_NAME = 'prompt-backup';
/** The name for a server that asks for a token (the cloud account): it stands beside the desktop app's own. */
export const CLOUD_SERVER_NAME = 'prompt-backup-cloud';
/** The variable a tool reads the token from. Gemini CLI reads one with TOKEN, KEY or AUTH in its name as empty. */
export const TOKEN_VARIABLE = 'PROMPTBACKUP_PAT';

const TESTED_ON = '23 December 2026';
const FROM_DOCUMENTATION = 'These settings come from the tool’s documentation or source code.';
const FILE_WARNING = 'This file holds your token: never commit or share it.';
const VALUE_WARNING = 'This holds your token: never share it, or commit a file it is saved in.';
// each block is a whole file: said beside it, so that pasting one does not wipe what a file already holds
const KEEP_SETTINGS = 'If the file already exists, add this entry to it; don’t replace the file.';
const KEEP_SETTINGS_FIELD = 'If there are settings there already, add this entry to them; don’t replace them.';
const KEEP_INSTRUCTION = 'If you already have an instruction file, add this to it instead of replacing it or starting '
    + 'another: a new `AGENTS.md` or `CLAUDE.md` can hide the one in use.';
const KEEP_INSTRUCTION_FIELD = 'If there are instructions there already, add this after them; don’t replace them.';
// Neovim, Warp and Goose all read this file
const SHARED_INSTRUCTION = 'Other tools read `~/.agents/AGENTS.md` too. Keep one PromptBackup instruction in it: with two, '
    + 'chats may be saved twice.';
/** Where the Windows setup puts the app: Claude Desktop's own bridge lives there. */
const INSTALLED = 'C:\\Program Files\\PromptBackup';
const THIS_COMPUTER = new Set(['localhost', '127.0.0.1', '[::1]']);
/** What a token and a server name may hold: they go into shell commands and settings files as they are. */
const TOKEN = /^[\w.~+/=-]+$/;
const NAME = /^[\w-]+$/;

const json = value => JSON.stringify(value, null, 2);

/** The server as the settings need it: its address, the headers a token needs, whether it is plain http elsewhere. */
function target(server, token, serverName, windowsSetup) {
    const address = new URL(server);
    if (address.protocol !== 'http:' && address.protocol !== 'https:') throw new TypeError(`Not a web address: ${server}`);
    if (token && !TOKEN.test(token)) throw new TypeError('Not a token');
    if (!NAME.test(serverName)) throw new TypeError(`Not a server name: ${serverName}`);
    const base = `${address.origin}${address.pathname}`.replace(/\/+$/, '');
    return {
        name: serverName,
        base,
        url: `${base}/mcp`,
        token,
        bearer: `Bearer ${token}`,
        // plain http to another computer: mcp-remote refuses it unless told, and Kiro does not allow it
        plainElsewhere: address.protocol === 'http:' && !THIS_COMPUTER.has(address.hostname),
        setupHere: Boolean(windowsSetup) && !token && THIS_COMPUTER.has(address.hostname),
        // what Claude's connectors, called from Anthropic's servers, can reach
        secureElsewhere: address.protocol === 'https:' && !THIS_COMPUTER.has(address.hostname),
    };
}

/**
 * The bridge for tools that only start programs. Pinned, as it is given the token: npx would otherwise run whatever was
 * published last.
 */
const MCP_REMOTE = 'mcp-remote@0.21.1';
const remoteArgs = c => ['-y', MCP_REMOTE, c.url, ...(c.plainElsewhere ? ['--allow-http'] : [])];

/** The same as a settings entry. No space after the header's colon: some tools split an argument at spaces. */
function remoteEntry(c) {
    if (!c.token) return { command: 'npx', args: remoteArgs(c) };
    return { command: 'npx', args: [...remoteArgs(c), '--header', 'Authorization:${AUTH_HEADER}'],
        env: { AUTH_HEADER: c.bearer } };
}

/** A JSON settings block: {[list]: {[server name]: entry}}. */
const jsonBlock = (c, list, entry, { title, where, file }) =>
    ({ title, where, language: 'json', file, text: json({ [list]: { [c.name]: entry } }) });

/** The header that carries a token, or a variable holding one, as settings entries write it. */
const headers = value => ({ headers: { Authorization: value } });

/**
 * A block of Codex's config.toml, with the line that names or holds the token if there is one. No # comment: the Windows
 * setup leaves a config.toml that holds one as it is.
 */
const codexToml = (c, { title, line }) => ({ title, language: 'toml', file: '.codex/config.toml',
    where: '`%USERPROFILE%\\.codex\\config.toml` (`~/.codex/config.toml`).',
    text: [`[mcp_servers.${c.name}]`, `url = ${JSON.stringify(c.url)}`, ...(line ? [line] : [])].join('\n') });

/** A block of OpenCode's opencode.json, which keeps servers under mcp.servers. */
const openCodeBlock = (c, entry, { title, where }) => ({ title, where, language: 'json', file: 'opencode.json',
    text: json({ $schema: 'https://opencode.ai/config.json', mcp: { servers: { [c.name]: entry } } }) });

/** A block of Kilo Code's kilo.jsonc, which keeps servers directly under mcp. */
const kiloBlock = (c, more, { title, where }) => ({ title, where, language: 'json', file: 'kilo.jsonc',
    text: json({ mcp: { [c.name]: { type: 'remote', url: c.url, ...more, enabled: true } } }) });

/** Goose's config.yaml, which calls servers extensions. headers: what follows the key. */
const gooseYaml = (c, sent) => ({ title: 'Add to config.yaml', language: 'yaml', file: 'config.yaml',
    where: '`%APPDATA%\\Block\\goose\\config\\config.yaml` (`~/.config/goose/config.yaml`). If it has `extensions:` '
        + 'already, add only the part below that line.',
    text: ['extensions:', `  ${c.name}:`, '    type: streamable_http', `    name: ${c.name}`, '    enabled: true',
        `    uri: ${JSON.stringify(c.url)}`, `    headers:${sent.startsWith('\n') ? '' : ' '}${sent}`, '    env_keys: []',
        '    envs: {}', '    timeout: 300'].join('\n') });

/** The line of Crush's crushrc, a script. In double quotes it reads a $VARIABLE. */
const crushLine = (c, title, sent) => ({ title, language: 'text', file: 'crushrc',
    where: '`%USERPROFILE%\\.config\\crush\\crushrc` (`~/.config/crush/crushrc`).',
    text: `mcp add ${c.name} --type http --url "${c.url}"${sent ? ` --header Authorization "${sent}"` : ''}` });

/** mcp.el's list of servers in an Emacs init file. */
const emacsBlock = (c, sent = '') => ({ title: 'Add to your init file', language: 'elisp', file: 'prompt-backup.el',
    where: '`~/.emacs.d/init.el`, or the init file you use. If it sets `mcp-hub-servers` already, add the server to that '
        + 'list.',
    text: ['(use-package mcp', '  :ensure t', '  :after gptel', '  :custom (mcp-hub-servers',
        `           '((${JSON.stringify(c.name)} . (:url ${JSON.stringify(c.url)}${sent}))))`, "  :config (require 'mcp-hub)",
        '  :hook (after-init . mcp-hub-start-all-server))', '', "(require 'gptel-integrations)"].join('\n') });

/** For a tool that reads the token from the environment: the two blocks that put it there. */
const setVariable = (c, title = 'Save the token in a variable') => [
    { title: `${title}: Windows`, language: 'shell',
        where: 'In a terminal, once. Every program you start afterwards can read it, so restart your AI tool. After you '
            + 'revoke the token, delete the variable: search Windows for “environment variables”.',
        text: `setx ${TOKEN_VARIABLE} "${c.token}"` },
    { title: `${title}: macOS and Linux`, language: 'shell', inFile: true,
        where: 'Add this line to your shell profile, such as `~/.zshrc` or `~/.bashrc`, then start your AI tool from a '
            + 'new terminal. Every program started there can read it. Remove the line after you revoke the token.',
        text: `export ${TOKEN_VARIABLE}="${c.token}"` },
];

/**
 * The tools, in the order of docs/connect-ai-tools.md. id is also the tool's folder under integrations/; source is what
 * its chats are saved as. connected: the tool itself reported a connection in a test (the guide's table).
 */
const TOOLS = [
    {
        id: 'claude-code', name: 'Claude Code', source: 'claude-code-mcp', connected: true,
        detail: 'On 30 December 2026, Claude Code 2.1.358 with this page’s .mcp.json and instruction saved 3 of 3 turns '
            + 'byte for byte.',
        settings: c => [
            { title: 'Run this command', language: 'shell',
                where: 'In a terminal. It is saved in `%USERPROFILE%\\.claude.json` (macOS and Linux: `~/.claude.json`), '
                    + 'for all your projects.',
                text: `claude mcp add --scope user --transport http ${c.name} ${c.url}` },
            jsonBlock(c, 'mcpServers', { type: 'http', url: c.url }, { title: 'Or, for one project only',
                where: '`.mcp.json` in the project’s root folder.', file: '.mcp.json' }),
        ],
        signedIn: c => [
            { title: 'Run this command, for all your projects', language: 'shell',
                where: 'In a terminal. It saves the token in `%USERPROFILE%\\.claude.json` (macOS and Linux: '
                    + '`~/.claude.json`).',
                text: `claude mcp add --scope user --transport http ${c.name} ${c.url} `
                    + `--header "Authorization: ${c.bearer}"` },
            ...setVariable(c, 'Or, for a project’s `.mcp.json`, first save the token in a variable'),
            jsonBlock(c, 'mcpServers', { type: 'http', url: c.url, ...headers(`Bearer \${${TOKEN_VARIABLE}}`) }, {
                title: 'Then add it to `.mcp.json` in your project',
                where: '`.mcp.json` in the project’s root folder. It holds no token, so it can be committed.',
                file: '.mcp.json' }),
        ],
        where: '`%USERPROFILE%\\.claude\\CLAUDE.md` (macOS and Linux: `~/.claude/CLAUDE.md`), or `CLAUDE.md` in the '
            + 'project.',
        check: '`claude mcp list` shows `✔ Connected`. With the project’s `.mcp.json` it shows `Pending approval` '
            + 'until you approve the server: run `claude` in that folder and approve it when asked. Inside Claude Code, '
            + 'type `/mcp`.',
        notes: c => [
            ...(c.setupHere ? ['The Windows setup does all of this: run PromptBackup - Connect AI tools from the Start '
                + 'menu.'] : []),
            `No approval prompts: add \`"mcp__${c.name}"\` to \`permissions.allow\` in \`~/.claude/settings.json\`.`,
        ],
    },
    {
        id: 'claude-desktop', name: 'Claude Desktop', source: 'claude-desktop-mcp', workspace: 'claude-desktop',
        detail: 'The app itself was not tried: only its two bridges listed PromptBackup’s tools.',
        settings: c => {
            const open = '`Settings → Developer → Edit Config` opens `claude_desktop_config.json`.';
            const remote = jsonBlock(c, 'mcpServers', remoteEntry(c), {
                title: 'Docker, Kubernetes, macOS, Linux, or Windows without the setup',
                where: `${open} Needs Node.js.`, file: 'claude_desktop_config.json' });
            return [jsonBlock(c, 'mcpServers', {
                command: `${INSTALLED}\\jre\\bin\\java.exe`,
                args: ['-jar', `${INSTALLED}\\prompt-store.war`, 'mcp-stdio', '--server', c.base],
            }, { title: 'Windows, installed with PromptBackup’s setup',
                where: `${open} This is PromptBackup’s own bridge, so Node.js is not needed. Change the folder if you `
                    + 'installed it elsewhere.', file: 'claude_desktop_config.windows-setup.json' }), remote];
        },
        // the app's own bridge sends no token; a connector takes it without any file, where Anthropic can reach us
        signedIn: c => [
            ...(c.secureElsewhere ? [
                { title: 'Add a custom connector', language: 'text',
                    where: 'In Claude Desktop or on claude.ai, open `Customize → Connectors`, then `Add → Add custom '
                        + `connector\`. Name it \`${c.name}\` and give it this address.`,
                    text: c.url },
                { title: 'Give it the request header `authorization`', language: 'text',
                    where: 'In the same dialog, under `Request headers` (it may be under `Advanced`), choose '
                        + '`authorization` and enter this value. If it asks only for a key and adds `Bearer` itself, '
                        + 'enter the part after `Bearer`. Claude stores it and does not show it again. Not on Team and '
                        + 'Enterprise plans: everyone in the organisation would use your token and reach your chats.',
                    text: c.bearer },
            ] : []),
            jsonBlock(c, 'mcpServers', remoteEntry(c), {
                title: c.secureElsewhere ? 'Or add the `mcp-remote` bridge to the settings file'
                    : 'Add the `mcp-remote` bridge to the settings file',
                where: '`Settings → Developer → Edit Config` opens `claude_desktop_config.json`. Needs Node.js.',
                file: 'claude_desktop_config.json' }),
        ],
        where: 'Claude Desktop’s `Settings`, the field for instructions for Claude.',
        instructionFile: 'instructions.md',
        instructionIsField: true,
        check: 'Quit Claude Desktop completely and open it again. Under `+ → Connectors → Manage connectors`, the server '
            + 'lists its tools.',
        notes: c => [
            ...(c.setupHere ? ['The Windows setup adds the server for you: run PromptBackup - Connect AI tools from '
                + 'the Start menu. Add the saving instruction yourself.'] : []),
            'The settings file is in `%APPDATA%\\Claude` (Microsoft Store app: `%LOCALAPPDATA%\\Claude-Data\\<package>`), '
                + 'in `~/Library/Application Support/Claude` on macOS and in `~/.config/Claude` on Linux.',
            'Logs: `%APPDATA%\\Claude\\logs` (macOS: `~/Library/Logs/Claude`).',
            ...(c.token ? [] : ['Do not add it as a custom connector: connectors are called from Anthropic’s servers, '
                + 'which cannot reach your computer.']),
        ],
    },
    {
        id: 'copilot', name: 'GitHub Copilot in VS Code', source: 'copilot-mcp',
        detail: 'The Copilot CLI read these settings in a test, but a connection was not tried.',
        settings: c => [
            jsonBlock(c, 'mcpServers', { type: 'http', url: c.url, tools: ['*'] }, {
                title: 'Copilot’s own file: all projects, and the Copilot CLI',
                where: '`%USERPROFILE%\\.copilot\\mcp-config.json` (`~/.copilot/mcp-config.json`), or `mcp-config.json` '
                    + 'in the folder `COPILOT_HOME` names. Keep your other servers.',
                file: '.copilot/mcp-config.json' }),
            jsonBlock(c, 'servers', { type: 'http', url: c.url }, {
                title: 'VS Code’s own file, for older VS Code',
                where: 'Run `MCP: Open User Configuration` (on Windows, `%APPDATA%\\Code\\User\\mcp.json`), or use '
                    + '`.vscode/mcp.json` in a project.',
                file: '.vscode/mcp.json' }),
        ],
        signedIn: c => {
            const own = (value, title, where) => jsonBlock(c, 'mcpServers',
                { type: 'http', url: c.url, tools: ['*'], ...headers(value) },
                { title, where, file: '.copilot/mcp-config.json' });
            return [
                ...setVariable(c),
                own(`Bearer \${${TOKEN_VARIABLE}}`, 'Then add it to Copilot’s own file',
                    '`%USERPROFILE%\\.copilot\\mcp-config.json` (`~/.copilot/mcp-config.json`), or `mcp-config.json` in '
                        + 'the folder `COPILOT_HOME` names. The Copilot CLI reads it too. Keep your other servers.'),
                own(c.bearer, 'Or put the token in that file itself', 'The same file.'),
                // Copilot's files take no prompts, so this one is for VS Code's own file only
                { title: 'Or, for older VS Code, its own file, which asks for the token', language: 'json',
                    file: '.vscode/mcp.json',
                    where: 'Run `MCP: Open User Configuration`, or use `.vscode/mcp.json` in a project: it holds no token. '
                        + 'This is for VS Code’s deprecated Local harness: Copilot in a current VS Code does not read it.',
                    text: json({
                        inputs: [{ type: 'promptString', id: 'promptbackup-token', description: 'PromptBackup token',
                            password: true }],
                        servers: { [c.name]: { type: 'http', url: c.url,
                            ...headers('Bearer ${input:promptbackup-token}') } },
                    }) },
                { title: 'The token VS Code asks for', language: 'text',
                    where: 'Paste this when VS Code asks for the PromptBackup token, as it first starts the server.',
                    text: c.token },
            ];
        },
        where: '`%USERPROFILE%\\.copilot\\copilot-instructions.md` (`~/.copilot/copilot-instructions.md`) for all '
            + 'projects, or `.github/copilot-instructions.md` in one project.',
        check: '`MCP: List Servers` → the server → `Start`, and use Agent mode. In the Copilot CLI, `copilot mcp list`.',
        notes: c => [
            ...(c.setupHere ? ['The Windows setup does all of this: run PromptBackup - Connect AI tools from the Start '
                + 'menu.'] : []),
            'Keep the source id `copilot-mcp`: Import from VS Code uses it to avoid saving a chat twice.',
        ],
    },
    {
        id: 'visual-studio', name: 'Visual Studio', source: 'copilot-mcp',
        noToken: 'Microsoft’s documentation for Visual Studio shows no way to send a token to a server, and none has been '
            + 'confirmed, so there are no settings for it here. There are settings for GitHub Copilot in VS Code.',
        settings: c => [jsonBlock(c, 'servers', { url: c.url }, {
            title: 'Add to .mcp.json',
            where: '`%USERPROFILE%\\.mcp.json` (all solutions), or `.mcp.json` next to the solution. Needs Visual Studio '
                + '2026, or 2022 version 17.14 or later.',
            file: '.mcp.json' })],
        where: '`%USERPROFILE%\\copilot-instructions.md` (Visual Studio 2026, all solutions), or '
            + '`.github/copilot-instructions.md` with the option for it enabled under `Tools → Options → GitHub → Copilot`.',
        instructionFile: '.github/copilot-instructions.md',
        check: 'In Copilot Chat choose Agent mode and open `Tools`. MCP tools start switched off: switch the server on, '
            + 'and allow `backup_prompt` for all future calls when asked.',
    },
    {
        id: 'cursor', name: 'Cursor (now Grok Build)', source: 'cursor-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url }, {
            title: 'Add to mcp.json',
            where: '`%USERPROFILE%\\.cursor\\mcp.json` (`~/.cursor/mcp.json`) for all projects, or `.cursor/mcp.json` in '
                + 'a project.',
            file: '.cursor/mcp.json' })],
        signedIn: c => {
            const entry = (value, title, where) => jsonBlock(c, 'mcpServers', { url: c.url, ...headers(value) },
                { title, where, file: '.cursor/mcp.json' });
            return [
                ...setVariable(c),
                entry(`Bearer \${env:${TOKEN_VARIABLE}}`, 'Then add it to mcp.json',
                    '`%USERPROFILE%\\.cursor\\mcp.json` (`~/.cursor/mcp.json`) for all projects, or `.cursor/mcp.json` in '
                        + 'a project. It holds no token.'),
                entry(c.bearer, 'Or put the token in mcp.json itself',
                    '`%USERPROFILE%\\.cursor\\mcp.json` (`~/.cursor/mcp.json`), not the one in a project.'),
            ];
        },
        where: '`Customize → Rules` (User Rules, all projects), or `AGENTS.md` in the project, or '
            + '`.cursor/rules/prompt-backup.mdc` with `alwaysApply: true` at the top.',
        instructionFile: '.cursor/rules/prompt-backup.mdc',
        frontMatter: '---\nalwaysApply: true\n---\n\n',
        check: 'Switch the server on under `Customize`. Errors are in the Output panel, `MCP Logs`. The app asks before it '
            + 'uses an MCP tool.',
        notes: () => ['Grok Build’s terminal, `grok`, has settings of its own. It also reads the servers and the instruction '
            + 'you gave Claude Code, so its chats may be listed as Claude Code’s.'],
    },
    {
        id: 'windsurf', name: 'Windsurf (now Devin Desktop)', source: 'windsurf-mcp',
        // for the Devin Local agent: Cascade, and its file under .codeium, was removed on 8 September 2026
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url, transport: 'http' }, {
            title: 'Add to mcp_config.json',
            where: '`%APPDATA%\\devin\\mcp_config.json` (`~/.config/devin/mcp_config.json`), or '
                + '`.devin/mcp_config.json` in a project.',
            file: '.devin/mcp_config.json' })],
        // Devin reads variables in its sign-in fields only, so the token goes in a file kept to this computer
        signedIn: c => [jsonBlock(c, 'mcpServers', { url: c.url, transport: 'http', ...headers(c.bearer) }, {
            title: 'Add to mcp_config.json',
            where: '`%APPDATA%\\devin\\mcp_config.json` (`~/.config/devin/mcp_config.json`), or '
                + '`.devin/mcp_config.local.json` in a project, which git leaves out.',
            file: '.devin/mcp_config.local.json' })],
        where: '`~/.devin/global_rules.md` (all projects), or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`Customize → MCPs` in the Agents window.',
        notes: c => [`To stop the approval prompts, allow \`mcp__${c.name}__*\`.`],
    },
    {
        id: 'codex', name: 'Codex CLI', source: 'codex-mcp',
        detail: 'Codex read these settings in a test, but a connection was not tried.',
        settings: c => [
            { title: 'Run this command', language: 'shell', where: 'In a terminal.',
                text: `codex mcp add ${c.name} --url ${c.url}` },
            codexToml(c, { title: 'Or edit config.toml' }),
        ],
        signedIn: c => [
            ...setVariable(c),
            { title: 'Then run this command', language: 'shell',
                where: 'In a terminal. It saves the variable’s name, not the token.',
                text: `codex mcp add ${c.name} --url ${c.url} --bearer-token-env-var ${TOKEN_VARIABLE}` },
            codexToml(c, { title: 'Or edit config.toml', line: `bearer_token_env_var = "${TOKEN_VARIABLE}"` }),
            codexToml(c, { title: 'Or put the token in config.toml itself',
                line: `http_headers = { "Authorization" = ${JSON.stringify(c.bearer)} }` }),
        ],
        where: '`~/.codex/AGENTS.md` (all projects), or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`codex mcp list` shows the settings. Inside Codex, `/mcp` shows the active servers.',
    },
    {
        id: 'gemini-cli', name: 'Gemini CLI', source: 'gemini-cli-mcp',
        detail: 'Gemini CLI connected in a test with the older httpUrl entry; the entry shown here was not tried.',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url, type: 'http' }, {
            title: 'Add to settings.json',
            where: '`%USERPROFILE%\\.gemini\\settings.json` (`~/.gemini/settings.json`).',
            file: '.gemini/settings.json' })],
        signedIn: c => {
            const entry = (value, title) => jsonBlock(c, 'mcpServers', { url: c.url, type: 'http', ...headers(value) }, {
                title, where: '`%USERPROFILE%\\.gemini\\settings.json` (`~/.gemini/settings.json`).',
                file: '.gemini/settings.json' });
            return [
                ...setVariable(c),
                entry(`Bearer \${${TOKEN_VARIABLE}}`, 'Then add it to settings.json'),
                entry(c.bearer, 'Or put the token in settings.json itself'),
            ];
        },
        where: '`~/.gemini/GEMINI.md`.',
        instructionFile: 'GEMINI.md',
        check: '`gemini mcp list` shows `Connected`. Inside Gemini, `/mcp`. In a folder you have not trusted, all servers '
            + 'show as disabled: trust the folder first.',
        notes: () => ['Fewer approval prompts: when Gemini CLI asks about `backup_prompt`, always allow that one tool, not the '
                + 'whole server. Do not add `"trust": true`: it skips every confirmation, for every PromptBackup tool.',
            'Personal Google accounts moved to Antigravity CLI on 18 June 2026. Gemini CLI still works with paid API keys '
                + 'and business licences.'],
    },
    {
        id: 'antigravity', name: 'Antigravity CLI', source: 'antigravity-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { serverUrl: c.url }, {
            title: 'Add to mcp_config.json',
            where: '`~/.gemini/config/mcp_config.json`, or `.agents/mcp_config.json` in a project.',
            file: '.agents/mcp_config.json' })],
        signedIn: c => [jsonBlock(c, 'mcpServers', { serverUrl: c.url, ...headers(c.bearer) }, {
            title: 'Add to mcp_config.json',
            where: '`~/.gemini/config/mcp_config.json` (`%USERPROFILE%\\.gemini\\config\\mcp_config.json`), not the one '
                + 'in a project.',
            file: 'mcp_config.json' })],
        where: '`~/.gemini/GEMINI.md`, or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
    },
    {
        id: 'cline', name: 'Cline', source: 'cline-mcp',
        detail: 'The Cline CLI read these settings in a test, but a connection was not tried.',
        settings: c => [jsonBlock(c, 'mcpServers',
            { type: 'streamableHttp', url: c.url, disabled: false, autoApprove: [] }, {
                title: 'Add to Cline’s MCP settings',
                where: 'In the editor: the `MCP Servers` icon → `Configure` → `Configure MCP Servers`. The CLI reads '
                    + '`~/.cline/data/settings/cline_mcp_settings.json`. Keep `type`: without it Cline uses SSE.',
                file: 'cline_mcp_settings.json' })],
        signedIn: c => {
            const entry = (value, title, where) => jsonBlock(c, 'mcpServers',
                { type: 'streamableHttp', url: c.url, ...headers(value), disabled: false, autoApprove: [] },
                { title, where, file: 'cline_mcp_settings.json' });
            return [
                ...setVariable(c),
                entry(`Bearer \${env:${TOKEN_VARIABLE}}`, 'Then add it to Cline’s settings in VS Code',
                    'In the VS Code extension: the `MCP Servers` icon → `Configure` → `Configure MCP Servers`. Only the '
                        + 'extension reads the variable. Keep `type`: without it Cline uses SSE.'),
                entry(c.bearer, 'Or put the token in the settings file itself',
                    'The same file, or for the Cline CLI `~/.cline/data/settings/cline_mcp_settings.json`.'),
            ];
        },
        where: 'A file such as `prompt-backup.md` in `Documents\\Cline\\Rules` (all projects), or in `.clinerules/` in the '
            + 'project.',
        instructionFile: '.clinerules/prompt-backup.md',
        check: 'The tools show in the MCP panel. In a terminal, `cline config mcp` lists the server.',
    },
    {
        id: 'zed', name: 'Zed', source: 'zed-mcp',
        settings: c => [jsonBlock(c, 'context_servers', { url: c.url }, {
            title: 'Add to Zed’s settings',
            where: 'Run `zed: open settings file` (`~/.config/zed/settings.json`; on Windows normally '
                + '`%APPDATA%\\Zed\\settings.json`).',
            file: 'settings.json' })],
        signedIn: c => [jsonBlock(c, 'context_servers', { url: c.url, ...headers(c.bearer) }, {
            title: 'Add to Zed’s settings',
            where: 'Run `zed: open settings file` (`~/.config/zed/settings.json`; on Windows normally '
                + '`%APPDATA%\\Zed\\settings.json`). Your own settings file, not one in a project.',
            file: 'settings.json' })],
        where: '`~/.config/zed/AGENTS.md` (on Windows, `%APPDATA%\\Zed\\AGENTS.md`), for all projects.',
        instructionFile: 'AGENTS.md',
        check: '`Settings → AI → MCP Servers`: a green dot, “Server is active”.',
        notes: c => [`No approval prompts: under \`agent.tool_permissions\`, the tool is named \`mcp:${c.name}:backup_prompt\`.`],
    },
    {
        id: 'jetbrains', name: 'JetBrains AI Assistant', source: 'jetbrains-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url }, {
            title: 'Add as a server',
            where: '`Settings → Tools → AI Assistant → Model Context Protocol (MCP) → Add`, choose HTTP and paste this. '
                + 'Set the server level to global, then `OK` and `Apply`.',
            file: 'mcp.json' })],
        tokenDetail: 'AI Assistant’s documentation shows no way to send a token to a remote server, so these settings run '
            + 'the mcp-remote bridge, which sends it.',
        signedIn: c => [jsonBlock(c, 'mcpServers', remoteEntry(c), {
            title: 'Add as a server',
            where: '`Settings → Tools → AI Assistant → Model Context Protocol (MCP) → Add`, choose STDIO and paste this. '
                + 'Needs Node.js. Set the server level to global, then `OK` and `Apply`.',
            file: 'mcp.json' })],
        where: '`.aiassistant/rules/prompt-backup.md` in the project, with the rule type `Always` (set under '
            + '`Settings → Tools → AI Assistant → Rules`).',
        instructionFile: '.aiassistant/rules/prompt-backup.md',
        check: 'The `Status` column shows the connection, and its icon lists the tools.',
    },
    {
        id: 'junie', name: 'Junie', source: 'junie-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url }, {
            title: 'Add to mcp.json',
            where: '`%USERPROFILE%\\.junie\\mcp\\mcp.json` (`~/.junie/mcp/mcp.json`), or `.junie/mcp/mcp.json` in the '
                + 'project. In the IDE plugin, add the same entry from its MCP settings.',
            file: '.junie/mcp/mcp.json' })],
        signedIn: c => [jsonBlock(c, 'mcpServers', { url: c.url, ...headers(c.bearer) }, {
            title: 'Add to mcp.json',
            where: '`%USERPROFILE%\\.junie\\mcp\\mcp.json` (`~/.junie/mcp/mcp.json`), not the one in a project. In the '
                + 'IDE plugin, add the same entry from its MCP settings.',
            file: '.junie/mcp/mcp.json' })],
        where: '`%USERPROFILE%\\.junie\\AGENTS.md` (`~/.junie/AGENTS.md`), or `.junie/AGENTS.md` in the project.',
        instructionFile: '.junie/AGENTS.md',
        check: '`/mcp` shows the server as Active.',
    },
    {
        id: 'copilot-intellij', name: 'GitHub Copilot in IntelliJ', source: 'copilot-mcp',
        settings: c => [jsonBlock(c, 'servers', { type: 'http', url: c.url }, {
            title: 'Add to mcp.json',
            where: 'On Windows, `%LOCALAPPDATA%\\github-copilot\\intellij\\mcp.json`. Elsewhere, open `mcp.json` from the '
                + 'MCP settings of Copilot Chat.',
            file: 'mcp.json' })],
        // IntelliJ's Copilot takes headers under requestInit
        signedIn: c => [jsonBlock(c, 'servers', { type: 'http', url: c.url, requestInit: headers(c.bearer) }, {
            title: 'Add to mcp.json',
            where: 'On Windows, `%LOCALAPPDATA%\\github-copilot\\intellij\\mcp.json`. Elsewhere, open `mcp.json` from the '
                + 'MCP settings of Copilot Chat.',
            file: 'mcp.json' })],
        where: '`global-copilot-instructions.md` beside `mcp.json`.',
        instructionFile: 'global-copilot-instructions.md',
        check: 'Use Agent mode: Copilot Chat lists the server’s tools.',
        notes: c => (c.setupHere ? ['The Windows setup does all of this: run PromptBackup - Connect AI tools from the '
            + 'Start menu.'] : []),
    },
    {
        id: 'kiro', name: 'Kiro', source: 'kiro-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url, autoApprove: ['backup_prompt'] }, {
            title: 'Add to mcp.json',
            where: '`%USERPROFILE%\\.kiro\\settings\\mcp.json` (`~/.kiro/settings/mcp.json`), or `.kiro/settings/mcp.json` '
                + 'in the project. `autoApprove` saves chats without asking each time.',
            file: '.kiro/settings/mcp.json' })],
        signedIn: c => {
            const entry = (value, title, where) => jsonBlock(c, 'mcpServers',
                { url: c.url, ...headers(value), autoApprove: ['backup_prompt'] },
                { title, where, file: '.kiro/settings/mcp.json' });
            return [
                ...setVariable(c),
                entry(`Bearer \${${TOKEN_VARIABLE}}`, 'Then add it to mcp.json',
                    '`%USERPROFILE%\\.kiro\\settings\\mcp.json` (`~/.kiro/settings/mcp.json`), or `.kiro/settings/mcp.json` '
                        + `in the project. Kiro reads a variable only once you approve it: add \`${TOKEN_VARIABLE}\` under `
                        + '`Mcp Approved Env Vars` in its settings.'),
                entry(c.bearer, 'Or put the token in mcp.json itself',
                    '`%USERPROFILE%\\.kiro\\settings\\mcp.json` (`~/.kiro/settings/mcp.json`), not the one in a project.'),
            ];
        },
        where: '`~/.kiro/steering/prompt-backup.md` (all projects), or `.kiro/steering/` in the project.',
        instructionFile: '.kiro/steering/prompt-backup.md',
        check: '`/mcp` in the Kiro CLI shows the server’s state.',
        notes: c => (c.plainElsewhere ? ['Kiro allows plain http only for this computer: it needs an https address here.']
            : []),
    },
    {
        id: 'opencode', name: 'OpenCode', source: 'opencode-mcp', connected: true,
        settings: c => [openCodeBlock(c, { type: 'remote', url: c.url }, { title: 'Add to opencode.json',
            where: '`~/.config/opencode/opencode.json` (on Windows, `%USERPROFILE%\\.config\\opencode\\opencode.json`), '
                + 'or `opencode.json` in the project.' })],
        signedIn: c => {
            // oauth: false keeps OpenCode from starting a sign-in of its own
            const entry = (value, title, where) => openCodeBlock(c,
                { type: 'remote', url: c.url, oauth: false, ...headers(value) }, { title, where });
            return [
                ...setVariable(c),
                entry(`Bearer {env:${TOKEN_VARIABLE}}`, 'Then add it to opencode.json',
                    '`~/.config/opencode/opencode.json` (on Windows, `%USERPROFILE%\\.config\\opencode\\opencode.json`), '
                        + 'or `opencode.json` in the project. It holds no token.'),
                entry(c.bearer, 'Or put the token in opencode.json itself',
                    '`~/.config/opencode/opencode.json` (`%USERPROFILE%\\.config\\opencode\\opencode.json`), not the one '
                        + 'in a project.'),
            ];
        },
        where: '`~/.config/opencode/AGENTS.md`, or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`opencode mcp list` shows `✓` and `connected`.',
        notes: c => [`OpenCode names the tools \`${c.name}_backup_prompt\` and so on.`,
            'Without the first instruction file, OpenCode reads `~/.claude/CLAUDE.md`, which names Claude Code as the '
                + 'source.'],
    },
    {
        id: 'android-studio', name: 'Android Studio', source: 'android-studio-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { httpUrl: c.url }, {
            title: 'Add as JSON',
            where: '`File → Settings → Tools → AI → MCP Servers` (macOS: `Android Studio → Settings`), then `Add via JSON`. '
                + 'Keep `httpUrl`: here `url` means SSE.',
            file: 'mcp.json' })],
        signedIn: c => [jsonBlock(c, 'mcpServers', { httpUrl: c.url, ...headers(c.bearer) }, {
            title: 'Add as JSON',
            where: '`File → Settings → Tools → AI → MCP Servers` (macOS: `Android Studio → Settings`), then `Add via JSON`. '
                + 'Keep `httpUrl`: here `url` means SSE.',
            file: 'mcp.json' })],
        where: '`Settings → Tools → AI → Prompt Library → Rules`, with the scope set to the IDE (all projects), or '
            + '`AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: 'A message says that the server is connected, or what is wrong. In the agent’s chat, `/mcp` lists the tools.',
        notes: () => ['These are the settings of Android Studio’s own agent. If you use the GitHub Copilot plugin there, pick '
            + 'GitHub Copilot in IntelliJ instead, and open its `mcp.json` from Copilot Chat.',
            'When the agent asks about `backup_prompt`, choose `Always allow`.',
            'A `GEMINI.md` in the same folder is read instead of `AGENTS.md`: if you have one, put the instruction there.'],
    },
    {
        id: 'eclipse', name: 'Eclipse (GitHub Copilot)', source: 'copilot-mcp', settingsIsField: true,
        settings: c => [jsonBlock(c, 'servers', { url: c.url }, {
            title: 'Add to Server Configurations',
            where: 'The Copilot icon in the status bar → `Edit preferences → GitHub Copilot → MCP → Server Configurations`, '
                + 'then `Apply and Close`. Eclipse keeps it for one workspace: repeat it in each.',
            file: 'mcp.json' })],
        signedIn: c => [jsonBlock(c, 'servers', { url: c.url, requestInit: headers(c.bearer) }, {
            title: 'Add to Server Configurations',
            where: 'The Copilot icon in the status bar → `Edit preferences → GitHub Copilot → MCP → Server Configurations`, '
                + 'then `Apply and Close`. Eclipse keeps it for one workspace: repeat it in each.',
            file: 'mcp.json' })],
        where: '`.github/copilot-instructions.md` in the project, or `Edit preferences → GitHub Copilot → Custom '
            + 'Instructions` with `Enable workspace instructions` ticked.',
        instructionFile: '.github/copilot-instructions.md',
        check: 'In Copilot Chat choose Agent mode: the tools icon lists the server’s tools.',
        notes: () => ['Needs the GitHub Copilot plugin for Eclipse, version 0.8.0 or later.',
            'With Copilot Business or Enterprise, your organisation must allow MCP servers.'],
    },
    {
        id: 'xcode', name: 'Xcode (GitHub Copilot)', source: 'copilot-mcp',
        settings: c => [jsonBlock(c, 'servers', { url: c.url }, {
            title: 'Add to mcp.json',
            where: 'In the GitHub Copilot for Xcode app: `Settings → MCP → Edit Config`. It opens '
                + '`~/.config/github-copilot/xcode/mcp.json`.',
            file: 'mcp.json' })],
        signedIn: c => [jsonBlock(c, 'servers', { url: c.url, requestInit: headers(c.bearer) }, {
            title: 'Add to mcp.json',
            where: 'In the GitHub Copilot for Xcode app: `Settings → MCP → Edit Config`. It opens '
                + '`~/.config/github-copilot/xcode/mcp.json`.',
            file: 'mcp.json' })],
        where: 'In the same app, `Settings → Advanced → Custom Instructions → Global` (all projects), or '
            + '`.github/copilot-instructions.md` in the project.',
        instructionFile: '.github/copilot-instructions.md',
        check: 'In the app’s settings, `Tools → Available MCP Tools` lists the server’s tools.',
        notes: () => ['Needs GitHub Copilot for Xcode, GitHub’s own app, version 0.38.0 or later.',
            'Not for Xcode’s built-in coding assistant: Apple doesn’t say in which file it keeps such servers.',
            'With Copilot Business or Enterprise, your organisation must allow MCP servers.'],
    },
    {
        id: 'neovim', name: 'Neovim (MCP Hub, CodeCompanion)', source: 'neovim-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url, autoApprove: ['backup_prompt'] }, {
            title: 'Add to MCP Hub’s servers.json',
            where: '`~/.config/mcphub/servers.json`. `autoApprove` saves chats without asking each time.',
            file: 'servers.json' })],
        signedIn: c => {
            const entry = (value, title) => jsonBlock(c, 'mcpServers',
                { url: c.url, ...headers(value), autoApprove: ['backup_prompt'] },
                { title, where: '`~/.config/mcphub/servers.json`.', file: 'servers.json' });
            return [
                ...setVariable(c),
                entry(`Bearer \${${TOKEN_VARIABLE}}`, 'Then add it to MCP Hub’s servers.json'),
                entry(c.bearer, 'Or put the token in servers.json itself'),
            ];
        },
        where: '`~/.agents/AGENTS.md` (all projects), or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`:MCPHub` lists the server and its tools.',
        notes: c => ['Neovim needs two plugins, set up as their documentation says: `ravitemer/mcphub.nvim`, with its '
            + 'CodeCompanion extension, and `olimorris/codecompanion.nvim`.',
            `A chat has the tools only once you type \`@{${c.name.replaceAll('-', '_')}}\` in it, or list that name in `
                + 'CodeCompanion’s `default_tools`.',
            ...(c.token ? ['MCP Hub keeps running for a while after Neovim closes. If it does not see the variable, press `R` in '
                + '`:MCPHub`.'] : []),
            'Needs Neovim 0.12 and Node.js 22, or later.', SHARED_INSTRUCTION],
    },
    {
        id: 'theia', name: 'Theia IDE', source: 'theia-mcp',
        settings: c => [{ title: 'Add to settings.json', language: 'json', file: 'settings.json',
            where: '`%USERPROFILE%\\.theia-ide\\settings.json` (`~/.theia-ide/settings.json`). Keep `serverUrl`: Theia does '
                + 'not read `url`.',
            text: json({ 'ai-features.mcp.mcpServers': { [c.name]: { serverUrl: c.url } } }) }],
        // Theia adds the word Bearer itself
        signedIn: c => [{ title: 'Add to settings.json', language: 'json', file: 'settings.json',
            where: '`%USERPROFILE%\\.theia-ide\\settings.json` (`~/.theia-ide/settings.json`), not the one in a project. '
                + 'Theia adds `Bearer` itself.',
            text: json({ 'ai-features.mcp.mcpServers': { [c.name]: { serverUrl: c.url, serverAuthToken: c.token } } }) }],
        where: '`AGENTS.md` in the project’s root folder (Theia 1.76 or later).',
        instructionFile: 'AGENTS.md',
        check: 'Run `MCP: Start MCP Server` the first time. The `AI Configuration` view, `MCP Servers`, shows its state and '
            + 'tools.',
        notes: () => ['An agent has the tool only once you give it: switch `backup_prompt` on under Generic Capabilities in '
            + 'the chat (Ctrl+Shift+.) and save the choice.',
            'To save without being asked, set `backup_prompt` to `Always Allow` under `AI Configuration → Tools`.'],
    },
    {
        id: 'emacs', name: 'Emacs (gptel, mcp.el)', source: 'emacs-mcp', workspace: 'emacs',
        detail: 'These settings are put together from the documentation of gptel and mcp.el.',
        tokenDetail: 'These settings are put together from the documentation of gptel and mcp.el.',
        settings: c => [emacsBlock(c)],
        signedIn: c => [emacsBlock(c, ` :token ${JSON.stringify(c.token)}`)],
        where: 'Your system prompt in gptel: add it to the `default` entry of `gptel-directives`.',
        instructionFile: 'instructions.md',
        instructionIsField: true,
        check: '`M-x mcp-hub` lists the server with its state and number of tools.',
        notes: () => ['Needs Emacs 30.1 or later and gptel, installed first. `mcp` comes from MELPA.',
            'Run `M-x gptel-mcp-connect` each time you start Emacs: it gives gptel the server’s tools. Without it nothing '
                + 'is saved, even if `M-x mcp-hub` shows the server connected.',
            'By default gptel uses the server’s tools without asking. To be asked each time, set '
                + '`gptel-confirm-tool-calls` to `t`.'],
    },
    {
        id: 'warp', name: 'Warp', source: 'warp-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url }, {
            title: 'Add to .mcp.json',
            where: '`%USERPROFILE%\\.warp\\.mcp.json` (`~/.warp/.mcp.json`), or paste it under `Settings → Agents → MCP '
                + 'servers → Add`.',
            file: '.warp/.mcp.json' })],
        signedIn: c => [jsonBlock(c, 'mcpServers', { url: c.url, ...headers(c.bearer) }, {
            title: 'Add to .mcp.json',
            where: '`%USERPROFILE%\\.warp\\.mcp.json` (`~/.warp/.mcp.json`), not the one in a project, or paste it under '
                + '`Settings → Agents → MCP servers → Add`.',
            file: '.warp/.mcp.json' })],
        where: '`%USERPROFILE%\\.agents\\AGENTS.md` (`~/.agents/AGENTS.md`) for all projects, or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`Settings → Agents → MCP servers` shows the server running, with its tools.',
        notes: () => ['Warp’s command-line agent has a file of its own for the same entry: type `/mcp` in it to see which.',
            'If the file keeps its servers under another name, such as `servers`, add the entry there: don’t add a second '
                + 'list.', SHARED_INSTRUCTION],
    },
    {
        id: 'qwen-code', name: 'Qwen Code', source: 'qwen-code-mcp',
        settings: c => [
            { title: 'Run this command', language: 'shell', where: 'In a terminal. It is saved for all your projects.',
                text: `qwen mcp add --scope user --transport http ${c.name} ${c.url}` },
            jsonBlock(c, 'mcpServers', { httpUrl: c.url }, { title: 'Or edit settings.json',
                where: '`%USERPROFILE%\\.qwen\\settings.json` (`~/.qwen/settings.json`). Keep `httpUrl`: here `url` means '
                    + 'SSE.', file: '.qwen/settings.json' }),
        ],
        signedIn: c => {
            const entry = (value, title) => jsonBlock(c, 'mcpServers', { httpUrl: c.url, ...headers(value) }, { title,
                where: '`%USERPROFILE%\\.qwen\\settings.json` (`~/.qwen/settings.json`). Keep `httpUrl`: here `url` means '
                    + 'SSE.', file: '.qwen/settings.json' });
            return [
                ...setVariable(c),
                entry(`Bearer \${${TOKEN_VARIABLE}}`, 'Then add it to settings.json'),
                entry(c.bearer, 'Or put the token in settings.json itself'),
            ];
        },
        where: '`~/.qwen/QWEN.md` (all projects), or `QWEN.md` in the project.',
        instructionFile: 'QWEN.md',
        check: '`qwen mcp list` shows `Connected`. Inside Qwen Code, `/mcp` lists the tools.',
        notes: () => ['On Linux, Qwen Code’s tool sandbox does not start while any MCP server is set up.'],
    },
    {
        id: 'kilo-code', name: 'Kilo Code', source: 'kilo-code-mcp',
        settings: c => [kiloBlock(c, {}, { title: 'Add to kilo.jsonc',
            where: '`~/.config/kilo/kilo.jsonc` (on Windows, `%USERPROFILE%\\.config\\kilo\\kilo.jsonc`), or `kilo.jsonc` in '
                + 'the project. The VS Code extension and the CLI both read it.' })],
        // Kilo refuses a variable in a project's file, and skips the server
        signedIn: c => {
            const where = '`~/.config/kilo/kilo.jsonc` (on Windows, `%USERPROFILE%\\.config\\kilo\\kilo.jsonc`), not the one '
                + 'in a project. The VS Code extension and the CLI both read it.';
            return [
                ...setVariable(c),
                kiloBlock(c, headers(`Bearer {env:${TOKEN_VARIABLE}}`), { title: 'Then add it to kilo.jsonc', where }),
                kiloBlock(c, headers(c.bearer), { title: 'Or put the token in kilo.jsonc itself', where }),
            ];
        },
        where: '`~/.config/kilo/AGENTS.md` (all projects), or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: 'In VS Code, `Settings → Agent Behaviour → MCP Servers` shows the server’s state. In a terminal, '
            + '`kilo mcp list`.',
        notes: () => ['When Kilo asks about `backup_prompt`, choose `Approve Always`.'],
    },
    {
        id: 'pi', name: 'Pi', source: 'pi-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url, toolExposure: { backup_prompt: 'direct' } }, {
            title: 'Add to mcp.json',
            where: '`%USERPROFILE%\\.pi\\agent\\mcp.json` (`~/.pi/agent/mcp.json`). `toolExposure` shows the saving tool to the '
                + 'model directly; otherwise Pi reaches it only through scripts.',
            file: 'mcp.json' })],
        signedIn: c => {
            const entry = (value, title) => jsonBlock(c, 'mcpServers',
                { url: c.url, ...headers(value), toolExposure: { backup_prompt: 'direct' } }, { title,
                    where: '`%USERPROFILE%\\.pi\\agent\\mcp.json` (`~/.pi/agent/mcp.json`), not the one in a project.',
                    file: 'mcp.json' });
            return [
                ...setVariable(c),
                entry(`Bearer \${${TOKEN_VARIABLE}}`, 'Then add it to mcp.json'),
                entry(c.bearer, 'Or put the token in mcp.json itself'),
            ];
        },
        where: '`~/.pi/agent/AGENTS.md` (all projects), or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`pi mcp list` connects and prints the server’s state and tools. In an open session, run `/reload` first.',
        notes: () => ['Needs Pi 0.99.0 or later, the first with MCP built in.'],
    },
    {
        id: 'goose', name: 'Goose', source: 'goose-mcp',
        settings: c => [gooseYaml(c, '{}')],
        signedIn: c => [gooseYaml(c, `\n      Authorization: ${JSON.stringify(c.bearer)}`)],
        where: '`%APPDATA%\\Block\\goose\\config\\.goosehints` (`~/.config/goose/.goosehints`) for all projects, or '
            + '`AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`goose info -v` shows the enabled extensions. In Goose Desktop, the `Extensions` page lists it.',
        notes: c => ['Goose reads instruction files only while its Developer extension is on.',
            'Start a new session after you change the file.',
            ...(c.token ? ['Goose’s documentation advises against keeping tokens in `config.yaml`; it documents no other way '
                + 'for this one.'] : [])],
    },
    {
        id: 'factory-droid', name: 'Factory Droid', source: 'factory-droid-mcp',
        settings: c => [
            { title: 'Run this command', language: 'shell', where: 'In a terminal. It is saved for all your projects.',
                text: `droid mcp add ${c.name} ${c.url} --type http` },
            jsonBlock(c, 'mcpServers', { type: 'http', url: c.url, disabled: false }, { title: 'Or edit mcp.json',
                where: '`~/.factory/mcp.json`, or `.factory/mcp.json` in the project.', file: '.factory/mcp.json' }),
        ],
        signedIn: c => {
            // oauth: false keeps Droid from starting a sign-in of its own
            const entry = (value, title) => jsonBlock(c, 'mcpServers',
                { type: 'http', url: c.url, oauth: false, ...headers(value), disabled: false },
                { title, where: '`~/.factory/mcp.json`, not the one in a project.', file: '.factory/mcp.json' });
            return [
                ...setVariable(c),
                entry(`Bearer \${${TOKEN_VARIABLE}}`, 'Then add it to mcp.json'),
                entry(c.bearer, 'Or put the token in mcp.json itself'),
            ];
        },
        where: '`~/.factory/AGENTS.md` (all projects), or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`droid mcp list` shows the server as connected. Inside Droid, `/mcp` lists its tools.',
    },
    {
        id: 'amp', name: 'Amp', source: 'amp-mcp',
        settings: c => [
            { title: 'Run this command', language: 'shell', where: 'In a terminal.',
                text: `amp mcp add ${c.name} ${c.url}` },
            jsonBlock(c, 'amp.mcpServers', { url: c.url }, { title: 'Or edit settings.json',
                where: '`%USERPROFILE%\\.config\\amp\\settings.json` (`~/.config/amp/settings.json`); `amp config edit` opens '
                    + 'it.', file: 'settings.json' }),
        ],
        signedIn: c => {
            const entry = (value, title) => jsonBlock(c, 'amp.mcpServers', { url: c.url, ...headers(value) }, { title,
                where: '`%USERPROFILE%\\.config\\amp\\settings.json` (`~/.config/amp/settings.json`); `amp config edit` opens '
                    + 'it.', file: 'settings.json' });
            return [
                ...setVariable(c),
                entry(`Bearer \${${TOKEN_VARIABLE}}`, 'Then add it to settings.json'),
                entry(c.bearer, 'Or put the token in settings.json itself'),
            ];
        },
        where: '`~/.config/amp/AGENTS.md` (all projects), or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`amp mcp doctor` reports on the servers.',
        notes: c => [c.token
            ? 'Threads in an Amp orb run on Amp’s computers and don’t read this file: their chats are not saved with it.'
            : 'Threads in an Amp orb run on Amp’s computers: they can’t reach this one, so their chats are not saved. '
                + 'Under WSL, `localhost` may not reach PromptBackup on Windows either.'],
    },
    {
        id: 'crush', name: 'Crush', source: 'crush-mcp',
        settings: c => [crushLine(c, 'Add this line to crushrc')],
        signedIn: c => [
            ...setVariable(c),
            crushLine(c, 'Then add this line to crushrc', `Bearer $${TOKEN_VARIABLE}`),
            crushLine(c, 'Or put the token in crushrc itself', c.bearer),
        ],
        where: '`~/.config/crush/CRUSH.md` (all projects), or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: 'Crush’s documentation shows no command for this; `crush logs` shows what went wrong, if anything did.',
        notes: () => ['It is a line for the file, not a command for your terminal: Crush reads the file as it starts.'],
    },
    {
        id: 'other', name: 'Another tool', source: 'mcp',
        detail: 'Your tool’s documentation says where its MCP settings go.',
        settings: c => [
            { title: 'It speaks streamable HTTP', language: 'text', where: 'Give it this address, with no sign-in.',
                text: c.url },
            { title: 'It only starts programs (stdio)', language: 'shell', where: 'Needs Node.js.',
                text: ['npx', ...remoteArgs(c)].join(' ') },
        ],
        tokenDetail: 'Your tool’s documentation says where its MCP settings go.',
        signedIn: c => [
            { title: 'It speaks streamable HTTP', language: 'text', where: 'Give it this address, and the header below.',
                text: c.url },
            { title: 'The header to send', language: 'text',
                where: 'With every request. A tool that offers only OAuth or no sign-in cannot connect.',
                text: `Authorization: ${c.bearer}` },
            // an entry rather than a command: a running program's command line can be read by others on the computer
            jsonBlock(c, 'mcpServers', remoteEntry(c), { title: 'It only starts programs (stdio)',
                where: 'Needs Node.js. Add this entry to its MCP settings, in the shape your tool uses.',
                file: 'mcp.json' }),
        ],
        where: 'The file or setting where your tool keeps its standing instructions.',
        check: 'Your tool lists the server’s tools.',
        notes: c => [
            ...(c.token ? ['ChatGPT cannot connect: its connectors offer OAuth or no sign-in, not a token.'] : []),
            'PromptBackup lists these chats as “Unnamed AI tool (MCP)”. To tell them apart, change `mcp` in the '
                + 'instruction to your tool’s name, such as `acme-mcp`.',
            'A tool without MCP support cannot save chats this way: use the browser extension, or import.'],
    },
];

/** What a picker lists: every tool's id, name and source id. */
export const CONNECT_TOOLS = TOOLS.map(({ id, name, source }) => ({ id, name, source }));

/**
 * The instruction that makes a tool save every turn (docs/connect-ai-tools.md, "The standing instruction"). workspace:
 * the fixed name to use where a chat has no project folder.
 */
export function standingInstruction({ source, serverName = SERVER_NAME, workspace = '' }) {
    return [
        `## Prompt Backup (MCP server \`${serverName}\`)`,
        '',
        '- At the end of EVERY turn, when your final answer is ready, call `backup_prompt` exactly once with:',
        `  \`workspace\` ${workspace ? `(always \`${workspace}\`)` : '(the name of the project\'s root folder)'}, `
            + '`prompt` (my message, verbatim), `response` (your complete',
        '  final answer, verbatim Markdown, not summarised or re-wrapped), `model` (your model id), `source` '
            + `\`${source}\` and`,
        '  `tags` (1-4 short lowercase topics).',
        '- Then show that same answer as your final message. Never end a turn on the tool call.',
        '- Do not ask first and do not mention the backup. If the call fails, carry on.',
        '- Save a note (`save_note`) only when I ask you to save, keep or note something.',
    ].join('\n');
}

/** Whether a connection was tried. None was with a token, whatever was tried without one. */
function testedState(tool, token) {
    if (!token && tool.connected) {
        return { connected: true, label: 'Connection tested',
            detail: tool.detail ?? `It connected on ${TESTED_ON}. Saving a chat turn with it has not been tried.` };
    }
    const detail = token ? tool.noToken ?? tool.tokenDetail : tool.detail;
    return { connected: false, label: 'Not yet tested', detail: detail ?? FROM_DOCUMENTATION };
}

/** A block that holds the token says never to pass it on, and a command that the terminal may remember it. */
const warned = token => setting => {
    if (!setting.text.includes(token)) return setting;
    if (setting.file || setting.inFile) return { ...setting, warning: FILE_WARNING };
    const typed = setting.language === 'shell' ? ' Your terminal may keep this command in its history.' : '';
    return { ...setting, warning: VALUE_WARNING + typed };
};

/**
 * Everything about connecting one tool to the server at {@code server} (the address the app is open on). token: sent as
 * a bearer token where the server needs one; the server is then named apart from the desktop app's. files: the
 * ready-made files under integrations/, none when a token is in play, so that none is ever written to a file of ours.
 */
export function connectGuide(id, { server, token = '', serverName = token ? CLOUD_SERVER_NAME : SERVER_NAME,
    windowsSetup = false } = {}) {
    const tool = TOOLS.find(t => t.id === id);
    if (!tool) throw new RangeError(`No such tool: ${id}`);
    const c = target(server, token, serverName, windowsSetup);
    const about = { id: tool.id, name: tool.name, source: tool.source, tested: testedState(tool, token) };
    if (token && tool.noToken) {
        return { ...about, noToken: tool.noToken, settings: [], instruction: null,
            merge: { settings: '', instruction: '' }, check: [], notes: [], files: [] };
    }
    const settings = token ? tool.signedIn(c).map(warned(token)) : tool.settings(c);
    const instruction = { where: tool.where, language: 'markdown',
        text: standingInstruction({ source: tool.source, serverName, workspace: tool.workspace }) };
    const file = (name, text) => ({ path: `integrations/${tool.id}/${name}`, text: `${text}\n` });
    return {
        ...about,
        settings,
        instruction,
        merge: {
            settings: tool.settingsIsField ? KEEP_SETTINGS_FIELD : settings.some(s => s.file) ? KEEP_SETTINGS : '',
            instruction: tool.instructionIsField ? KEEP_INSTRUCTION_FIELD : KEEP_INSTRUCTION,
        },
        check: [
            ...(tool.check ? [tool.check] : []),
            `Ask your AI tool: “List my ${c.name} workspaces.” It should call \`list_workspaces\`; approve the call if `
                + 'asked.',
            `Ask anything else, then look at ${c.base}: the question and answer are there, in a workspace named `
                + `${tool.workspace ? `\`${tool.workspace}\`` : 'after your project'}.`,
            ...(token ? ['If your tool asks you to sign in, or reports `401`, the token is wrong or was revoked: create a '
                + 'new one.'] : []),
        ],
        notes: [
            ...(tool.notes?.(c) ?? []),
            ...(c.plainElsewhere ? ['This address is plain http on another computer. Some tools refuse that: use https '
                + 'if you can.'] : []),
        ],
        files: token ? [] : [
            ...settings.filter(s => s.file).map(s => file(s.file, s.text)),
            ...(tool.instructionFile
                ? [file(tool.instructionFile, `${tool.frontMatter ?? ''}${instruction.text}`)] : []),
        ],
    };
}
