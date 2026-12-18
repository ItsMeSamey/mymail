# Isolated native instrumentation

From the Mail checkout, run:

```sh
cargo run --locked --manifest-path scripts/mail-tools/Cargo.toml -- qa-prepare ../mail-native-qa
cd ../mail-native-qa
./gradlew :app:assembleFossDebug :app:assembleFossDebugAndroidTest
```

The detached worktree uses the current commit and its checked-in Android tests. The target is `app.smallthings.email.nativeqa` and the companion is `app.smallthings.email.nativeqa.test`. Both packages have their own Android storage. The fixture removes network, contact, camera and notification permissions, OAuth activities and the external MCP service. The test suite covers native message rendering, accessibility, narrow rows, the launcher and widgets.

For physical testing follow the [device instructions](../../AGENTS.md). The instrumentation component in this checkout is `app.smallthings.email.nativeqa.test/androidx.test.runner.AndroidJUnitRunner`.

These `class` selectors use the isolated app's activity and require a focused foreground window. The reader binds synthetic recipients to the shipping header layout. The server forms use in-memory account state and stop at local validation. The anchored menu checks current-first order, selection, dismissal and its separate footer command. Onboarding enters local setup, retains a synthetic email address across activity recreation and returns to welcome through Back.

```text
app.smallthings.email.android.PortPresentationAcceptanceTest#readerHeaderStacksDateAndExposesRecipientsAcrossWidths
app.smallthings.email.android.PortPresentationAcceptanceTest#serverFormsGroupRowsAndFocusTheAccessibleValidationError
app.smallthings.email.android.PortPresentationAcceptanceTest#anchoredMenuShowsCurrentFirstAndDeliversOneSelectionOrFooterAction
app.smallthings.email.android.PortPresentationAcceptanceTest#onboardingRestoresLocalSetupInputAndBackReturnsToWelcome
```

## Earlier synthetic captures and reader benchmarks

The visual capture suite, 17-message reader launcher and optimized reader benchmark target the earlier reader implementation. To reproduce their setup, start from the revision that shipped the fixture recipe:

```sh
git worktree add --detach ../mail-historical-qa cda662e3d49ceee658d72a8f6a933e74bf7411ca
cd ../mail-historical-qa
python3 tools/qa/prepare.py ../mail-historical-fixtures
```

Run the build commands in that revision's `tools/qa/README.md` from the prepared fixture worktree. Its preparation script also needs fixture commit `44a313cc49671c7a10653888bd7e484b06f94bd4` in local Git history. For the historical 18-message diagnostic launcher, see [reader validation](../reader-qa/README.md).
