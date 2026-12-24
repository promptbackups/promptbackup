# 14. Copies of a blanked-out value are masked by sync, not rewritten on the computer

- Status: accepted (PBACKUP-37)
- Date: 2026-12-24

## Context

**Blank out** replaces a key or password where the check found it. Copies elsewhere stay, often where nothing marks them
as a password ("Because X is too short"). Sync found such a copy only next to the marked place, so blanking out made it
send in clear what it had masked before.

## Decision

**Keep of each blanked-out value its SHA-256 and length** (`secret_blanked`, `V53`), never the value, and have sync mask
every exact copy in everything it sends: questions, answers, conversation names, titles, notes, tags, workspace and
notebook names, in whichever chat or note. Nothing else on the computer is rewritten.

| Option | For | Against |
| --- | --- | --- |
| Rewrite the other copies on the computer too | Gone everywhere | Misses chats grouped only by time; a false positive rewrites matching code and config for good |
| Keep the value, encrypted | Also finds parts and other capitals | The value stays on the computer and in backups, after the person asked to remove it |
| **Keep SHA-256 and length (chosen)** | No value kept; works on any chat; the computer's text is untouched | Exact copies only; the hash can be guessed at |

- **Not kept:** a value under 8 characters, as it is soon guessed, or one that reads like a word or a name in code,
  whatever punctuation or brackets close it: letters only or words joined by `-`, `_`, `.` or `/` (`postgres`,
  `GOOGLE_CLIENT_SECRET`, `process.env.API_TOKEN`), a member such as `input1.value` or `john.smith2024`, or a name such
  as `api_key_v2` or `my_pass_12`. Masked wherever it stands, it would be taken out of chats that merely say it, and
  nothing takes a value back. Sync then blanks it only where the check recognises it.
- **The question says which:** `secret_finding.copies_masked` (`V54`) is set when the value is found: whether the value
  itself, without what was put after it, will be kept. The question before blanking out then says that sync masks the
  exact copies, or that it can send them, or how many of each. A finding without the answer counts as "can send".
- **Finding copies:** only stretches of a kept length that start and end where a word does are hashed. A private key may
  go over lines; nothing else does. 2 million characters with 500 kept values take about 1.5 s. A run of sync reads the
  list once, and again only when more was blanked out meanwhile.
- **Also kept:** the value without the punctuation, and without the brackets too, that a sentence or a line of code put
  after it, and without `*`, `_` and backticks (as a title holds it); the beginning of it that a name cut to fit ends
  with; in small letters where a tag the user chose holds it. Each under the same two rules.
- **Already sent:** `sync_sent.blanked` is how many values there were when a row was masked. With more, the next run
  masks every sent chat and note again and sends those that differ. Values are kept before a chat is changed, and read
  by sync after the chat is read, so a blank-out during a run is not lost.
- **Backups carry them** (`blankedSecrets`), so a restore on a new computer does not send the copies in clear. A restore
  fills the list to 10,000 rows of 200 different lengths at most, what is there included, and leaves out the rest: every
  length is hashed at every word of every chat sent, so a made-up file must not make that endless. The cloud keeps none.

## Consequences

- Accepted limit: short values and word-like values are not masked. The question before blanking out says that sync can
  send their copies. Blanking such a value out can even let a copy go that sync masked before: sync masks a copy that
  nothing marks only beside a marked place in the same chat or note, and blanking out takes that place away.
- Accepted limit: a value the check took for a secret by mistake, and that reads like neither a word nor a code name
  (a build number, a resource path with digits), is masked wherever it stands in the cloud copy. The computer's text is
  not touched. There is no way in the app to take a value back.
- Accepted limit: the SHA-256 is not salted or slowed down, so whoever has the database or a backup file can test
  guesses against it, and a short or weak password can be recovered. A blanked-out password that others may have seen
  should be changed.
- Still sent in clear: copies of words, joined words and code names, also where one was a real password (an app
  password of 16 letters, say); copies under 8 characters; inside a longer word; in other capitals; encoded or escaped
  differently; a part of the value, unless a name held it when it was blanked out; a tag in small letters added later;
  values blanked out before 1.29.0; a password removed by editing the chat instead of **Blank out**; and what the check
  never recognised and nobody blanked out.
- Copies already in the cloud's Recently deleted are not masked, as sync sends only what is not deleted: empty it there.
- After a blank-out, **Sync to cloud** counts everything sent as waiting until the next run has looked at it.
