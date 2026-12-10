# Testing Mail

From the repository root, run Mail’s host tests on the Foss debug variant. Add a Gradle test filter to exercise a particular behavior.

```sh
./gradlew :app:testFossDebugUnitTest
./gradlew :app:testFossDebugUnitTest --tests '*ImapServerSettingsValidatorTest'
```

Build the standard instrumentation companion for Mail with `./gradlew :app:assembleFossDebugAndroidTest`. For device tests, the [QA worktree guide](../../tools/qa/README.md) prepares the current native tests under a separate application ID. It also gives the source revision for replaying historical visual captures and reader diagnostics. Follow the [project instructions](../../AGENTS.md) before any device operation.

The [original capture protocol](https://github.com/ItsMeSamey/email/blob/0cf0cad96185d4fbcca69c95704fdb913968809d/docs/visual-parity/HARNESS.md) covers build identity, window selection, evidence retention and removal of the QA app. Use the isolated application ID for synthetic tests.

## Demo mailbox

Put synthetic messages in `app/src/demoMail/resources/mailbox/<folderServerId>/<messageId>.eml`. After adding, removing or moving messages, run `cargo run --locked --manifest-path scripts/mail-tools/Cargo.toml -- demo-mailbox` from the repository root to regenerate the mailbox’s `contents.json`.

## Debug logs

In a debug build, open **Settings → Debugging**. In its menu, choose **Export logs** for the app’s logcat output, then select a destination. To collect sync events, enable **Enable sync debug logging** before reproducing the issue and choose **Export Sync logs** for that separate file.

## Code coverage

Coverage is opt-in. The app configures Kover with JaCoCo and checks the application totals. Run verification or request an HTML report using the same coverage setting.

```sh
./gradlew -PcodeCoverageDisabled=false :app:koverVerify
./gradlew -PcodeCoverageDisabled=false :app:koverHtmlReport
```

See [the app quality configuration](../../gradle/app-quality.gradle) for configured bounds and exclusions.
