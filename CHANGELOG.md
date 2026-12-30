# Changelog

## Unreleased

- `exchangeFlow` and `connectionFlow` hand out the log as a `Flow`: what was recorded, then
  each new one live. Adds `kotlinx-coroutines-core` (floor 1.7.3) as an `api` dependency.
- **Breaking:** `awaitExchange` and `awaitConnection` are gone:
  `withTimeoutOrNull { exchangeFlow.first { … } }` does the same and composes.

## 0.1.0

Initial release.
