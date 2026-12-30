# Changelog

## Unreleased

- `exchangeFlow` and `connectionFlow` hand out the log as a `Flow`: what was recorded, then
  each new one live. Adds `kotlinx-coroutines-core` (floor 1.7.3) as an `api` dependency.
- **Breaking:** `awaitExchange` and `awaitConnection` are gone:
  `withTimeoutOrNull { exchangeFlow.first { … } }` does the same and composes.
- `InterposeProxy.clear()` forgets the recorded connections and exchanges, so a test can start
  from an empty log, and frees the response bodies a long suite would otherwise hold.
- A tunnelled or cleartext connection now ends for the client as soon as the origin closes
  it, rather than up to a minute later; a body delimited by the close no longer hangs.

## 0.1.0

Initial release.
