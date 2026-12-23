# Contributing to PromptBackup

Thanks for helping. A few rules keep PromptBackup what it is:

- **Private by design.** The app sends nothing over the internet unless its user turns on Sync to cloud. The browser
  extension sends nothing without a click. A change that breaks this won't be merged.
- **Nothing gets lost.** Updates keep every chat and setting. Database changes go in a new Flyway file
  (`src/main/resources/db/migration/V<n>__*.sql`, numbered V49 or later: [why](docs/adr/0009-migrations-per-edition.md))
  that only adds; a migration that has shipped is never edited. Chats are stored byte for byte: never trim or normalise
  them.
- **Plain words.** Buttons, messages and documentation say what happens in everyday language.

> [!TIP]
> **Run PromptBackup from the code in three steps: see the [quick start](QUICKSTART.md).**

## Before you open a pull request

1. For anything bigger than a small fix, open an issue first so we can agree on the approach.
2. Add a test that fails without your change.
3. Run the checks:
   - `mvn test` (needs Docker: the tests start PostgreSQL in a container)
   - `node scripts/test-markdown.js` and `node --test chrome-extension/test/*.test.mjs`
   - for the Windows installer: `powershell -ExecutionPolicy Bypass -File installer\test\installer-scripts.tests.ps1`
   - for the website: `node build.mjs --emulators` and then `npm test` in `website/` (needs the Firebase CLI and Java)

   On Windows, `powershell -ExecutionPolicy Bypass -File scripts\check-all.ps1` runs most of them.
4. Keep the build free of compiler warnings: it fails on one. Fix the cause; when one really can't be fixed (an API
   that is deprecated but still needed), silence only that warning, as close to it as possible, with a comment that
   says why.
5. Your contribution is licensed under the GNU General Public License, version 3 or later, like the rest of
   PromptBackup.

Everyone taking part follows the [code of conduct](CODE_OF_CONDUCT.md).

## Security problems

Please don't open a public issue: see [SECURITY.md](SECURITY.md).
