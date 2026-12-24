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

- **Finding copies:** only stretches of a kept length that start and end where a word does are hashed. A private key may
  go over lines; nothing else does. 2 million characters with 500 kept values take about 1.5 s.
- **Also kept:** the value without punctuation a line of code put after it, and without `*`, `_` and backticks (as a
  title holds it); the beginning of it that a name cut to fit ends with, unless that reads like a word; in small
  letters where a tag the user chose holds it. Each only from 8 characters, as a shorter one is soon guessed.
- **Already sent:** `sync_sent.blanked` is how many values there were when a row was masked. With more, the next run
  masks every sent chat and note again and sends those that differ. Values are kept before a chat is changed, and read
  by sync after the chat is read, so a blank-out during a run is not lost.
- **Backups carry them** (`blankedSecrets`), so a restore on a new computer does not send the copies in clear. The cloud
  keeps none.

## Consequences

- A value the check took for a secret by mistake, or an ordinary word that was one (`postgres` in a database address),
  is masked wherever it stands in the cloud copy. The computer's text is not touched. There is no way in the app to
  take a value back.
- The SHA-256 is not salted or slowed down: whoever has the database or a backup file can test guesses against it, and a
  weak password can be recovered. A blanked-out password that others may have seen should be changed.
- Still sent in clear: copies under 8 characters; inside a longer word; in other capitals; encoded or escaped
  differently; a part of the value, unless a name held it when it was blanked out; a tag in small letters added later;
  values blanked out before 1.29.0; a password removed by editing the chat instead of **Blank out**; and what the check
  never recognised and nobody blanked out.
- After a blank-out, **Sync to cloud** counts everything sent as waiting until the next run has looked at it.
