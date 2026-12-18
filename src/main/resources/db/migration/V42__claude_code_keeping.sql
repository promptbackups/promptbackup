-- Claude Code sessions kept automatically: Claude Code's SessionEnd hook hands each session to the app, which imports
-- it like Backup & restore's import. One row: whether keeping is turned off, when Connect AI tools put the hook in and
-- when the hook took itself out, and what the last hand-overs did, for the line in Backup & restore. A missing row
-- means nothing happened yet.
create table claude_code_keeping (
    id smallint primary key default 1 check (id = 1),
    turned_off boolean not null default false,
    turned_off_at timestamptz,
    hook_added_at timestamptz,
    hook_removed_at timestamptz,
    last_kept_at timestamptz,
    -- one run of the hook hands over several sessions: last_added adds up what that run added
    last_round text,
    last_added integer not null default 0,
    sessions_kept bigint not null default 0
);
