# 3. Keeping the pictures of a ChatGPT download with their chats

Date: 2026-12-22. Story: PBACKUP-15. Status: accepted.

## Context

Importing a ChatGPT download wrote `[image not imported]` where a message showed a picture and dropped voice clips and
other files. The download holds most of them: since 2026 each file sits at the top of the .zip as `<id>.dat`
(`conversation_asset_file_names.json` gives its original name), older downloads name it `<id>-<name>`, `<id>_<name>` or
`<id>.<ext>`. A message points at a picture or voice clip by that id (`asset_pointer`: `sediment://<id>` or
`file-service://<id>`); since 2026 the pictures ChatGPT made are listed only in `library_files.json` (conversation,
message, date). About one file in ten that the chats name is missing from a download. Downloads reach several GB; the
service runs with `-Xmx512m`. Pictures the Chrome extension saves are stored files (`attachment`, content-addressed by
SHA-256) that a chat shows by its text: `![alt](/api/attachments/<sha256>/<name>)`. Every chat's text is stored
byte for byte, and an import finds a chat it saved before by the hash of its question and answer.

## Options

1. **Link pictures to chats in a new table**, leaving the text alone. Re-imports would change no text, but every place
   that shows, searches, counts, backs up or cleans up stored files reads the text (markdown.js, the Images filter,
   Space used, the conversations list, the nightly clean-up), so all of them would need a second source.
2. **Put the pictures in the text, as the Chrome extension does** (chosen). Everything that knows stored files works
   unchanged. The cost: a chat imported before has a marker line where a picture belongs, so filling it in changes
   its text at those lines.

## Decision

Option 2.

- Matching: a file is found only by the id: the entry whose name is exactly `<id>.dat`, else whose name is the id or
  starts with the id and `-`, `_` or `.` (the export's own folder first, then the shallowest copy). Ids keep their
  case. Never by size, dimensions or name; 2025's `dalle-generations/<uuid>.webp` carry no id and count as missing.
  The type comes from the bytes only (`MediaTypes.sniff`: the first bytes of the common image, sound and video
  formats, TIFF included): a file whose bytes are none of those counts as "couldn't be read as a picture or a sound",
  whatever the export's media type or its name says (an .exe typed `image/png`, a page named `drawing.svg`). A file
  with only a format's first bytes is kept: a damaged picture is still one.
- Placement: a picture or voice clip where its message showed it; a picture from a tool message (DALL-E, image
  generation, a chart from code) in the answer; a picture only `library_files.json` lists (`image_gen_generation_id`
  set, not deleted or trashed) after the message that made it when that message is on the path shown; not at all
  when that message is on a branch the chat doesn't show (as the answer it went with isn't kept); and only when the
  message is missing from the download altogether (or not named) with the exchange asked last at or before its date,
  else the first. A file id any message of the conversation points at is
  never added twice. A picture or voice clip kept is a paragraph of its own (a blank line around it), so the page
  draws it above or below the words of its message, not beside them. Other attachments are listed by name:
  `[file not imported: report.pdf]`.
- Where a picture's link is shown as text: search snippets (cut by `ts_headline` in SQL or a window in Java) and the
  answer lines of find-in-conversation show it as its words in brackets, `[Sunset over the sea]` (`[image]`, `[video]`
  or `[audio clip]` without words). Only Java reads the pictures (`Snippets.pictureWords`, and
  `Snippets.headlinePictures` for what `ts_headline` returns), possessive so its time grows with the text, not its
  square, and under the snippets' shared deadline, after which the text is shown as it is. `ts_headline` works on the
  text as it is: the pictures' words in its snippet keep their marks, and a fragment begun in a picture's words or
  ended after or in its address shows them as words (as app.js `PROMPT_MEDIA_CUT` reads a cut one); one that ends in
  a picture's words keeps them as they are. (Rewriting the text in SQL before `ts_headline`, four `regexp_replace`
  without a deadline, made a page of 200 crafted chats take 106 s.)
  Related answers show it like a chat's card, a small mark with its words. Only the display changes, never the text.
- Lists that can't be read: when `conversation_asset_file_names.json` or `library_files.json` is broken or isn't the
  shape described above, the chats are imported without it and the import says once "The list of pictures in this
  download couldn't be read, so some pictures may be missing."
- Text alternative: the prompt (`metadata.dalle.prompt`, `metadata.generation.prompt`, the prompt sent to the
  picture tool), else the attachment's name, the library's `file_name`, or the list's name when it isn't a bare UUID
  or id; else "Picture you added" or "Picture made by ChatGPT". Voice clips: "Your voice message", "ChatGPT's spoken
  answer". On one line, `[` `]` as `(` `)`, a backtick as an apostrophe (it would start code), a backslash and a
  dollar sign as full-width ones, `＼` and `＄` (markdown.js would read an escape or a formula, `$E=mc^2$`, there and
  drop it), at most 500 characters.
