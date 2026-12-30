// Connect your AI tool: where each tool keeps its MCP settings, the instruction that makes it save every turn, and how
// to check it. This is the one source of these settings: the app's page draws it (app.js), the ready-made files under
// integrations/ must match it (scripts/test-markdown.js) and docs/connect-ai-tools.md explains it. Pure functions with
// no dependencies and no network, so any page that knows the server's address can use it, with a token where the server
// asks for one.
//
//   connectGuide(id, { server, token, serverName, windowsSetup }) -> { id, name, source,
//       tested: { connected, label, detail }, settings: [{ title, where, language, text, file? }],
//       instruction: { where, language, text }, merge: { settings, instruction }, check: [], notes: [],
//       files: [{ path, text }] }
//
// In where, merge, check and notes, `backticks` mark code; `text` is what gets copied, exactly. merge says how to add
// the settings and the instruction to files that already exist (settings: '' where nothing is pasted into a file).
// windowsSetup: the Windows setup installed the server (/actuator/info); it is named only when the address is this
// computer's too, since it connects the tools of the computer the app is on.

export const SERVER_NAME = 'prompt-backup';

const TESTED_ON = '23 December 2026';
// each block is a whole file: said beside it, so that pasting one does not wipe what a file already holds
const KEEP_SETTINGS = 'If the file already exists, add this entry to it; don’t replace the file.';
const KEEP_INSTRUCTION = 'If you already have an instruction file, add this to it instead of replacing it or starting '
    + 'another: a new `AGENTS.md` or `CLAUDE.md` can hide the one in use.';
const KEEP_INSTRUCTION_FIELD = 'If there are instructions there already, add this after them; don’t replace them.';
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
    const bearer = `Bearer ${token}`;
    return {
        name: serverName,
        base,
        url: `${base}/mcp`,
        token,
        bearer,
        headers: token ? { headers: { Authorization: bearer } } : {},
        // plain http to another computer: mcp-remote refuses it unless told, and Kiro does not allow it
        plainElsewhere: address.protocol === 'http:' && !THIS_COMPUTER.has(address.hostname),
        setupHere: Boolean(windowsSetup) && !token && THIS_COMPUTER.has(address.hostname),
    };
}

/** For tools that only start programs. */
const remoteArgs = c => ['-y', 'mcp-remote', c.url, ...(c.plainElsewhere ? ['--allow-http'] : [])];

/** The same as a settings entry. No space after the header's colon: some tools split an argument at spaces. */
function remoteEntry(c) {
    if (!c.token) return { command: 'npx', args: remoteArgs(c) };
    return { command: 'npx', args: [...remoteArgs(c), '--header', 'Authorization:${AUTH_HEADER}'],
        env: { AUTH_HEADER: c.bearer } };
}

