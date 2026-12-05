# Isolated native instrumentation

From the Mail checkout, run:

```sh
python3 tools/qa/prepare.py ../mail-native-qa
cd ../mail-native-qa
./gradlew :app:assembleFossDebug :app:assembleFossDebugAndroidTest
```

The detached worktree uses the current commit and its checked-in Android tests. The target is `app.smallthings.email.nativeqa` and the companion is `app.smallthings.email.nativeqa.test`. Both packages have their own Android storage. The fixture removes network, contact, camera and notification permissions, OAuth activities and the external MCP service. The test suite covers native message rendering, accessibility, narrow rows, the launcher and widgets.

For physical testing follow the [device instructions](../../AGENTS.md). The instrumentation component in this checkout is `app.smallthings.email.nativeqa.test/androidx.test.runner.AndroidJUnitRunner`.

Use these `class` selectors for the reader header and server form port. Both open the isolated app's activity and need an admitted foreground window. The reader binds synthetic recipients to the shipping header layout. The server forms use in-memory account state and stop at local validation.

```text
app.smallthings.email.android.PortPresentationAcceptanceTest#readerHeaderStacksDateAndExposesRecipientsAcrossWidths
app.smallthings.email.android.PortPresentationAcceptanceTest#serverFormsGroupRowsAndFocusTheAccessibleValidationError
```

## Earlier synthetic captures and reader benchmarks

The visual capture suite, 17-message reader launcher and optimized reader benchmark target the earlier reader implementation. To reproduce their setup, start from the revision that shipped the fixture recipe:

```sh
git worktree add --detach ../mail-historical-qa cda662e3d49ceee658d72a8f6a933e74bf7411ca
cd ../mail-historical-qa
python3 tools/qa/prepare.py ../mail-historical-fixtures
```

Run the build commands in that revision's `tools/qa/README.md` from the prepared fixture worktree. Its preparation script also needs fixture commit `44a313cc49671c7a10653888bd7e484b06f94bd4` in local Git history. For the historical 18-message diagnostic launcher, see [reader validation](../reader-qa/README.md).
