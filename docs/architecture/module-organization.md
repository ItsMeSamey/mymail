# App source layout

The root Gradle build includes one project, `:app`. It produces the MyMail APK. Mail protocols, backends, account and message storage, navigation, screens, widgets and dependency injection compile together. Under `app/smallthings/email`, the Java and Kotlin source trees group code by responsibility. The test source sets follow the same layout.

| Directory | Owners |
| --- | --- |
| `feature/mail/home`, `feature/mail/folder` | Inbox navigation, account selection on the home screen, folder browsing and management. |
| `feature/mail/message` | Message list, reader, composer, attachments and content providers. |
| `feature/account`, `feature/settings`, `feature/search`, `feature/notification` | Account storage and setup, settings and backup, local search and notifications. |
| `core/mail` | MIME processing, message storage, mail operations and scheduled sync. |
| `protocols`, `backend` | IMAP, POP3, SMTP and mail backend implementations. |
| `core/android`, `core/ui`, `app` | Platform services, shared Android views and application wiring. |

Some classes retain a historical `package` declaration after moving. Android uses qualified class names for activities, providers, XML views, workers and restored fragments. Source files for those classes live with their feature, and their compiled names continue to resolve for installed apps. The search SQL builder and preference-backed account storage implementation use their current feature package names.

| Source set | Contents |
| --- | --- |
| `android/app/src/main` | Shipping application, mail engine, Android platform implementations, providers, AIDL, resources and licenses. |
| `android/app/src/featureDebug`, `featureRelease` | Debug and release behavior selected by the consuming build type. |
| `android/app/src/demoMail`, `demoBackend` | Synthetic mail engine and mailbox data, plus the backend factory selected by the relevant build types. |
| `android/app/src/debug`, `release`, `delivery` | Application overlays and OAuth registrations for Mail and its upgrade-compatible optimized delivery. |
| `android/app/src/test`, `testDelivery` | Host tests, mail and backend doubles, JVM test implementations and delivery-specific checks. |
| `android/app/src/androidTest` | Standard Android instrumentation targeting the Mail debug package. |

Use `./gradlew :app:assembleFossDebug` to build the debug APK, `./gradlew :app:testFossDebugUnitTest` to run host tests, and `./gradlew projects` to inspect the project graph. Add `-PunsignedDebug=true` when the APK will be signed outside the build machine.

The [QA worktree guide](../../tools/qa/README.md) covers isolated native instrumentation and historical fixture replay.

The host suite runs one test worker at a time and recycles it after 10 classes so Robolectric releases its temporary Android data. Its platform-permission tests cover API 32 through the newest Android version supported by the pinned Robolectric release.

Mail pins the native engine and component SDK. Gradle generates Android bindings and stages a verified JNI library for each registered ABI. [Portable runtime](../../crates/android-runtime/README.md)

Mail’s Gradle tasks generate feature flags from the authored catalog and compile the PII checks used by the Kotlin compiler.

To change packaged Android locales, update `supported_languages` in [the resource array](../../android/app/src/main/res/values/arrays_general_settings_values.xml), keeping the system-default first entry empty. Run `cargo run --locked --manifest-path scripts/mail-tools/Cargo.toml -- locales --print-filters`, copy its `localeFilters` declaration into `android/app/build.gradle.kts`, then run `cargo run --locked --manifest-path scripts/mail-tools/Cargo.toml -- locales` to verify the filters.
