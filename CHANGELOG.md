# Changelog

All notable changes to `hauler` are documented here. This project adheres to
[semantic versioning](https://semver.org/).

## Unreleased

### Changed

- **The default console format (`DefaultFormat` / `defaultFormat`, used by
  `route(...)` when no formatter is passed) now prints each line differently.**
  It never printed the box's level, and when `Box.threadName` was null it printed a
  literal `(null)` — which is every line on js, wasmJs and all native targets unless
  a `CallSign` is installed, since only JVM has a thread name to fall back to (#48).
  The level now follows the timestamp, and the ` (thread)` segment is left out when
  there is no thread name. Anything that parses the default output needs updating.

  ```
  before:  2026-03-20T05:46:40 (null) MyClass - Something happened
           2026-03-20T05:46:40 (main) MyClass - Something happened
  after:   2026-03-20T05:46:40 INFO MyClass - Something happened
           2026-03-20T05:46:40 INFO (main) MyClass - Something happened
  ```

### Fixed

- `LoadingDock.attach` / `Deliveries.forwardTo(LoadingDock, …)` returned before
  subscribing, so on the hot `replay = 0` `Garage.deliveries` every box logged
  between the call returning and the collector starting was silently dropped
  (300 of 300 in a JVM probe). `DropBox.attach` / `forwardTo(DropBox, …)` had the
  same window, narrower (3 of 2000). Both now return already subscribed (#65).
  No signature change.
- `DropBox.attach` / `forwardTo(DropBox, …)` on an already-cancelled scope no
  longer hangs waiting for a collector that never starts (#65).
- A `CustomerPickup` now stops when its `Warehouse` closes, or when the scope passed
  to `deliveries(...)` is cancelled. Its collector used to keep running until the
  pickup itself was closed (#66). Boxes it had already buffered can still be read
  with `get`; boxes it had not collected yet are lost, and a pickup requested after
  the close stays empty.

## 0.4.3

The first release published through the reworked signing path (#76). It also
adds one public API, `Garage.droppedBoxes` (#45), which is additive.

### Fixed

- A `CustomerPickup` (`recurringCustomerPickup`, `dumpCustomerPickup`, and so
  `withPickup` / `dumpWithPickup`) now buffers up to the larger of
  `DeliveryRates.defaultBoxRetention` and `defaultPaletteSize` boxes between
  polls, instead of `defaultPaletteSize` alone. Under the defaults the Warehouse
  replays 1000 boxes but a pickup held only 500, so the polling dump silently
  dropped the oldest half of the replay (#69). The worst-case buffer per open
  pickup is now 1000 `Box` references by default (was 500). Lowering either
  setting no longer shrinks a pickup below the other, so to bound pickup memory
  you now have to lower both.
- `Garage.rootHauler` discarded a box whenever a subscriber of `Garage.deliveries`
  was more than 64 boxes behind, and nothing recorded it: `tryEmit`'s result was
  ignored (#45). Every such drop is now counted in the new
  `Garage.droppedBoxes: StateFlow<Long>`. The hauler is still lossy by design (it
  never suspends the logging call); the loss is now observable and documented.

- `CustomerPickup.get(maxEntries)` with a negative `maxEntries` emptied the pickup's
  buffer before failing, so one bad call (local, or from any remote client, since
  `maxEntries` is an RPC parameter) discarded every buffered box (#68). A negative
  value is now rejected up front with `IllegalArgumentException("maxEntries must be
  >= 0, was …")` and the buffer is left intact. The call still fails, as it did
  before; only the loss is gone. `maxEntries = 0` is unchanged: it returns nothing
  and keeps the buffer.

### Documented

- `Garage.deliveries` is hot with `replay = 0`: a box emitted while nothing is
  collecting is delivered to no one, and is not counted as dropped (#45).

### Tooling

- The release workflow no longer passes the Maven Central credentials or the GPG
  passphrase as `-P` arguments on the gradle command line, where they sat in the
  runner's process list for the whole build. The Central username and token are
  `ORG_GRADLE_PROJECT_*` environment variables. The passphrase is written as
  `\uXXXX` escapes to the user `gradle.properties` (mode 600), and a final
  `if: always()` step deletes it (#76).

## 0.4.2

### Dependencies

- Upgraded ksrpc `1.1.1` → `1.1.4` (`ksrpc-core` / `ksrpc-flow` / `ksrpc-sockets` /
  `ksrpc-ktor-client` / `ksrpc-ktor-websocket-client` and the
  `com.monkopedia.ksrpc.plugin` Gradle plugin).
- Aligned to Kotlin `2.4.10` and kotlinx-coroutines `1.11.0` to match ksrpc 1.1.4
  and avoid klib skew.

### Changed

- On JVM, the suspend `Hauler.ship` path now falls back to the current thread name
  for a log's `threadName` when no `CallSign` is present, matching the existing
  `AsyncHauler.ship` behavior — the two entry points now attribute logs consistently
  (#13).

### Removed (may affect consumers)

- Four dependencies that `hauler` did not use were dropped from the published
  `hauler-jvm` POM (#6): `org.jetbrains.kotlin:kotlin-reflect`,
  `org.slf4j:slf4j-api`, `com.github.ajalt.clikt:clikt-jvm`, and
  `ch.qos.logback:logback-classic`.

  They were declared `implementation` in `jvmMain`, which publishes as **runtime**
  scope, so they were on the runtime classpath of every consumer. **If you were
  resolving any of them transitively through `hauler`, declare them directly.**
  `logback-classic` is the one most likely to bite: without it SLF4J has no
  binding, which surfaces as `SLF4J: No providers were found` and silently
  discarded log output rather than as a build failure.

  A library should not have been exporting a logging backend, so the removal is
  intentional and stays — but it is a consumer-visible change and the 0.4.2 notes
  originally filed it as internal.

### Internal (no public API change)

- Deduplicated `withPickup` / `dumpWithPickup` into a shared private polling helper (#10).
- `List<Box>.pack()` now delegates to the internal `LogPacker`, removing duplicated
  interning logic (#11).
- `Garage.route` defaults its formatter to the `DefaultFormat` constant, consistent
  with the other `route` overloads (#12).
- Removed vestigial `inline` from non-inlinable log helpers (#5); suppressed the
  expect/actual-classes Beta warning via `-Xexpect-actual-classes` (#7).
  (The unused-JVM-dependency half of #6 is listed under Removed above — it changes
  the published POM, so it is not internal.)

### Tooling

- Brought the codebase to ktlint-clean and added a pull-request / main CI workflow that
  builds, tests, and runs apiCheck + ktlint on every PR (#8, #9).
- Pinned the JS/Wasm toolchain's Node.js to 24.10.0 to sidestep a Kotlin 2.4.10 default
  (Node 25) that the transitive `nanoid` npm dependency rejects, so the Wasm npm install
  succeeds locally and in CI.

_No source-level API changes in this release, and the JVM ABI dump (`hauler/api/hauler.api`)
is unchanged from 0.4.1. Two caveats keep this short of a drop-in replacement._

_First, the published `hauler-jvm` POM dropped four runtime dependencies (see **Removed**
above). **Re-resolving your dependencies against 0.4.2 is what surfaces that loss** — if you
were relying on any of the four transitively, they leave your runtime classpath at the point
your build tool reads the new POM. A build that reuses an already-resolved classpath will not
notice._

_Second, the native/JS/Wasm ABI was **not** verified across the Kotlin 2.4.0 → 2.4.10 bump:
`klibApiCheck` is not currently an effective gate, so no klib baseline was compared. The JVM
surface is unchanged and checked; the other ten published artifacts are unverified rather
than known-good._
