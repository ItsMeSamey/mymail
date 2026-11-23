# Current fork status

Snapshot: 2026-11-23, source
`4268637ef7d393faaec39db6086408667bb7b2f6`.
Email is pinned to version **0.1.0**, version code **4**; application ID is
`app.smallthings.email` (`app.smallthings.email.debug` for debug).

Reviewed settings/privacy, native palette, motion, saved-state compatibility,
orphan-resource and scoped OAuth error changes are applied in source. The new
integrated RD APK and affected tests are still pending at this snapshot. Source
review is not a successful build, device check or visual-parity result.

The first RD build of this revision stopped at
`:build-plugin:generatePrecompiledScriptPluginAccessors` with a
`java.util.concurrent.TimeoutException`, before application compilation. It
produced no runtime dependency inventory or APK. The retry uses a later pinned
revision and the warmed cache, with a stack trace enabled.

## Working locations and build workflow

- Edit and commit on CM: `/data/data/com.termux/files/home/projects/email`.
- Private repository: `ItsMeSamey/email`, branch `fork/native-email`.
- Build on RD: `/mnt/downloads/dev/ai/email`, using the supported task-local
  JDK 21 and Android SDK `/home/a/.android/sdk`.

Ordinary unsigned debug build:

```sh
./gradlew -PunsignedDebug=true :app-email:assembleFossDebug
```

Optimized unsigned debug build:

```sh
./gradlew -PunsignedDebug=true -PoptimizeDebug=true :app-email:assembleFossDebug
```

Follow `AGENTS.md` and freeze the source revision for each build. Signing keys
stay on CM. Hash-verify the unsigned APK transferred from RD, sign on CM with
the existing key, then check artifact and update compatibility before installing.
Preserve the personal app's package, certificate and data. Use isolated synthetic
fixtures for physical-device tests and remove their temporary QA apps afterward.

## Evidence and limits

- The **8,906,111-byte** optimized release in [APK_SIZE.md](APK_SIZE.md) is a
  historical artifact from earlier source. It is not the size of this snapshot.
  The measured 30.09% packaging reduction was mostly DEX ZIP compression; it
  does not prove startup, memory, installed-space or visual improvements.
- [source-footprint.json](source-footprint.json) measures this snapshot's tracked
  Kotlin/Java production-source scope: 2,229 files, 7,689,542 bytes and 192,219
  physical lines, versus 2,803 files, 8,341,101 bytes and 222,920 lines upstream.
  That is 30,701 fewer physical lines (13.772%) and 651,559 fewer source bytes
  (7.811%). It excludes the external native UI library, resources and other
  dependencies; it is not an APK, reachable-code or performance measurement.
  The earlier 35,065-line reduction belongs to the exact historical
  [63a9872 report](source-footprint-63a9872.json).
- The old-producer/unminified-consumer recipient and nested Parcel/Bundle probe
  passed for its recorded APK pair. The final optimized consumer and actual
  composer lifecycle checks remain pending. See
  [recipient serialization](../release-verification/recipient-serialization-r8.md).
- Existing UI captures, source council reviews and test results remain scoped
  to their recorded revisions, artifacts and fixtures. They do not establish
  complete rendered parity or a passing test suite for this snapshot.
- Earlier OAuth callback-routing checks established the bounded routing fix.
  Successful authenticated sign-in on the new integrated APK remains unverified.
  The scoped upstream #11916 notification/null-race change does not establish
  that every refresh or spinner failure is fixed.
- [UPSTREAM_BUGS.md](../UPSTREAM_BUGS.md) and the review records preserve historical
  issue/test evidence. They are not claims that all upstream bugs are fixed or
  that every reviewed change has passed runtime validation.
