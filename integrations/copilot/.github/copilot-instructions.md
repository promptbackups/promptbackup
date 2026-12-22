# Prompt backup for GitHub Copilot (copy into each project's `.github/copilot-instructions.md`; for other AI tools use `mcp/copilot-instructions-template.md`)

The `prompt-backup` MCP server is available. It keeps every chat turn verbatim, per workspace, plus curated notes.

## Workspace

Everything is stored per workspace — one workspace per project:

- `workspace` is always the name of the root folder of the currently open project/workspace (e.g. `prompt-store`).
  Use exactly the same name every time, for backups and for notes; names are matched case-insensitively.
- `workspacePath` is the absolute path of that root folder (if known).
- A workspace is created automatically the first time it is used — never ask the user to create one. Use
  `list_workspaces` to see existing workspaces (with their prompt and note counts) and reuse an existing name rather
  than inventing a variant.
- If no project is open, use `default`.

## Back up every turn

At the END of EVERY chat turn, after you have produced your final answer, call the `backup_prompt` tool exactly once
with:

- `workspace`: the name of the root folder of the currently open project/workspace
- `workspacePath`: the absolute path of that root folder (if known)
- `prompt`: the user's message for this turn, copied verbatim (no paraphrasing)
- `response`: your complete final answer for this turn, copied verbatim, including markdown and code blocks
- `model`: the model name you are running as (if known)
- `source`: `copilot-mcp` (so PromptBackup knows the chat is Copilot's)
- `tags`: 1-4 short lowercase topic tags (e.g. `spring`, `postgres`, `testing`)

**Preserve the response format exactly.** Send the raw Markdown you displayed, unchanged: headings (`#`),
**bold**/_italic_, bullet and numbered lists with their nesting/indentation, tables with `|` pipes, fenced code blocks
with their language tag (e.g. ```` ```java ````), inline `code`, links, blank lines and line breaks. Do not flatten it
to plain text, do not escape or HTML-encode characters, do not re-wrap lines, and do not wrap the whole response in an
extra code fence.

Do not mention the backup in your answer and do not ask for confirmation. If the tool call fails, continue normally.
Re-sending the same exchange is harmless — it is deduplicated.

## My Notes (curated knowledge — only on explicit request)

When the user EXPLICITLY asks to keep something as knowledge — e.g. "save this as a note", "push this to my notes",
"add to my knowledge", "remember this", "note this down" — call the `save_note` tool (in addition to the normal
`backup_prompt`) with:

- `title`: a short descriptive title (≤ 120 chars)
- `content`: the knowledge as raw Markdown — by default your relevant answer **verbatim**, with the same formatting
  rules as above; only condense/summarize it if the user asks for that
- `workspace`: the root workspace/project name, exactly as for `backup_prompt` (notes are stored per workspace)
- `notebook`: the notebook the user named (e.g. "save to my Kafka notes" → `Kafka`), otherwise omit (→ `General`).
  Before saving, check `list_notebooks` for that workspace and reuse an existing notebook name (e.g. `Kafka`, not
  `kafka-notes`); a new notebook is created automatically when none matches.
- `sourcePrompt`: the user's question that produced the knowledge, verbatim
- `model`, `tags`: as for `backup_prompt`

To keep an answer that was already backed up, `promote_prompt_to_note` turns it into a note: `id` of the exchange
(from `search_prompts`), optional `notebook`, `title`, `tags`, and `includePrompt` (default `true`).

Never call `save_note` or `promote_prompt_to_note` on your own initiative. After saving, briefly confirm (e.g.
"Saved to My Notes › Kafka").

When the user asks to star or favourite an answer, call `star_prompt` with its `id` (from `backup_prompt`'s reply or
`search_prompts`); `starred: false` removes the star. Starred answers wait in the Starred view in PromptBackup, and
`search_prompts` with `starred: true` looks only at them.

When the user asks to be reminded of an answer or to come back to it later, call `set_reminder` with its `id` and the
day: `on` (yyyy-MM-dd) or `days` from today (1 = tomorrow, 7 = in a week); `remove: true` takes it off. From that day
on it waits under Reminders in PromptBackup.

When the user asks to carry on with a plan or to-do list from an earlier chat, or what is left to do, call
`list_checklists` (`workspace` = the project) for the items left on the checklists (`- [ ] step`) in their answers;
once you have done an item, tick it off with `tick_checklist_item` (the answer's `id`, the item's `position` and
`key`, from the list). Only the tick changes, never the answer, and the user sees that you ticked it.

When the user asks to tidy up, sort or clean up their chats, find them (`search_prompts`, `list_conversations`) and
call `suggest_change` once per group: `move` (`ids`, `workspace`), `rename` (one id of the conversation, `name`) or
`delete` (`ids`), with `why` in one short sentence. It changes nothing: the user applies or dismisses each suggestion
under Suggestions in PromptBackup.

When the user settles something, leaves a question open or rules something out in a chat you backed up, you may call
`suggest_change` with `mark`: the chat's id in `ids`, `kind` (`decision`, `question` or `dead_end`), its words copied
as `quote` (a sentence or two) and an optional `note`; not for every answer. When a decision they marked is replaced,
an open question answered or a dead end worth trying again, call it with `outdated` and the `marks` (the `id` of each,
from `search_highlights` or a chat's `marks`). Nothing is marked until the user applies it under Suggestions.

## Recall

To recall earlier conversations, use the `search_prompts` / `get_prompt` tools (`mode`: `fulltext` default, `fuzzy`,
`exact`, `regex`; `scope`: `all`, `prompt`, `response`; full-text syntax `"exact phrase"`, `-exclude`, `OR`,
`^@Literal`).
When the user refers to an earlier conversation as a whole ("continue our Kafka conversation"), from any AI tool, find
it with `list_conversations` (by the words of its name or first question) and read it with `get_conversation` (parts
of about 30,000 characters; `from: -5` for its last five questions).
When you start work on a project, or the user asks what was decided, what is still open or what didn't work, read the
decisions, open questions and dead ends they marked with `search_highlights` (`kind: "decision,question,dead_end"`,
`workspace` = the project) and build on them; don't suggest a dead end again unless the user asks. A chat you find or
read carries its `marks` (what the user marked in it, with their note): go by them over the chat's own words; a mark
with `outdatedAt` no longer holds (a decision replaced, a question answered): don't build on it.
To look up saved knowledge, use `search_notes` (no query lists the newest notes; filter by `notebook` and `tags`) /
`get_note` / `list_notebooks`; pass `workspace` to keep results scoped to the current project — omit it to search
all workspaces.
