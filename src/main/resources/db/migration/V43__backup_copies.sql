-- Backup & restore > Also keep a copy in...: the folder on this PC that gets a checked copy of each backup (another
-- drive, a USB drive, or a folder that OneDrive or Google Drive syncs), and how the last copy went. One row; no row
-- means no folder was chosen. It belongs to this PC: backups (BackupDocument) don't carry it, and updates keep it like
-- every table.
create table backup_copies (
    id smallint primary key default 1 check (id = 1),
    folder text not null,
    chosen_at timestamptz not null default now(),
    -- "Keep only the newest N copies": null (the default) deletes nothing there
    keep_newest integer check (keep_newest between 1 and 1000),
    -- the newest backup copied (its name here, its name there) and when; null until the first copy
    copied_name text,
    copied_as text,
    copied_at timestamptz,
    -- why the last try failed: 'missing' (the folder isn't there), 'denied' (PromptBackup may not write there) or
    -- 'failed' (anything else, said in problem_detail); null once a copy or a check worked
    problem text check (problem in ('missing', 'denied', 'failed')),
    problem_detail text,
    tried_at timestamptz
);
