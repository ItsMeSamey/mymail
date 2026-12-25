# MyMail

A mail client for Android and desktop. Both interfaces use the same Rust client for login, mailbox operations, message decoding, replies and SMTP submission.

- `android/` contains the Kotlin interface, SmallThingz Kotlin UI, JNI integration and Android Keystore storage.
- `qt/` contains the Qt 6 Widgets interface. It runs the bundled `mymail-core` over standard input and output.
- `crates/` contains the Rust workspace members. Pimalaya io-email handles IMAP and Maildir, MailCraft parses MIME and HTML, and lettre builds and sends messages. Both readers display the same restricted document. Remote images, scripts and arbitrary sender styles are excluded.

## Build

Initialize the pinned dependencies with `git submodule update --init --recursive`. Access to the Kotlin UI repository is required for Android.

For desktop, install Rust, CMake 3.21+, a C++17 compiler and Qt 6.3+ Widgets.

```sh
cmake -S qt -B build/qt -DCMAKE_BUILD_TYPE=Release
cmake --build build/qt
build/qt/MyMail
```

For Android, use JDK 21, Android SDK 37, NDK r29 and cargo-ndk. Set ANDROID_HOME and ANDROID_NDK_HOME to the respective installations.

```sh
rustup target add aarch64-linux-android
cd android
./gradlew --max-workers=1 -PdeliveryArm64=true :app:assembleFossDelivery
```

The unsigned delivery APK uses `app.smallthings.email.debug`. An in-place update requires the original signing key. Version 0.1.0 keeps version code 4.

## Alpha scope

MyMail opens live IMAP accounts over TLS. Desktop also opens local Maildir folders. Android can import supported IMAPS credentials from the previous preferences database on first launch. OAuth restoration requires a matching provider registration. Password-based SMTP import requires implicit TLS on port 465. Reauthentication may be needed.

Old databases stay on disk. This version does not import mail caches, settings or drafts. Background sync, POP3, OpenPGP, MCP and the old backup interface are absent. Run `cargo test --locked` for the shared core tests.
