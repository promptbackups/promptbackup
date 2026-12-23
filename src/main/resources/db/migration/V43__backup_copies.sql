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
    -- why the last try failed: 'unplugged' (the folder's drive isn't there), 'missing' (the drive is, the folder
    -- isn't), 'denied' (PromptBackup may not see or write to the folder), 'unusable' (it never can be: a network
    -- folder, Google Drive's own drive, the backups folder; why in problem_detail) or 'failed' (anything else, said in
    -- problem_detail); null once a copy or a check worked
    problem text check (problem in ('unplugged', 'missing', 'denied', 'unusable', 'failed')),
    problem_detail text,
    tried_at timestamptz,
    -- 'failed' tries in a row: each makes the next background try wait longer (a whole backup isn't copied again every
    -- few minutes); a new backup is still tried at once
    failures integer not null default 0 check (failures >= 0)
);

-- The files this PC wrote to a folder of copies: its copies (name there, size, SHA-256) and the temporary files of
-- copies under way (temporary). "Keep only the newest N copies" deletes only these copies, and only while a file still
-- has the size and SHA-256 written down here: other PCs' backups in a synced folder, exports of the same name and
-- every other file are never deleted. The copies list marks these as made by this PC. A temporary file left behind
-- (the service stopped half way) is deleted before the next copy to that folder. Like backup_copies, it belongs to
-- this PC: backups don't carry it.
create table backup_copy_file (
    folder text not null,
    name text not null,
    size bigint check (size >= 0),
    sha256 text check (sha256 ~ '^[0-9a-f]{64}$'),
    made_at timestamptz not null default clock_timestamp(),
    temporary boolean not null default false,
    primary key (folder, name),
    check (temporary or (size is not null and sha256 is not null))
);
