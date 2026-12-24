# 11. Deleting a cloud account while it is in use

- Status: accepted (PBACKUP-33)
- Date: 2026-12-24

## Context

`DELETE /api/account` removed the account row, then dropped its schema in a second statement. The drop waits for
whatever is using the tables (a download still being sent, a save), so it could time out or be chosen as a deadlock's
victim: the account was gone and its chats stayed. A request still running when the schema was dropped also fell through
its `search_path` to the tables of `public`, and could store a chat there.

## Decision

| Option | For | Against |
| --- | --- | --- |
| **One transaction, refused while the account is in use (chosen)** | Both go or neither; a running download is never cut off; plain SQL | Someone deleting during a download has to try again |
| End the database sessions that use the schema | Deleting always works | Cuts off the download of the data about to be deleted; a session can't be told apart by account without more state |
| Mark as deleted, drop later in a job | Answers at once | Needs a migration and a job; the chats stay until it runs |

1. `AccountDeletion` locks every table of the schema (`lock_timeout` 2 s), then deletes the account row and drops the
   schema in the same transaction. A deadlock is tried again, up to five times; anything still in use answers 409 with
   nothing deleted. The same lock is taken once before billing is touched, so a subscription is not cancelled for an
   account that then stays.
2. `AccountSchemas.retire` stops a request already past the door from building the schema again. This relies on there
   being one server instance (`cloud/deploy.ps1`, `--max-instances=1`).
3. At each start, every table of `public` gets `CHECK (false) NOT VALID` (`cloud_keeps_no_chats`): no row can be
   inserted or updated there, whichever way a request arrives.

## Consequences

- A later migration in `db/migration` must not insert literal rows (seed data) into its tables: it would fail on
  `public` at start-up. `INSERT ... SELECT` from the empty tables is fine.
- The constraints stay after a rollback to an earlier release. That release does not write to `public` on purpose.
- `NOT VALID` leaves rows already in `public` as they are, and schemas left behind by the old delete are not dropped:
  both are for the owner to look at.