/** A JSON settings block: {[list]: {[server name]: entry}}. */
const jsonBlock = (c, list, entry, { title, where, file }) =>
    ({ title, where, language: 'json', file, text: json({ [list]: { [c.name]: entry } }) });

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
                text: `claude mcp add --scope user --transport http ${c.name} ${c.url}`
                    + (c.token ? ` --header "Authorization: ${c.bearer}"` : '') },
            jsonBlock(c, 'mcpServers', { type: 'http', url: c.url, ...c.headers }, { title: 'Or, for one project only',
                where: '`.mcp.json` in the project’s root folder.', file: '.mcp.json' }),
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
                title: c.token ? 'Add this to Claude Desktop’s settings'
                    : 'Docker, Kubernetes, macOS, Linux, or Windows without the setup',
                where: `${open} Needs Node.js.`, file: 'claude_desktop_config.json' });
            if (c.token) return [remote]; // the app's own bridge sends no token
            return [jsonBlock(c, 'mcpServers', {
                command: `${INSTALLED}\\jre\\bin\\java.exe`,
                args: ['-jar', `${INSTALLED}\\prompt-store.war`, 'mcp-stdio', '--server', c.base],
            }, { title: 'Windows, installed with PromptBackup’s setup',
                where: `${open} This is PromptBackup’s own bridge, so Node.js is not needed. Change the folder if you `
                    + 'installed it elsewhere.', file: 'claude_desktop_config.windows-setup.json' }), remote];
        },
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
            jsonBlock(c, 'mcpServers', { type: 'http', url: c.url, tools: ['*'], ...c.headers }, {
                title: 'Copilot’s own file: all projects, and the Copilot CLI',
                where: '`%USERPROFILE%\\.copilot\\mcp-config.json` (`~/.copilot/mcp-config.json`), or `mcp-config.json` '
                    + 'in the folder `COPILOT_HOME` names. Keep your other servers.',
                file: '.copilot/mcp-config.json' }),
            jsonBlock(c, 'servers', { type: 'http', url: c.url, ...c.headers }, {
                title: 'VS Code’s own file, for older VS Code',
                where: 'Run `MCP: Open User Configuration` (on Windows, `%APPDATA%\\Code\\User\\mcp.json`), or use '
                    + '`.vscode/mcp.json` in a project.',
                file: '.vscode/mcp.json' }),
        ],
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
        settings: c => [jsonBlock(c, 'servers', { url: c.url, ...c.headers }, {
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
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url, ...c.headers }, {
            title: 'Add to mcp.json',
            where: '`%USERPROFILE%\\.cursor\\mcp.json` (`~/.cursor/mcp.json`) for all projects, or `.cursor/mcp.json` in '
                + 'a project.',
            file: '.cursor/mcp.json' })],
        where: '`Customize → Rules` (User Rules, all projects), or `AGENTS.md` in the project, or '
            + '`.cursor/rules/prompt-backup.mdc` with `alwaysApply: true` at the top.',
        instructionFile: '.cursor/rules/prompt-backup.mdc',
        frontMatter: '---\nalwaysApply: true\n---\n\n',
        check: 'Switch the server on under `Customize`. Errors are in the Output panel, `MCP Logs`. The app asks before it '
            + 'uses an MCP tool.',
    },
    {
        id: 'windsurf', name: 'Windsurf (now Devin Desktop)', source: 'windsurf-mcp',
        // for the Devin Local agent: Cascade, and its file under .codeium, was removed on 8 September 2026
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url, transport: 'http', ...c.headers }, {
            title: 'Add to mcp_config.json',
            where: '`%APPDATA%\\devin\\mcp_config.json` (`~/.config/devin/mcp_config.json`), or '
                + `\`.devin/mcp_config${c.token ? '.local' : ''}.json\` in a project${c.token
                    ? ', which git leaves out' : ''}.`,
            file: '.devin/mcp_config.json' })],
        where: '`~/.devin/global_rules.md` (all projects), or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`Customize → MCPs` in the Agents window.',
        notes: c => [`To stop the approval prompts, allow \`mcp__${c.name}__*\`.`],
    },
    {
        id: 'codex', name: 'Codex CLI', source: 'codex-mcp',
        detail: 'Codex read these settings in a test, but a connection was not tried.',
        settings: c => [
            // the command takes no token header, so with one only the file is given
            ...(c.token ? [] : [{ title: 'Run this command', language: 'shell', where: 'In a terminal.',
                text: `codex mcp add ${c.name} --url ${c.url}` }]),
            { title: c.token ? 'Add to config.toml' : 'Or edit config.toml', language: 'toml', file: '.codex/config.toml',
                where: '`%USERPROFILE%\\.codex\\config.toml` (`~/.codex/config.toml`).',
                // no # comment: the Windows setup leaves a config.toml that holds one as it is
                text: [`[mcp_servers.${c.name}]`, `url = ${JSON.stringify(c.url)}`,
                    ...(c.token ? [`http_headers = { "Authorization" = ${JSON.stringify(c.bearer)} }`] : [])]
                    .join('\n') },
        ],
        where: '`~/.codex/AGENTS.md` (all projects), or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`codex mcp list` shows the settings. Inside Codex, `/mcp` shows the active servers.',
    },
    {
        id: 'gemini-cli', name: 'Gemini CLI', source: 'gemini-cli-mcp',
        detail: 'Gemini CLI connected in a test with the older httpUrl entry; the entry shown here was not tried.',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url, type: 'http', ...c.headers }, {
            title: 'Add to settings.json',
            where: '`%USERPROFILE%\\.gemini\\settings.json` (`~/.gemini/settings.json`).',
            file: '.gemini/settings.json' })],
        where: '`~/.gemini/GEMINI.md`.',
        instructionFile: 'GEMINI.md',
        check: '`gemini mcp list` shows `Connected`. Inside Gemini, `/mcp`. In a folder you have not trusted, all servers '
            + 'show as disabled: trust the folder first.',
        notes: () => ['No approval prompts: add `"trust": true` to the server entry.',
            'Personal Google accounts moved to Antigravity CLI on 18 June 2026. Gemini CLI still works with paid API keys '
                + 'and business licences.'],
    },
    {
        id: 'antigravity', name: 'Antigravity CLI', source: 'antigravity-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { serverUrl: c.url, ...c.headers }, {
            title: 'Add to mcp_config.json',
            where: '`~/.gemini/config/mcp_config.json`, or `.agents/mcp_config.json` in a project.',
            file: '.agents/mcp_config.json' })],
        where: '`~/.gemini/GEMINI.md`, or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
    },
    {
        id: 'cline', name: 'Cline', source: 'cline-mcp',
        detail: 'The Cline CLI read these settings in a test, but a connection was not tried.',
        settings: c => [jsonBlock(c, 'mcpServers',
            { type: 'streamableHttp', url: c.url, ...c.headers, disabled: false, autoApprove: [] }, {
                title: 'Add to Cline’s MCP settings',
                where: 'In the editor: the `MCP Servers` icon → `Configure` → `Configure MCP Servers`. The CLI reads '
                    + '`~/.cline/data/settings/cline_mcp_settings.json`. Keep `type`: without it Cline uses SSE.',
                file: 'cline_mcp_settings.json' })],
        where: 'A file such as `prompt-backup.md` in `Documents\\Cline\\Rules` (all projects), or in `.clinerules/` in the '
            + 'project.',
        instructionFile: '.clinerules/prompt-backup.md',
        check: 'The tools show in the MCP panel. In a terminal, `cline config mcp` lists the server.',
    },
    {
        id: 'zed', name: 'Zed', source: 'zed-mcp',
        settings: c => [jsonBlock(c, 'context_servers', { url: c.url, ...c.headers }, {
            title: 'Add to Zed’s settings',
            where: 'Run `zed: open settings file` (`~/.config/zed/settings.json`; on Windows normally '
                + '`%APPDATA%\\Zed\\settings.json`).',
            file: 'settings.json' })],
        where: '`~/.config/zed/AGENTS.md` (on Windows, `%APPDATA%\\Zed\\AGENTS.md`), for all projects.',
        instructionFile: 'AGENTS.md',
        check: '`Settings → AI → MCP Servers`: a green dot, “Server is active”.',
        notes: c => [`No approval prompts: under \`agent.tool_permissions\`, the tool is named \`mcp:${c.name}:backup_prompt\`.`],
    },
    {
        id: 'jetbrains', name: 'JetBrains AI Assistant', source: 'jetbrains-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url, ...c.headers }, {
            title: 'Add as a server',
            where: '`Settings → Tools → AI Assistant → Model Context Protocol (MCP) → Add`, choose HTTP and paste this. '
                + 'Set the server level to global, then `OK` and `Apply`.',
            file: 'mcp.json' })],
        where: '`.aiassistant/rules/prompt-backup.md` in the project, with the rule type `Always` (set under '
            + '`Settings → Tools → AI Assistant → Rules`).',
        instructionFile: '.aiassistant/rules/prompt-backup.md',
        check: 'The `Status` column shows the connection, and its icon lists the tools.',
    },
    {
        id: 'junie', name: 'Junie', source: 'junie-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url, ...c.headers }, {
            title: 'Add to mcp.json',
            where: '`%USERPROFILE%\\.junie\\mcp\\mcp.json` (`~/.junie/mcp/mcp.json`), or `.junie/mcp/mcp.json` in the '
                + 'project. In the IDE plugin, add the same entry from its MCP settings.',
            file: '.junie/mcp/mcp.json' })],
        where: '`%USERPROFILE%\\.junie\\AGENTS.md` (`~/.junie/AGENTS.md`), or `.junie/AGENTS.md` in the project.',
        instructionFile: '.junie/AGENTS.md',
        check: '`/mcp` shows the server as Active.',
    },
    {
        id: 'copilot-intellij', name: 'GitHub Copilot in IntelliJ', source: 'copilot-mcp',
        settings: c => [jsonBlock(c, 'servers',
            // IntelliJ's Copilot takes headers under requestInit
            { type: 'http', url: c.url, ...(c.token ? { requestInit: c.headers } : {}) }, {
                title: 'Add to mcp.json',
                where: 'On Windows, `%LOCALAPPDATA%\\github-copilot\\intellij\\mcp.json`. Elsewhere, open `mcp.json` from '
                    + 'the MCP settings of Copilot Chat.',
                file: 'mcp.json' })],
        where: '`global-copilot-instructions.md` beside `mcp.json`.',
        instructionFile: 'global-copilot-instructions.md',
        check: 'Use Agent mode: Copilot Chat lists the server’s tools.',
        notes: c => (c.setupHere ? ['The Windows setup does all of this: run PromptBackup - Connect AI tools from the '
            + 'Start menu.'] : []),
    },
    {
        id: 'kiro', name: 'Kiro', source: 'kiro-mcp',
        settings: c => [jsonBlock(c, 'mcpServers', { url: c.url, ...c.headers, autoApprove: ['backup_prompt'] }, {
            title: 'Add to mcp.json',
            where: '`%USERPROFILE%\\.kiro\\settings\\mcp.json` (`~/.kiro/settings/mcp.json`), or `.kiro/settings/mcp.json` '
                + 'in the project. `autoApprove` saves chats without asking each time.',
            file: '.kiro/settings/mcp.json' })],
        where: '`~/.kiro/steering/prompt-backup.md` (all projects), or `.kiro/steering/` in the project.',
        instructionFile: '.kiro/steering/prompt-backup.md',
        check: '`/mcp` in the Kiro CLI shows the server’s state.',
        notes: c => (c.plainElsewhere ? ['Kiro allows plain http only for this computer: it needs an https address here.']
            : []),
    },
    {
        id: 'opencode', name: 'OpenCode', source: 'opencode-mcp', connected: true,
        settings: c => [{ title: 'Add to opencode.json', language: 'json', file: 'opencode.json',
            where: '`~/.config/opencode/opencode.json` (on Windows, `%USERPROFILE%\\.config\\opencode\\opencode.json`), '
                + 'or `opencode.json` in the project.',
            text: json({ $schema: 'https://opencode.ai/config.json',
                // with a token, oauth: false keeps OpenCode from starting a sign-in of its own
                mcp: { servers: { [c.name]: { type: 'remote', url: c.url, ...(c.token ? { oauth: false } : {}),
                    ...c.headers } } } }) }],
        where: '`~/.config/opencode/AGENTS.md`, or `AGENTS.md` in the project.',
        instructionFile: 'AGENTS.md',
        check: '`opencode mcp list` shows `✓` and `connected`.',
        notes: c => [`OpenCode names the tools \`${c.name}_backup_prompt\` and so on.`,
            'Without the first instruction file, OpenCode reads `~/.claude/CLAUDE.md`, which names Claude Code as the '
                + 'source.'],
    },
    {
        id: 'other', name: 'Another tool', source: 'mcp',
        detail: 'Your tool’s documentation says where its MCP settings go.',
        settings: c => [
            { title: 'It speaks streamable HTTP', language: 'text',
                where: c.token ? 'Give it this address, and the header below.' : 'Give it this address, with no sign-in.',
                text: c.url },
            ...(c.token ? [{ title: 'The header to send', language: 'text', where: 'With every request.',
                text: `Authorization: ${c.bearer}` }] : []),
            { title: 'It only starts programs (stdio)', language: 'shell', where: 'Needs Node.js.',
                text: ['npx', ...remoteArgs(c), ...(c.token ? ['--header', `"Authorization: ${c.bearer}"`] : [])]
                    .join(' ') },
        ],
        where: 'The file or setting where your tool keeps its standing instructions.',
        check: 'Your tool lists the server’s tools.',
        notes: () => ['PromptBackup lists these chats as “Unnamed AI tool (MCP)”. To tell them apart, change `mcp` in the '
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

/**
 * Everything about connecting one tool to the server at {@code server} (the address the app is open on). token: sent as
 * a bearer token where the server needs one. files: the ready-made files under integrations/, none when a token is in
 * play, so that none is ever written to a file of ours.
 */
export function connectGuide(id, { server, token = '', serverName = SERVER_NAME, windowsSetup = false } = {}) {
    const tool = TOOLS.find(t => t.id === id);
    if (!tool) throw new RangeError(`No such tool: ${id}`);
    const c = target(server, token, serverName, windowsSetup);
    const settings = tool.settings(c);
    const instruction = { where: tool.where, language: 'markdown',
        text: standingInstruction({ source: tool.source, serverName, workspace: tool.workspace }) };
    const file = (name, text) => ({ path: `integrations/${tool.id}/${name}`, text: `${text}\n` });
    return {
        id: tool.id,
        name: tool.name,
        source: tool.source,
        tested: tool.connected
            ? { connected: true, label: 'Connection tested',
                detail: tool.detail ?? `It connected on ${TESTED_ON}. Saving a chat turn with it has not been tried.` }
            : { connected: false, label: 'Not yet tested',
                detail: tool.detail ?? 'These settings come from the tool’s documentation.' },
        settings,
        instruction,
        merge: {
            settings: settings.some(s => s.file) ? KEEP_SETTINGS : '',
            instruction: tool.instructionIsField ? KEEP_INSTRUCTION_FIELD : KEEP_INSTRUCTION,
        },
        check: [
            ...(tool.check ? [tool.check] : []),
            `Ask your AI tool: “List my ${c.name} workspaces.” It should call \`list_workspaces\`; approve the call if `
                + 'asked.',
            `Ask anything else, then look at ${c.base}: the question and answer are there, in a workspace named `
                + `${tool.workspace ? `\`${tool.workspace}\`` : 'after your project'}.`,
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
