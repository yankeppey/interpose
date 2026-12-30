# Changelog

## Unreleased

- `exchangeFlow` and `connectionFlow` hand out the log as a `Flow`: what was recorded, then
  each new one live. Adds `kotlinx-coroutines-core` (floor 1.7.3) as an `api` dependency.
- **Breaking:** `awaitExchange` and `awaitConnection` are gone:
  `withTimeoutOrNull { exchangeFlow.first { … } }` does the same and composes.
- `InterposeProxy.clear()` forgets the recorded connections and exchanges, so a test can start
  from an empty log, and frees the response bodies a long suite would otherwise hold.

## 0.1.0

Initial release.
