# 6. Prompt files, and inserting library prompts from the browser extension

Date: 2026-12-23. Stories: PBACKUP-28, PBACKUP-29. Status: accepted.

## Prompt files (PBACKUP-28)

- **Formats:** CSV (RFC 4180; `name`, `prompt`, `description`, `tags`) for spreadsheets and other tools, JSON
  (`promptbackup-prompts`, version 1) for an exact copy. UTF-8, byte order mark allowed; at most 5 MB and 2,000 rows.
  Stars and use counts stay out.
- **Parsed on the server**, with `TemplateService`'s checks, so a file can put in nothing the form could not. The
  preview and the import are the same plan over the same bytes; the server keeps nothing in between.
- **Same or new:** a prompt whose text the library already has under its name (or that name numbered) is skipped; a
  taken slash command gets " (2)", " (3)", with the name shortened where the number would not fit.
- **Cells are written as they are.** A spreadsheet may run a CSV cell starting with `=`, `+` or `@` as a formula.
  Prefixing such cells would change the text other tools read, so the export warns instead.
