# MyMail

A mail client for Android and desktop. Both interfaces use the same Rust client for login, mailbox operations, message decoding, replies and SMTP submission.

- `android/kotlin-ui/applications/email/client/` owns the Android screens, dialogs, menus and resources. Gradle includes this Kotlin UI source set only in MyMail.
- `android/app/` contains JNI integration, account storage, MCP services and packaging.
- `qt/` contains the Qt 6 Widgets interface. It runs isolated workers from the same `mymail --core` executable over standard input and output. Only a GUI launch loads the Qt presentation library.
- `crates/` contains the Rust workspace members. Pimalaya io-email handles IMAP and Maildir, MailCraft parses MIME and HTML, and lettre builds and sends messages. Both readers display the same restricted document. Scripts and sender styles are excluded. Select **Load images** to allow HTTPS image downloads for the open message. Senders can detect those downloads. The reader reuses cached images on subsequent opens.

Open **Message details** from the sender or recipient line. Use **Copy to** to keep the original in its folder, **Move to** to refile it, or **Save as .eml** to export the original message. On desktop, **Ctrl+S** exports and **Ctrl+Shift+M** moves the message.

Android settings include theme, display, swipe actions, connections and individual account settings. Desktop settings open with **Ctrl+,** and default to the system palette.

Open **Add account** from the account switcher or Settings. On desktop, **Ctrl+I** opens the same form. Enter the email address first. For an unknown domain, Continue checks its mail records for Google or Microsoft hosting. Only the domain goes to DNS. Select a provider manually if needed, or confirm the IMAP server before connecting.

## Build

Initialize the pinned dependencies with `git submodule update --init --recursive`. Access to the Kotlin UI repository is required for Android.

For desktop, install Rust, CMake 3.21+, a C++17 compiler and Qt 6.3+ Widgets, Network and Print Support. Linux also requires Qt SVG (`qt6-svg` on Arch).

```sh
cmake -S qt -B build/qt -DCMAKE_BUILD_TYPE=Release
cmake --build build/qt
build/qt/bin/mymail
```

For Android, use JDK 21, Android SDK 37, NDK r29 and cargo-ndk. Set ANDROID_HOME and ANDROID_NDK_HOME to the respective installations.

```sh
rustup target add aarch64-linux-android
cd android
./sync-control.sh
./gradlew --max-workers=1 -Parm64=true :app:assembleFossRelease
```

Android uses `app.itsmesamey.mymail` and Arch Linux uses `itsmesamey.mymail`. Gradle signs releases when `~/.gradle/release.env` supplies the signing settings. The default store is `~/.gradle/release.key`. On Arch Linux, run `makepkg -si` at the repository root to build and install the package.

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

MyMail syncs saved passwords and provider refresh tokens automatically when
both devices use the same MySync account. MySync seals each snapshot with an
account-derived key scoped to MyMail and its account-only credential
resource. MyMail never receives the MySync account seed. Android asks for
MySync provider access once, then publishes at startup and after account
changes. Desktop opens Unified Inbox. MyMail saves each login
in its private login folder. No MyMail sync
passphrase is used.

If MySync or another device is temporarily unavailable, Android keeps the
pending account revisions and retries at startup. Desktop retries an empty
initial read while MySync replication catches up.

Update MyMail and MySync together. Each linked device writes only its own
`vault-device-v2:<device-id>` key and reads every active device key. Legacy
Android and desktop keys are read during migration. Each account has a revision,
starting at zero for older files. Higher revisions win and the sorted device ID
breaks equal-revision ties. Concurrent writers cannot overwrite another
device's snapshot. A provider can reject a rotated token even if its revision
wins. Each sealed snapshot is limited to 32 KiB and 64 accounts.

## Mailbox defaults

Android follows the system theme. Both clients show up to two lines of message text below the subject by default. Choose three in Message preview. On Android, swipe left on a row to move it to Trash or right to select it. In the reader, swipe horizontally between messages. Related messages with a known common thread ID stay together on the current page. The reader prefers HTML and falls back to proportional text.

