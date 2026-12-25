# MyMail

A mail client for Android and desktop. Both interfaces use the same Rust client for login, mailbox operations, message decoding, replies and SMTP submission.

- `android/` contains the Kotlin interface, SmallThingz Kotlin UI, JNI integration and Android Keystore storage.
- `qt/` contains the Qt 6 Widgets interface. It runs the bundled `mymail-core` over standard input and output.
- `crates/` contains the Rust workspace members. Pimalaya io-email handles IMAP and Maildir, MailCraft parses MIME and HTML, and lettre builds and sends messages. Both readers display the same restricted document. Remote images, scripts and arbitrary sender styles are excluded.

To move mail, choose **Move to** in the Android reader or selection menu, or press **Ctrl+Shift+M** on desktop.

## Build

Initialize the pinned dependencies with `git submodule update --init --recursive`. Access to the Kotlin UI repository is required for Android.

For desktop, install Rust, CMake 3.21+, a C++17 compiler and Qt 6.3+ Widgets. Linux also requires KDE Frameworks 6 KColorScheme (`kcolorscheme` on Arch).

```sh
cmake -S qt -B build/qt -DCMAKE_BUILD_TYPE=Release
cmake --build build/qt
build/qt/MyMail
```

For Android, use JDK 21, Android SDK 37, NDK r29 and cargo-ndk. Set ANDROID_HOME and ANDROID_NDK_HOME to the respective installations.

```sh
rustup target add aarch64-linux-android
cd android
./gradlew --max-workers=1 -Parm64=true :app:assembleFossRelease
```

The Android release and Arch Linux package both use `itsmesamey.mymail`. Version 0.1.0 keeps Android version code 4. Sign the release APK before installing. On Arch Linux, run `makepkg -si` at the repository root to build and install the package.

## Mailbox defaults

Android follows the system theme and uses a compact, subject-first inbox. Swipe left to toggle read status or right to select. Related messages with a known common thread ID stay together on the current page. The reader prefers HTML and falls back to proportional text.

After listing a page, the engine can fetch up to 12 small messages in one IMAP BODY.PEEK request. Each must be at most 192 KiB and the batch is capped at 768 KiB. Cached bodies supply previews. The in-memory cache targets 4 MiB per active account and is cleared on account changes. Large messages load on demand.

## Alpha scope

MyMail opens live IMAP accounts over TLS. Desktop also opens local Maildir folders. Android stores accounts in an encrypted vault backed by Android Keystore. Fresh installs require sign-in. Existing migrated accounts keep their OAuth registration.

Old databases stay on disk. This version does not import mail caches, settings or drafts. Background sync, POP3, OpenPGP, MCP and the old backup interface are absent. Run `cargo test --locked` for the shared core tests.
