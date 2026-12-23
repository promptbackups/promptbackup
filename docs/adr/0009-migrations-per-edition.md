# 9. Database migrations that the two editions number differently

- Status: accepted (PBACKUP-37, PBACKUP-38)
- Date: 2026-12-23

## Context

The desktop app and the cloud edition share one schema and, until now, one folder of migrations. Then both gave a
different change the number 45: the desktop released `V45__prompt_library` (1.27.0), while the live cloud database had
already run `V45__sync` and `V46__sync_sign_in`. A migration that has run can't be renamed or edited (Flyway compares
version, name and checksum), and applying changes out of order would hide the next such mistake.

## Decision

`db/migration` keeps only what both editions run: V1 to V44. Each edition has its own folder for the numbers they
disagree on, holding the same files byte for byte under its own numbers:

| Change | Desktop (`db/edition/desktop`) | Cloud (`db/edition/cloud`) |
|--------|--------------------------------|----------------------------|
| Prompt library | V45 (released) | V47 |
| Import parts, `V46__import_parts` (1.28.0) | V46 (not merged yet) | V48 (not merged yet) |
| Sync to cloud | V47 | V45 (live) |
| Signing in to sync | V48 | V46 (live) |

From V49 on, a migration goes in `db/migration` again and both editions run it.

The desktop's locations are in `application.properties`, the cloud's in `application-cloud.properties` and in
`AccountSchemas` (each account's own schema). `EditionMigrationsTest` holds this up: nothing else in the shared folder
before V49, each pair identical, the released files unchanged, and both editions ending with the same database.
`CloudUpgradeTest` and `EditionMigrationsTest` update a copy of the live cloud's schema and of a 1.27.0 desktop with rows
in them.

| Option | For | Against |
|--------|-----|---------|
| **A folder per edition (chosen)** | Nothing that ran changes; no Flyway setting loosened | Two copies of each change, kept equal by a test |
| Renumber the cloud's to V46 and V47 and repair its history | One folder | Edits the live database's history by hand, once for every account's schema |
| `outOfOrder` | One folder | Two files can't share a number at all; and it hides later numbering mistakes |

## Consequences

- **A desktop release with sync needs the 1.28.0 import migration first.** A database that has run V47 refuses to
  start once a V46 appears (Flyway does not apply versions below the newest one). So the import migration must be in
  `db/edition/desktop` (V46) and copied to `db/edition/cloud` (V48) before any build with sync runs against a database
  that is kept. To add it: move it out of `db/migration` if it arrives there, copy it byte for byte as V48, and add the
  pair to `TWINS` in `EditionMigrationsTest`.
- A new change before V49 is not allowed; after V48 the next one is V49.
