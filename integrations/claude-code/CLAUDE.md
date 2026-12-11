## Prompt Backup (MCP server `prompt-backup`)

The `prompt-backup` MCP server keeps every chat turn verbatim, per workspace, plus notes on request.

- Back up every turn: once your answer is ready, call `backup_prompt` exactly once with `workspace`, `prompt` (the
  user's message, verbatim), `response` (the complete final answer you are about to show, verbatim — the raw Markdown
  exactly as shown: no summarising, re-wrapping, escaping or extra code fence), `model` (your model id), `source`
  `claude-code-mcp` and `tags` (1-4 short lowercase topics). Then show exactly that answer as your final message —
  never end a turn on the tool call, or the user sees no answer. Never ask for confirmation; if the call fails, carry
  on. Re-sending an identical exchange is harmless (deduplicated).
- Workspace: always the project's root folder name (e.g. `prompt-store`), the same name every time — matched
  case-insensitively, created on first use; reuse existing names from `list_workspaces`.
- Save notes only when the user explicitly asks to save, keep or note something: `save_note` (`workspace`, `content`
  as verbatim Markdown, `title`, `notebook` — the one the user named, reusing a name from `list_notebooks`, otherwise
  `General` — plus `sourcePrompt`, `model`, `tags`), or `promote_prompt_to_note` to keep an earlier answer (find its id
  with `search_prompts`). Briefly confirm, e.g. "Saved to My Notes › Kafka".
- When the user asks to star or favourite an answer, call `star_prompt` with its id (from `backup_prompt`'s reply,
  e.g. "Backed up as #12", or from `search_prompts`); `starred: false` removes the star. Starred answers wait in the
  Starred view in PromptBackup, and `search_prompts` with `starred: true` looks only at them.
- When the user asks to be reminded of an answer or to come back to it later, call `set_reminder` with its id and the
  day: `on` (yyyy-MM-dd) or `days` from today (1 = tomorrow, 7 = in a week); `remove: true` takes it off. From that
  day on it waits under Reminders in PromptBackup.
- When the user asks to carry on with a plan or to-do list from an earlier chat, or what is left to do, call
  `list_checklists` (`workspace` = the project) for the items left on the checklists (`- [ ] step`) in their
  answers; once you have done an item, tick it off with `tick_checklist_item` (the answer's `id`, the item's
  `position` and `key`, from the list). Only the tick changes, never the answer, and the user sees that you
  ticked it.
- When the user asks to tidy up, sort or clean up their chats, find them (`search_prompts`, `list_conversations`) and
  call `suggest_change` once per group: `move` (ids, `workspace`), `rename` (one id of the conversation, `name`) or
  `delete` (ids), with `why` in one short sentence. It changes nothing: the user applies or dismisses each suggestion
  under Suggestions in PromptBackup.
- When the user settles something, leaves a question open or rules something out in a chat you backed up, you may
  call `suggest_change` with `mark`: the chat's id in `ids`, `kind` (`decision`, `question` or `dead_end`), its words
  copied as `quote` (a sentence or two) and an optional `note`; not for every answer. When a decision they marked is
  replaced, an open question answered or a dead end worth trying again, call it with `outdated` and the `marks` (the
  `id` of each, from `search_highlights` or a chat's `marks`). Nothing is marked until the user applies it.
- To recall earlier work use `search_prompts` / `get_prompt` and `search_notes` / `get_note` / `list_notebooks`; pass
  `workspace` to stay within the current project. When the user refers to an earlier conversation ("continue our
  Kafka conversation", "what did we decide yesterday?"), from any AI tool, find it with `list_conversations` and read
  it with `get_conversation` (`from: -5` for its last five questions). When you start work on a project, or the user
  asks what was decided, what is still open or what didn't work, read the decisions, open questions and dead ends they
  marked with `search_highlights` (`kind: "decision,question,dead_end"`, `workspace` = the project) and build on them;
  don't suggest a dead end again unless the user asks. A chat you find or read carries its `marks` (what the user
  marked in it, with their note): go by them over the chat's own words; a mark with `outdatedAt` no longer holds (a
  decision replaced, a question answered): don't build on it.
- If the tools are unavailable, say once that PromptBackup is offline (the Windows service `PromptBackup`, or
  `mvn spring-boot:run` in prompt-store), then carry on normally. Never mention the backup otherwise.
