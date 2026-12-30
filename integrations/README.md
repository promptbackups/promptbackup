# Ready-made settings for AI tools

One folder per tool: its MCP settings and the standing instruction, for PromptBackup at `http://localhost:18080`.
**Connect your AI tool** in the app shows the same, with your server's address. Where each file goes and how to check
it: [Connect your AI tool](../docs/connect-ai-tools.md). Merge a settings file into the one you have; do not replace it.

| Tool | Folder | Source id |
|---|---|---|
| Claude Code | [claude-code](claude-code/README.md) | `claude-code-mcp` |
| Claude Desktop | `claude-desktop` | `claude-desktop-mcp` |
| GitHub Copilot in VS Code, Copilot CLI | [copilot](copilot/README.md) | `copilot-mcp` |
| Visual Studio | `visual-studio` | `copilot-mcp` |
| Cursor (now Grok Build) | `cursor` | `cursor-mcp` |
| Windsurf (now Devin Desktop) | `windsurf` | `windsurf-mcp` |
| Codex CLI | `codex` | `codex-mcp` |
| Gemini CLI | `gemini-cli` | `gemini-cli-mcp` |
| Antigravity CLI | `antigravity` | `antigravity-mcp` |
| Cline | `cline` | `cline-mcp` |
| Zed | `zed` | `zed-mcp` |
| JetBrains AI Assistant | `jetbrains` | `jetbrains-mcp` |
| Junie | `junie` | `junie-mcp` |
| GitHub Copilot in IntelliJ | `copilot-intellij` | `copilot-mcp` |
| Kiro | `kiro` | `kiro-mcp` |
| OpenCode | `opencode` | `opencode-mcp` |
| Android Studio | `android-studio` | `android-studio-mcp` |
| Eclipse, with GitHub Copilot | `eclipse` | `copilot-mcp` |
| Xcode, with GitHub Copilot | `xcode` | `copilot-mcp` |
| Neovim | `neovim` | `neovim-mcp` |
| Theia IDE | `theia` | `theia-mcp` |
| Emacs | `emacs` | `emacs-mcp` |
| Warp | `warp` | `warp-mcp` |
| Qwen Code | `qwen-code` | `qwen-code-mcp` |
| Kilo Code | `kilo-code` | `kilo-code-mcp` |
| Pi | `pi` | `pi-mcp` |
| Goose | `goose` | `goose-mcp` |
| Factory Droid | `factory-droid` | `factory-droid-mcp` |
| Amp | `amp` | `amp-mcp` |
| Crush | `crush` | `crush-mcp` |

The settings come from `src/main/resources/static/connect-tools.js`. After changing a tool there, write the files
again with `node integrations/write-ready-made.mjs`; `node scripts/test-markdown.js` fails until they match. The
longer instructions in `claude-code/CLAUDE.md` and `copilot/.github/copilot-instructions.md`, which the Windows setup
installs, are written by hand.