- Three versions of each exchange (`ChatGptExport.Version`): EARLIER, exactly what imports wrote before; FILLED_IN,
  EARLIER with each marker line of a kept picture replaced by it (and a blank line around it), plus the kept voice clips
  and library pictures; FULL, also a marker for every picture not kept and the file names. An import saves FULL, unless
  the workspace holds that already, or holds a chat an earlier import saved for the same turn: the same source and
  conversation and the same time (the message's `create_time`, which the chat keeps as its date). That chat is one of:
  - **filled in already**: exactly FILLED_IN with the files at hand, so there is nothing to do;
  - **saved from parts of a split download**: it has a record (`prompt_entry.import_parts`, `SplitChat`) of the Markdown
    it shows each picture and voice clip with, as written (a text alternative can come from the file's name in the .zip,
    which only its own part gives), and of the ids it waits for (those `export_manifest.json` lists in a part
    not chosen). While its text is still exactly this exchange with the recorded files shown, an upload that brings only
    files it waits for puts them in, and one that brings nothing new and lacks only files of parts not chosen leaves it
    as it is. What a picture in the text stands for is read from the record, never guessed;
  - **without a record and still exactly EARLIER**: its question and answer become FILLED_IN, as 1.26.0 did.

  Filling in goes through `PromptService.fillInImported`, which leaves tags, dates (`updated_at` too), the star and
  everything else alone (highlights are found by their words, so they stay) and reads code, keys and checklists again.
  **This rewrites the text of chats imported before, only where their marker lines were (and the line breaks around
  them), where a voice clip was and at the end of an answer for a picture ChatGPT made; file names are not added to
  them.** An edited chat (`updated_at` differs from `created_at`: its text or tags saved in the editor, or a key blanked
  out) is never rewritten. While its text is still one of the three above (only its tags were saved, say) the turn
  isn't added again; where the words differ the exchange is saved as a new chat. Tag selected, the star and a move don't
  change `updated_at`: such a chat is still filled in and keeps them. Any other chat is left alone, and the exchange is
  saved as any other. A second import of the same download changes nothing. Turn
  boundaries follow EARLIER, so a message that holds only a file or a voice clip without words starts no exchange, as
  before.
- Missing pictures stay `[image not imported]`, so "Show the chats with missing pictures" is the search a saved search
  would run: the text `[image not imported]` (exact) in the ChatGPT chats of the import's workspace.
- Memory: the upload is copied to a temporary file as before; the .zip's directory and its two lists are read, then each
  picture is read alone, up to the size limit (`promptstore.attachments.max-bytes`, 100 MB), hashed and stored, once per
  import, in one array of the size the .zip gives it (a false size is read whole all the same) and streamed to the
  database, so a 100 MB voice clip needs about 116 MB at most, not 200 or 300: a size is only a claim, so 256 KiB is set
  aside first and twice as much each time it fills, until the size is at most 8 times what came, so a sender that stops
  holds at most 8 times what it sent. An upload is read as it comes: its Content-Length only refuses a claim over the
  limit, so memory follows what was sent. A file over the limit is counted and named in the problems, never stored
  partly. A known file isn't sent to the database again, but an import of the same download again reads and hashes every
  picture again to find that out (the result says "All 4 pictures were already kept").
- Limits, so a crafted .zip costs little: a .zip of more than 100,000 entries is refused; names over 1,024 characters
  (folders included) are left out, and a .zip whose other names come to more than 16 million characters is refused; the
  directory is walked twice an entry at a time (the export's folder, then each name once with the copy found, compared
  as they come), so only one key per name, in a sorted map, is kept, and an id is found as a name, as a name plus
  `.dat`, or as the start of a name before a - _ or . within its first 100 characters (at most 64 names looked at); the
  two lists are read an entry at a time and give at most 100,000 names and pictures made, 2,000 of them per chat. One
  import reads at most about twice the uploaded file's size of pictures and voice clips (plus 16 MiB), at most 16 GiB
  and 50,000 files (`promptstore.import.max-media-bytes` and `-files`, or `PROMPTSTORE_IMPORT_MAX_MEDIA_BYTES` and
  `PROMPTSTORE_IMPORT_MAX_MEDIA_FILES`; checked at start, as is `PROMPTSTORE_ATTACHMENTS_MAX_BYTES`, at most 1 GiB; when
  one stops an import, the problems name the setting that raises it), and no file that unpacks to more than 20 times its
  packed size (past 1 MiB): real pictures and sound hardly pack. The size the .zip gives a file is not trusted: reading
  stops at the limit. Nor is the packed size it gives: the packed sizes of the files read can't add up to more than the
  upload, and once they do every file from there on counts as too packed. Each limit is counted in the result and said
  once in the problems. Library pictures are placed by date with one sort of the chat's exchanges, not a pass per
  picture.
- Text: a character written as its two UTF-16 halves (CESU-8, seen in ChatGPT downloads) is read as the one character
  it is (`SurrogatePairsInput`); before, the whole download was refused as invalid JSON. It works on 64 KiB at a time
  and passes a piece without an `ED` byte on as it is, so it costs next to nothing (50 MB in well under a second).

## Consequences

- Keeping pictures needed no migration; split downloads add one (V46, one nullable column). Pictures travel with
  backups and count in Space used as stored files already do.
- A newer download that holds a picture an earlier one lacked doesn't change the saved chat: it adds the exchange again
  (the owner's decision of 2026-12-22, kept when split downloads came). One case stays as in 1.26.0: a chat without a
  record whose text is still exactly what imports wrote before pictures were kept (only pictures with a marker line
  missing, no file names) is filled in, because its text can't say which import wrote it.
- The record only ever lets a chat be recognised or filled in. Backups don't carry it, so a restored chat has none:
  apart from the case above, parts chosen later add it again and don't change it. A chat deleted and put back from the bin keeps it. When nothing
  is missing any more the chat waits for nothing; what it shows stays recorded, so that choosing fewer parts again adds
  nothing.
- A turn is recognised by its time, so one without a time, or one a later download dates differently (not seen; not
  checked with two real downloads), is added again rather than changed.
- Backups load every stored file in memory (`BackupRepository.attachments`); a picture library of several hundred MB
  can exceed the installed service's 512 MB heap. Not changed here (PBACKUP-14 works in `backup`); needs a story.
  Since done in PBACKUP-30, the same release: backups and restores stream
  ([ADR 5](0005-streamed-backups-and-restores.md)).
- Downloads in several parts and .zip files over 4 GiB with wrapped offsets: PBACKUP-18 and PBACKUP-19.
