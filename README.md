# BetterMail

A mail client for Android and desktop. Both interfaces use the same Rust client for login, mailbox operations, message decoding, replies and SMTP submission.

- `android/kotlin-ui/applications/email/client/` owns the Android screens, dialogs, menus and resources. Gradle includes this Kotlin UI source set only in BetterMail.
- `android/app/` contains JNI integration, account storage, MCP services and packaging.
- `qt/` contains the Qt 6 Widgets interface. It runs the bundled `bettermail-core` over standard input and output.
- `crates/` contains the Rust workspace members. Pimalaya io-email handles IMAP and Maildir, MailCraft parses MIME and HTML, and lettre builds and sends messages. Both readers display the same restricted document. Scripts and sender styles are excluded. Select **Load images** to allow HTTPS image downloads for the open message. Senders can detect those downloads. The reader reuses cached images on subsequent opens.

Open **Message details** from the sender or recipient line. Use **Copy to** to keep the original in its folder, **Move to** to refile it, or **Save as .eml** to export the original message. On desktop, **Ctrl+S** exports and **Ctrl+Shift+M** moves the message.

Android settings include theme, display, swipe actions, connections and individual account settings. Desktop settings open with **Ctrl+,** and default to the system palette.

## Build

Initialize the pinned dependencies with `git submodule update --init --recursive`. Access to the Kotlin UI repository is required for Android.

For desktop, install Rust, CMake 3.21+, a C++17 compiler and Qt 6.3+ Widgets and Print Support. Linux also requires KDE Frameworks 6 KColorScheme and Qt SVG (`kcolorscheme` and `qt6-svg` on Arch).

```sh
cmake -S qt -B build/qt -DCMAKE_BUILD_TYPE=Release
cmake --build build/qt
build/qt/BetterMail
```

For Android, use JDK 21, Android SDK 37, NDK r29 and cargo-ndk. Set ANDROID_HOME and ANDROID_NDK_HOME to the respective installations.

```sh
rustup target add aarch64-linux-android
cd android
./sync-control.sh
./gradlew --max-workers=1 -Parm64=true :app:assembleFossRelease
```

Android uses `app.smallthingz.bettermail` and Arch Linux uses `smallthingz.bettermail`. Android version code is 6. Sign the release APK before installing. On Arch Linux, run `makepkg -si` at the repository root to build and install the package.

## Credential files

Android Settings can export and import saved IMAP passwords and OAuth refresh
records as a raw JSON file or a passphrase-encrypted `.bmcr` file. Desktop can
export the current connected account and import either format. A future client
can read the raw file as UTF-8 JSON with `format` set to
`bettermail-credentials`, `version` set to `1`, and an `accounts` array of the
original account objects. Keep each OAuth `clientId` with its `refresh` token.
The receiving provider may reject an imported token.

The encrypted file begins with ASCII `BMCR1`, a 16-byte random salt, a 12-byte
random nonce, then AES-256-GCM ciphertext and its 16-byte tag. The key is
PBKDF2-HMAC-SHA256 over the UTF-8 passphrase with 210,000 iterations. The first
33 bytes are authenticated as GCM associated data. Raw JSON exposes login
secrets to anyone who can read the file.

To move an existing Android sign-in to desktop, select **Centeral sync** in Android Settings. BetterMail shows the installed Centeral signer
and asks for a sync passphrase. The encrypted account file is stored in an
account-only Centeral key-value resource. Centeral may ask you to approve
registration and read/write access for BetterMail. On desktop, open **Settings → Centeral sync** and enter the same passphrase. The desktop then tries the saved
password or provider refresh token. Android republishes changed credentials
after account saves. Desktop republishes changed credentials when KWallet holds
the sync passphrase. Both apps can also import from Centeral explicitly.
If Centeral is unavailable during an Android account save, BetterMail retries
publishing when the app starts again. The desktop shows a sync error when its
publish fails. Use **Settings → Centeral sync** to retry.

Update both apps together. Android writes the existing `vault-v1` key. Desktop
writes `vault-desktop-v1`. Both read both keys. Each account has a revision,
starting at zero for older files. Higher revisions win. Android wins ties,
including removals. Concurrent edits to different accounts survive either write
order. Two devices on the same platform still share one key and use Centeral's
last-writer-wins rule. A provider can reject a rotated token even if its
revision wins. Each encrypted snapshot is limited to 32 KiB and 64 accounts.

## Mailbox defaults

Android follows the system theme and uses a compact, subject-first inbox. Swipe left to toggle read status or right to select. Related messages with a known common thread ID stay together on the current page. The reader prefers HTML and falls back to proportional text.

With saved accounts, BetterMail opens Unified Inbox on startup. File backups are available under Settings → Account backups. The foreground mailbox list refreshes every minute while live and idle. Use Refresh for an immediate sync. Opening an uncached message or folder, sending, and changing flags may require a connection. Android saves mail in its private files directory. Qt uses the platform cache directory. The shared store retains up to 24 pages and 256 messages per account with a 96 MiB body budget and 32 MiB per incoming message. Cached mail is protected by local filesystem permissions and has no separate encryption. Images use a separate 64 MiB cache with a 512-file limit.

After listing a page, the engine requests the first 16 KiB of up to 50 messages in one IMAP BODY.PEEK batch. A lightweight tokenizer extracts previews without constructing a reader document. HTML over 2 MiB is displayed as inert text. Android’s Unified Inbox merges the first cached inbox page from each account and routes messages back to their source. The in-memory cache targets 4 MiB per active account and is cleared on account changes. Large messages load on demand.

## Alpha scope

BetterMail opens live IMAP accounts over TLS. Desktop also opens local Maildir folders. Android stores accounts in an encrypted vault backed by Android Keystore. Fresh installs require sign-in. Existing migrated accounts keep their OAuth registration.

Old databases stay on disk. This version does not import mail caches, settings or drafts. Android MCP uses Control’s standard consent dialog with separate, initially unchecked account and tool permissions. Only approved accounts and tools are available; no grant exposes every account implicitly. Opening a visible message, starting a draft or requesting sync requires the approved account in the foreground. Revoke clients in Settings → Connections. The previous handwritten MCP grants are not migrated; review a new request to reconnect. Background sync, POP3, OpenPGP and the old backup interface are absent. Run `cargo test --locked` for the shared core tests.

## Verification

Run `cargo test --locked --workspace` for unit tests, local SMTP submission and a synthetic Maildir session through the desktop bridge. No live mailbox is required.

```sh
BETTERMAIL_BENCH=1 cargo test --locked --release -p mail-client --test maildir -- --nocapture
```

The benchmark reports median and p95 latency for 500 warm reads, including process communication and JSON decoding. Network fetches and UI rendering are outside this measurement.

Android stores encrypted account records in private shared preferences and keys in Android Keystore. Desktop **Remember on this device** saves the OAuth refresh token or manual IMAP app password under the app data directory in `logins-v1`. BetterMail encrypts each record with AES-GCM. The key lives in the same private directory. Anyone who can read the whole directory can decrypt it. Sign in with the option cleared to remove that account’s saved login. Android and desktop sign in separately. Maildir opens in place. Attachment saves default to the system Downloads directory.