MyMail opens Unified Inbox with the first cached inbox page from each signed-in account. Use the folder list for a combined view of Sent, Drafts, Archive and other folders. Each account contributes at most one folder for each standard role, with server-declared roles taking precedence. Other folders match by exact provider key. Hide folders in the account settings to exclude them from navigation and the merged view. Inbox always stays visible.

On desktop, opening MyMail again activates the existing window. The reader starts empty. Click a row or use the arrow keys to open a message. Press **Space** or click an avatar to check a message. Moving the cursor leaves checked messages in place. **Delete** moves the checked messages to Trash, or the current message if none are checked. Deleting the open message opens the next visible row, or the previous row at the end. Press **A** to archive the selection or current message in each account’s own Archive folder. Use **Undo** to cancel a pending move. Each account handles its own changes.

Right-click a message for more actions. **Ctrl+K** searches the current page. Compose uses the first account in Unified Inbox. Select a specific mailbox first to use that address.

Set the foreground refresh interval per account or choose manual refresh. MySync syncs theme, sender names, preview lines, text size, sort order, account labels, profile thumbnails or initials, folder visibility and refresh intervals. Android devices also sync swipe actions. The client merges folder visibility changes against the last synced set and retains unrelated changes. MySync resolves simultaneous writes to the same key. **Backup** offers JSON and encrypted files. **Restore** detects the format.

The IMAP client caches messages on the displayed page and downloads older pages in the background. Completed originals remain available offline. Messages over 32 MiB use a text preview. Incomplete downloads, uncached folders and remote images can still require a network connection. Android uses its private files directory and desktop uses the platform cache directory. Mail cache files rely on local filesystem permissions. IMAP history has no fixed retention cap, so check free disk space in Settings.

The composer saves nonempty drafts automatically. Open Drafts to continue editing. MyMail keeps an offline copy while it syncs with the provider. Refresh retries pending changes. Server updates require IMAP UIDPLUS, a Drafts folder and a sender address. A provider edit or a changed mailbox identity stops automatic replacement. Use **Edit a copy** for drafts from other clients. The original stays in the mailbox.

## Alpha scope

MyMail opens live IMAP accounts over TLS. Desktop also opens local Maildir folders. Android stores accounts in an encrypted vault backed by Android Keystore. A new device checks MySync for existing accounts. Provider sign-in is available when needed. Existing migrated accounts keep their OAuth registration.

Old databases stay on disk. This version does not import mail caches, settings or drafts. Android MCP uses Control’s standard consent dialog with separate, initially unchecked account and tool permissions. Only approved accounts and tools are available; no grant exposes every account implicitly. Opening a visible message, starting a draft or requesting sync requires the approved account in the foreground. Revoke clients in Settings → Connections. The previous handwritten MCP grants are not migrated; review a new request to reconnect. Background sync, POP3, OpenPGP and the old backup interface are absent. Run `cargo test --locked` for the shared core tests.

## Verification

Run `cargo test --locked --workspace` for unit tests, local SMTP submission and a synthetic Maildir session through the desktop bridge. No live mailbox is required.

For desktop interaction and launch tests, install Qt Test and run

```sh
cmake -S qt -B build/qt -DBUILD_TESTING=ON
cmake --build build/qt
ctest --test-dir build/qt --output-on-failure
```

```sh
BETTERMAIL_BENCH=1 cargo test --locked --release -p mail-client --test maildir -- --nocapture
```

The benchmark reports median and p95 latency for 500 warm reads, including process communication and JSON decoding. Network fetches and UI rendering are outside this measurement.

Android stores encrypted account records in private shared preferences and keys in Android Keystore. The desktop app saves the OAuth refresh token or manual IMAP app password under the app data directory in `logins-v1`. MyMail encrypts each record with AES-GCM. The key lives in the same private directory. Anyone who can read the whole directory can decrypt it. Maildir opens in place. Attachment saves default to the system Downloads directory.

## License

MyMail's first-party code is licensed under the [MIT License](LICENSE).
The original Thunderbird/K-9 and Android Open Source Project material retains
its [Apache-2.0 license](LICENSE-APACHE) and [NOTICE](NOTICE). Other third-party
components and assets retain their own licenses and attribution. See the
[Android source provenance](android/provenance/FORK_PROVENANCE.md).
