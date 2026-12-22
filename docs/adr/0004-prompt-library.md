# 4. The prompt library: templates with descriptions, tags, a star and uses

Date: 2026-12-22. Story: PBACKUP-27. Status: accepted.

## Context

Prompt templates (`template`, table `prompt_template`) are prompts people reuse, with `{{fields}}`, each served as an
MCP prompt (a slash command) by `mcp/TemplatePrompts`, and carried by backups. With more than a handful they are hard to
find: the sidebar lists them by name only. The story asks for one page to search, tag, star and sort them, with uses
counted on this PC only, and every existing template in it from day one, keeping its slash command and backups. The
owner settled the wording ("Prompt library" in the UI, "Save to library"), kept the REST paths (`/api/templates`), the
table and the MCP behaviour, and set the limits: a description of up to 500 characters, up to 10 tags of up to 40,
compared without case, at most 200 prompts as before. At most 200 prompts means the page can hold every one at once.

## Options

Where the data lives:

1. **New columns on `prompt_template`** (chosen): `description`, `tags text[]`, `starred_at`, `use_count`,
   `last_used_at`, all with defaults, in `V45__prompt_library.sql` (additive). Every template is in the library the moment
   the migration runs; one row is still one prompt for MCP, backups and the API. Tags as an array suit at most 10 per
   prompt and 200 prompts; nothing needs to join on them.
2. **A tag table and a use log** (`prompt_template_tag`, `prompt_template_use`): normal form and a history of uses, but
   two more tables to back up, restore and keep in step with deletes, for a page that only shows a count and a date.

Where the page lives:

1. **A popup page over the list** (chosen), like Keys and passwords: the search, tags and sort run in the browser over
   the prompts the app already loads (`GET /api/templates`), so no server search is needed and no new view joins the
   list's routing, which other stories change at the same time.
2. **A view of the main list** (like Code or Highlights): a URL of its own, but a second kind of list in the code that
   draws chats, with its paging and filters, for at most 200 items.

How uses are counted:

1. **On the server, in one statement** (chosen): `POST /api/templates/{id}/used` (Copy, and Use's copy, in the page)
   and `TemplatePrompts.render` (each MCP `prompts/get`) add one and set `last_used_at`; neither changes `updated_at`,
   so a prompt that is only used stays "not edited". A count that fails never stops a copy or a slash command.
2. **In the browser** (localStorage): no server change, but slash commands run in AI tools would never count, and the
   counts would be lost with the browser's data and missing from backups.

## Decision

New columns, a popup page, uses counted on the server.

- Tags are trimmed, runs of spaces made one, and kept once whatever their case (the first spelling stays); a comma in a
  tag is refused, since commas separate tags in the form. The prompt's text is never trimmed or changed.
- An edit that leaves out `description` or `tags` keeps them: older clients that send only `{name, body}` lose nothing.
- Backups (format version 2, unchanged) carry the new fields per template; a file from before the library restores
  with no description, no tags, no star and no uses. Apps since 1.8.0 read backups with unknown fields ignored, so an
  older app restores a newer file's prompts with their names and text, without the new fields. A prompt whose slash
  command already exists is skipped on restore, as before: its tags, star and uses are not merged.
- A restore is lenient where the API is strict: one odd prompt (a file edited by hand, or from a version with other
  limits) must never fail the whole restore, which is one transaction with the chats. Its first 10 tags that can be tags
  are kept, its description is cut to 500 characters, its uses kept between 0 and 1,000,000,000 (the count of a use
  stops there too, so it never overflows), and a time in the future becomes the time of the restore. A prompt that is
  still not one (no name or text, or too long) is left out, and so is one the database refuses all the same: each
  prompt is restored in a savepoint. The result counts them apart: already there, library full, not a prompt.
- The page keeps its search, tags, Starred and sort while the app is open, and the sort on this PC (localStorage).
  Starred prompts come first when sorted by name; Starred is also a filter. Picked tags must all match.
- The MCP prompt's description is the first line of the prompt's description, else of its text, cut to 120 characters
  as before: a slash-command menu shows one short line next to the name, and a long description of several lines
  would fill it (or fake entries in it). The page shows the whole description.

## Consequences

- One migration and a few columns; `TemplateRepository`, `BackupRepository` and the restore read and write them.
- An MCP `prompts/get` writes to the database (one update) besides reading.
- Import and export of prompt files (PBACKUP-28) and the Chrome extension's insert (PBACKUP-29) build on these columns.
