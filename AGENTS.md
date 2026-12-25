# BetterMail

Changes to [SmallThingz/kotlin-ui](https://github.com/SmallThingz/kotlin-ui) are allowed. Edit the shared library in `android/kotlin-ui`, keep other consumers compatible, and publish the library commit before updating BetterMail’s submodule pin.

Use Kotlin and SmallThingz/kotlin-ui for Android, Qt 6 with C++ for desktop, and the shared Rust core for mail logic. Local builds and tests are allowed. Use isolated test data for sending and destructive operations.

Keep all Android presentation and resources in the Kotlin UI submodule under `applications/email/client/`. The app module owns platform integration, storage and packaging. Every Android screen, dialog, permission prompt and interactive control must use SmallThingz/kotlin-ui. Use the shared app-access permission component for MCP consent. The Gradle task `:app:checkKotlinUi` rejects generic UI primitives before assembly.
