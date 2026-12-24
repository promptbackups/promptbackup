# 13. Removing the cloud copy

- Status: accepted (PBACKUP-37)
- Date: 2026-12-24

## Context

"Remove the cloud copy" promises to delete everything sync sent. It deleted what this computer's own records listed, so
after a restore, or from a second computer, chats and notes stayed in the cloud.

## Decision

**The cloud marks what sync creates** (`prompt_entry.sync_made`, `note.sync_made`, V51), and removal deletes every
marked row of the account. A sync id can't serve as the mark: every row has one, also those saved straight into the
cloud. A row that was already there when sync sent the same words is not marked.

**Removal signs the account's other computers out** of the cloud. AI tools' tokens stay.

| Option | For | Against |
| --- | --- | --- |
| Leave the other computers signed in | Nothing changes on them | The next chat written or edited there goes back up, so the copy returns without anyone asking |
| **Sign them out (chosen)** | Nothing returns until someone signs in on a computer again and confirms the upload | Each computer has to sign in again to sync |

A computer signed out this way finds out when it next asks the cloud: at its next run that has something to send, at
**Sync now**, or else within about an hour, with the hourly question about the plan (an idle PC asks no more often).
Until then it still shows what it last knew. It then turns sync off and says it was signed out. What is on it stays.

## Consequences

- The cloud must be deployed before the desktop that calls `POST /api/sync/remove-made` is released.
- Chats wait 30 days in Recently deleted and can be restored; notes are deleted at once, as everywhere else.
- A chat sync created and someone then changed in the cloud is still removed.
- A chat sync made that is then saved straight into the cloud as well (the same words, or one of the person's restored
  from Recently deleted onto it) is theirs from then on: the mark is cleared and it gets a new sync id, so neither
  removal nor a later edit or delete on the computer touches it. The next edit there goes up as a copy of its own.
- Only a computer's token or a signed-in browser may ask (`remove-made`, `remove-names`). An AI tool's token is refused.
- A computer's token can now remove every synced chat and note of the account and sign the other computers out, not
  only delete what it knew the ids of.
- An upload another computer has under way when the removal runs (one request of at most 100) can still land after it.
  Signing in and removing again takes it.
