<!-- Thanks for helping. CONTRIBUTING.md explains the checks below. -->

## What and why

<!-- What changes for the people who use PromptBackup, and why. Link the issue if there is one. -->

## How it was tested

- [ ] A test that fails without this change
- [ ] `mvn test`, plus the other checks in CONTRIBUTING.md for the parts this touches
- [ ] No new compiler warnings (the build fails on one)

## Promises kept

- [ ] Nothing leaves the user's PC unless they turn on Sync to cloud; the browser extension sends nothing without a click
- [ ] Updates keep every chat and setting; database changes are a new migration that only adds
