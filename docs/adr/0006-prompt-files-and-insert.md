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
- **Cells are written as they are.** A spreadsheet may run a CSV cell as a formula when it starts with `=`, `+`, `@`, a
  tab or a carriage return, or with a `-` that is not followed by a space. Prefixing such cells would change the text
  other tools read, so the export warns instead.


## Insert prompt (PBACKUP-29)

Options for where the panel lives: (1) a closed Shadow DOM in the page, as Save note has (chosen: no new permission,
nothing new declared to sites); (2) an extension iframe, better isolated but needing `web_accessible_resources`, which
lets sites detect the extension; (3) the toolbar popup, which cannot sit beside the chat box.

- The library is asked for (`GET /api/templates`, by the background worker) only when the button or the shortcut
  (`commands` in the manifest, Alt+Shift+L; no permission) is used. The first choice, P in place of L, is left without a
  key by Chrome (checked with Chrome 159 in an empty profile).
- The text goes in as a paste the extension makes itself (the clipboard is not touched), typed in line by line where an
  editor takes no paste. ProseMirror editors also get the lines as paragraphs, or they would drop blank lines. Nothing
  presses Enter or Send. A use is counted only once the box holds the text one more time than before.
- It always goes after the draft. ProseMirror and Lexical paste at a cursor of their own, which they move only on
  `selectionchange`, so the script moves the page's cursor to the end (inside the last paragraph: behind it, Lexical
  reads it as before the empty lines a draft ends in) and waits 60 ms before pasting. An editor that puts its cursor or
  selection back, twice, gets nothing: **Copy the prompt** is offered, and the draft stays as it was.
- Tab goes round the panel's controls, and a click on its text keeps the focus in it, so Escape closes it. The panel is
  not marked modal: the page stays usable with the mouse.
- The extension has its own copy of the `{{field}}` rules; `prompts.test.mjs` compares it with the app's.
- The page can see that the button and panel exist, and a site listening at the window can see key presses before the
  panel does, as with Save note; it cannot read the list.
