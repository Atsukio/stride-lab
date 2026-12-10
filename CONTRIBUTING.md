# Contributing

Thanks for helping with Stride Lab. [AGENTS.md](AGENTS.md) holds the full working notes (rules, gotchas, code
map); this page is the short version.

## Commit messages

Every commit follows [Conventional Commits](https://www.conventionalcommits.org/): a lowercase type, a colon,
then a short imperative description.

```text
feat: add a shutter speed setting for recording
fix: stop compare players freezing when the screen opens
perf: run four pose detectors side by side
docs: note the leg swap probe
```

Types used here: `feat`, `fix`, `perf`, `refactor`, `test`, `docs`, `chore`, `build`, `ci`. Add a body when the
reason isn't obvious from the description.

## Before you commit

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug   # must pass, with no new lint warnings
```

- Everything stays on the phone: no internet permission, analytics or cloud services.
- When a dependency or bundled asset changes, update [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and the
  in-app licences; when data, permissions or sharing change, update [PRIVACY.md](PRIVACY.md).
- Never commit real people's running clips or anything made from them.
