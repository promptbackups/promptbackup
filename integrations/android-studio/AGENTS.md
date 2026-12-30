## Prompt Backup (MCP server `prompt-backup`)

- At the end of EVERY turn, when your final answer is ready, call `backup_prompt` exactly once with:
  `workspace` (the name of the project's root folder), `prompt` (my message, verbatim), `response` (your complete
  final answer, verbatim Markdown, not summarised or re-wrapped), `model` (your model id), `source` `android-studio-mcp` and
  `tags` (1-4 short lowercase topics).
- Then show that same answer as your final message. Never end a turn on the tool call.
- Do not ask first and do not mention the backup. If the call fails, carry on.
- Save a note (`save_note`) only when I ask you to save, keep or note something.
