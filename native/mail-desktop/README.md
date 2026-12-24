# MyMail legacy desktop client

The [Qt desktop client](../../desktop/README.md) uses the Rust library with the `qt` feature. The GTK and Win32 client described here requires `legacy-ui`.

Build from this directory with Rust and Cargo; the pinned private native UI dependency requires ordinary repository access. On Linux, install GTK 3, GLib/Pango, system SQLite, and the OpenSSL development package with pkg-config. On Windows use the Windows SDK with the MSVC toolchain, or MinGW-w64 (including windres) with the GNU toolchain. No Android SDK is needed. The desktop build reads the sender-copy, outgoing-list and folder captions from the shared Mail XML catalogs in the UI dependency resolved by Cargo, including when using a vendored dependency. It does not download a separate catalog.

To include the original sent date in reply attributions on native Linux builds, install the system ICU development headers and make `icu-i18n` available to pkg-config. The resulting binary requires the matching system ICU runtime ABI. Linux cross-builds and builds without these development files use undated attributions. Windows uses ICU when the operating system provides it. Neither platform bundles a private ICU.

```sh
cargo build --locked --features legacy-ui --release
cargo test --locked --features legacy-ui
```

On Linux, run the opt-in GTK tests with their local fixtures on a private Xvfb display.

```sh
GDK_BACKEND=x11 xvfb-run -a cargo test --locked --features legacy-ui -- --ignored --test-threads=1 --skip simultaneous_locales_tailor_folder_order_independently
```

Launch `email` to open the default local Mail profile. If Mail cannot open an account at startup, **Open existing mail database** lets you choose a compatible offline account in the same window. Mail keeps the startup error visible and does not replace or repair the original file. Choosing a file opens it for reading; it does not import it, start sync or change the next launch’s default. An empty profile location also offers Maildir setup or **Set up read-only IMAP**. To open a particular profile directly, pass its file path:

```sh
email --profile "/path/to/mail.db"
```

In an open account database, **Check mail** rereads the local folder and messages without writing to the account or contacting a server. If another file replaces the one you opened, Check mail does not follow it. Use a fresh **Settings → Choose Account** to open the replacement explicitly. A picker that was already open cannot switch to it. If the original path is missing or the replacement has SQLite journal or WAL sidecars, close the window and reopen the intended profile instead. The separate `--sync` command is for registered desktop mirrors.

In an open account, **Settings → Choose Account** opens another offline account database, a registered local Maildir mirror, or a current IMAP cache (v5). Mail shows the account’s startup folder or the mirror’s cached messages. For IMAP, only messages from the active mailbox epoch appear. Switching does not configure an account, connect to a server, scan, wake a service, upgrade a database, or change the next launch’s profile. A pending Maildir first scan still offers **Retry**. Canceling, selecting the current file, or choosing an incompatible file keeps your message open. The Welcome picker accepts these same local files, including a Maildir awaiting its first scan. Neither picker upgrades a cache: open older IMAP caches and Maildir databases that require an upgrade directly.

**Check mail** and **Retry** keep the original profile open until the new snapshot is ready. If that file or its registered source changes during a refresh, Mail leaves the existing reader in place. Reopen the intended account explicitly. Maildir directory notifications stay tied to their original file and cannot start an IMAP pass. On Linux, restart an older enabled worker after upgrading if it refuses the new folder-selection request. Mail will not repeat an ambiguous service request against a different profile.

In **Settings → Auto-select folder**, choose a visible remote folder to open the next time you open this local account database. **None** restores automatic selection: Inbox, then Outbox, then the first visible folder. If the saved folder is hidden, deleted, or no longer matches the stored identity, Mail shows **Folder not found** and uses automatic selection for that launch. The choice is saved outside the read-only database. Changing it does not move the current list or reader.

Turn off **Show correspondent names** in **Settings** to see email addresses instead of names in the list. You can also choose whether the correspondent appears above the subject, how many preview lines to show (0–6; 0 hides the excerpt), and the date format (Contextual, Full or ISO). In **Settings**, sort by **Date** (message date) or, when the account database has a separate received timestamp, **Arrival**. Both default to **Latest messages first**. On offline accounts with stable message IDs and system ICU support, **Subject** sorts message titles alphabetically or in reverse. It ignores case without using the system language for ordering; an absent subject sorts like an empty one. Messages with equal titles follow the saved **Date** direction. With keyboard focus in the message list, press **o** to cycle through the available sort fields or **i** to reverse the current order. Each field remembers its direction. On a physical account with one identifiable incoming Inbox and system ICU support, **Sender** sorts the whole Inbox by the displayed name or email address. Missing senders use the translated unknown-sender label. Equal names follow the saved **Date** direction. If a stored sender is incomplete or too long to display in full, Mail keeps the folder readable in Date order when restoring a saved Sender choice. When the account database supplies the flags, **Read/unread** puts unread messages first and **Star** puts starred messages first by default. **Attachments** groups messages with or without attachments when the account supplies attachment counts. Within each group, messages follow the saved **Date** direction. Each sort remembers its own direction for that account database path. **Next** and **Previous** page through the displayed order, including when it is reversed. Sorting does not change the dates displayed on rows. Changes apply immediately to the message list, not the open message or account data. Full shows the local date and time; without system ICU, the native fallback can use different punctuation.

Use the pencil button in the Inbox or press **Ctrl+N** for a new unsent draft. The pencil stays with the message list in split view; it is not a reader action. To open the same editor from the command line, run `email --compose` or pass a quoted `mailto:` link on Linux or Windows. For example, `email 'mailto:team@example.invalid?subject=Review'` pre-fills the local editor. To, Cc, Bcc, Subject and Body are editable. Expand **Reply to** to enter a separate address for replies. A `mailto:` link cannot set this field. Editing it does not change the recipients or threading, and does not send the draft. A reply opens with the localized Reply title; opening that saved draft later uses the Compose title without discarding its reply target. A valid In-Reply-To is kept when the unsent draft is edited, saved, or reopened. Plain drafts do not upgrade an existing store. Saving a mailto reply target requires version 2; saving a direct reply with References requires version 3. The local draft store upgrades to version 4 only when saving a nonempty **Reply to** field. Older desktop versions cannot open a newer draft store. No account database is upgraded. The Linux application menu offers **New Message** and advertises Mail as a handler for mailto links without changing your default application.

**Read receipt** applies only to the outgoing draft in the editor. New messages, replies, forwards and mailto links start with it off. Changing it alone does not autosave or create an empty draft; use **Save** to keep the change to an existing draft. The first save with a receipt request upgrades the local draft store to format 5. Earlier drafts reopen with the option off. This does not send a message or a receipt.

**Local drafts → Queue offline** holds an explicitly saved draft for the open mailbox. Confirming the first hold upgrades only the local drafts file to format 6. Earlier desktop releases will refuse that file. A held draft stays in the picker, locked against edits and deletion. **Cancel hold** keeps the draft editable. **Retry hold** restores the hold only for the same saved version and original mailbox registration; editing the cancelled draft clears its retry state. After replacing a mailbox at the same path you can cancel a hold to recover the draft, not retry it under the new account. This is a local review queue, separate from the imported Outbox folder. It neither checks addresses nor sends mail, now or on reconnect.

**Settings → Reply quoting style** applies to new local replies for the open account. Prefix marks quoted lines with a greater-than sign. Header puts the available From, Sent, To, Cc and Subject fields before the quoted text; it does not copy Bcc or change the reply recipient. Both use localized captions and the already displayed message text, not raw HTML. Existing drafts are unchanged.

On Linux the default database path is `$XDG_DATA_HOME/app.smallthings.email/mail.db`, falling back to `$HOME/.local/share/app.smallthings.email/mail.db`. On Windows the default is `%LOCALAPPDATA%\app.smallthings.email\mail.db`.

To mirror a local Maildir into a **separate** desktop profile, open the folder picker in Email, or use:

```sh
email --profile ./desktop.db --maildir /path/to/Maildir
email --profile ./desktop.db --sync
email --profile ./desktop.db
```

If the initial Maildir scan fails after registration, reopen the profile and choose **Retry**. Mail remembers which registration is pending. A successful scan, even of an empty Maildir, clears Retry. New mirrors use format 14. Formats 10–14 record this state; Mail does not guess it for older mirrors based on their message count.

Maildir refresh reads local mail; it doesn't sign in to a provider, send messages or import credentials. Opening an existing Mail database in the reader doesn't convert it. Click the current folder name to switch folders, including in split view. If the current folder is the only one available, its name stays visible without opening a menu. The chooser and rail use the system language for a registered mirror’s Inbox and an identifiable local Outbox. Other folders keep their stored names; folders with the same caption remain separately selectable.

In split view, drag the handle beside the folder icons to resize the folder rail, or the handle beside the message list to resize the feed. Hover over a folder icon for its name. When new mail arrives at the top, Mail shows it if you were already there. If you were reading farther down, Mail keeps the first visible message in place when it survives. A message under keyboard focus stays in view without opening it.

In the expanded folder chooser, assistive technology can read the unread and starred counts for a local account folder. Each count is omitted if zero or unavailable. An identified local Outbox counts all queued messages, including those marked read. Counts use the full database total rather than wrapping at a 32-bit limit. They do not change the folder name or add visible badges to the chooser or rail.

On Linux or Windows, choose **Set up read-only IMAP** at an empty profile location. Enter the server, TLS port (default 993), and the mailbox name as displayed, including literal ampersands. Use a PREAUTH label only for servers that authenticate the connection themselves. Otherwise leave that label blank and enter a username and app password. The latter requires SASL PLAIN over verified implicit TLS. Save creates a new local mirror without opening a connection or enabling a background service. Choose **Check mail** to fetch messages.

For an IMAP server that already admits this desktop client with a verified TLS PREAUTH greeting, register one mailbox using `--imap HOST PORT LABEL MAILBOX` with a **new** desktop profile and run `--sync`. You can enter a non-ASCII folder name directly (for example, `R&D/台北`). Existing ASCII wire names still work unchanged; the folder picker shows the decoded name but uses the original registration. Each request does bounded work and reports if another pass is needed. It checks remote flags and expunges for previously mirrored UIDs without writing to the server. Command-line registration is PREAUTH-only. OAuth sign-in and sending aren't implemented by this adapter.

An app-password profile uses the system password store (Secret Service via libsecret on Linux, Credential Manager on Windows). Only **Check mail** in the window can request its exact sign-in. No command-line or background check can use it. Under **Settings → Manage IMAP sign-in**, enter the same username to rotate the password, or remove sign-in without erasing cached mail. A missing entry, copied mirror or different username requires a new registration. Entries are scoped to this app and registration in the current OS user’s vault, not isolated from every other process owned by that user. Nothing falls back to a plaintext file.

Drafts composed here are unsent and stored separately from the viewed mailbox. Reply is available for messages with a verified direct recipient in Inbox, ordinary filed folders, Archive, Spam and Trash. Mail uses the stored folder role, not the display name; Sent, Drafts, Outbox and unclassified folders do not use this incoming-message action. A direct reply from an offline account or a complete cached IMAP message keeps its original Message-ID as the draft’s reply target and preserves its validated References chain through edits and reopening. Long chains retain the root and most recent IDs that fit with the parent; malformed ancestry never replaces a valid parent. As on Android, the first Message-ID field takes precedence; a missing or malformed identifier leaves the reply unthreaded. A single explicit Reply-To header in the selected original can address several mailboxes: the unsent draft preserves their order and duplicates, not the original To, Cc or Bcc. An invalid member or repeated Reply-To does not enable this action. An absent author does not hide an explicit reply destination, and never makes the original To, Cc or Bcc a reply destination. New Maildir imports retain the ordered recipients with their original mailbox count. Existing single-address rows stay single-address rows after an upgrade; a comma in an old stored value does not grant a second recipient. When there is no Reply-To, each List-Post field in the complete original can supply one unambiguous mailto recipient, in message order. If any field in a list is ambiguous or unusable, Mail does not offer a partial reply. URI subjects, bodies, copy recipients and threading fields are never copied into the reply. New Maildir imports retain the canonical thread with the selected recipients. An explicit refresh upgrades an older mirror without rereading unchanged files: its old address-only rows remain unthreaded until their source content is imported again. Formats 11 and later can also quote the original sent date when a valid, unambiguous Date header was imported with the displayed body. Older mirrors and repaired bodies remain undated; the file’s modification time is never used for reply attribution. Opening a reply never reads the Maildir file.

With focus in the message list, press **Ctrl+F** to **Search this folder**. Search looks for literal text in cached subjects (the first 1,024 characters) and the list’s sender fields, not recipients, previews or bodies. It covers all pages of this folder, in descending local ID order. Choose **More** to search beyond the first 64 matches. **Open** returns to the ordinary list order at the selected message. Changing the query clears the results, and closing the dialog forgets it. No server request or index is involved.

With focus in a message body, press **Ctrl+F** for **Find in message**. Type text and press Enter for the next match. Use Previous to search backwards, or Esc to close. Find wraps at the ends and uses the native text control (GTK or Windows RichEdit). It searches displayed body text only, not other messages, hidden link destinations or attachments. The query is not saved.

Use **Forward** in the reader, or press **f** with the reader focused, to open an unsent draft. The recipient fields start empty. Mail quotes the original headers and complete plain text, including the signature, and uses only the original Message-ID for threading. This works for verified attachment-free plain messages in local account databases, complete matching IMAP originals, and messages imported by Maildir writers from format 13 onward. Base64 and quoted-printable plain text are supported. For complete format=flowed text, the draft keeps the reader’s reconstructed paragraphs, quote depth and signature; an older cache with different line joins is not forwardable. Complete messages in supported legacy charsets or explicitly declared UTF-16 or UTF-32 can also be forwarded when the original decodes to the same text as the reader. Generic UTF-16 and UTF-32 use their byte-order mark or default to big endian; an ambiguous mark, malformed surrogate or incomplete transfer leaves Forward unavailable. Forward stays unavailable for conflicting encodings or ambiguous control bytes. If the original has no From address, a single unambiguous Sender can supply the quoted author. It never becomes a recipient of the draft. A partial, encrypted or multipart preview does not enable Forward.

Maildir formats 13 and later store the Forward header fields with the imported body, so opening or forwarding it does not reread the source directory. Format 12 and later also retain the original To, Cc and Bcc for the reader's recipient display; Bcc is never copied into the forwarded quote. Opening an older mirror is read-only. An explicit refresh upgrades formats 11 and 12 without inventing Forward data for unchanged historical messages.

To start an unrelated draft for the displayed sender, open the sender card on Linux, or right-click the sender on Windows (keyboard: focus it and press Shift+F10). Choose **Compose message to**. Only the selected From address is copied into To; the subject, body and threading fields start empty. Reply remains a separate action and can use a different Reply-To address. The same menu can copy the sender’s email address, or the name and address together when a display name is present. If the sender is only a display label, these actions are not offered.

To copy the displayed subject, focus it and press **Ctrl+C**, or choose **Copy** from its context menu. On Linux, if part of the subject is selected, Copy uses just that selection. On Windows, Copy also works when the subject appears on the Details button.

Choose **Show headers** from that same menu to inspect and copy the message’s locally stored fields, including repeated fields in their original order. This does not fetch mail. If the original headers were not retained (as with a Maildir mirror), are too large, or cannot be decoded, Mail shows a loading error rather than presenting the Inbox summary as the original headers.

Activating a `mailto:` link in a message opens an unsent draft in Mail, not a browser or another mail app. To copy its primary address instead, choose **Copy address to clipboard** from the link’s context menu. This copies only the decoded address before the query, not the subject, body or additional recipients. A link with no primary address has no Copy action. You can review and edit its recipients, subject and body. Opening the link does not save or send anything.

With focus in the message body, use **Tab** or **Shift+Tab** to select a link, then **Enter** to open it. Tab leaves the body after the last link.

Plain and format=flowed messages can use the same link controls for explicitly written HTTP, HTTPS and mailto URIs. Mail keeps the visible text, including quote markers and surrounding punctuation. It does not guess a link from a bare email address or domain name.

To copy a web link without opening it, choose **Copy link to clipboard**. Choose **Copy link text to clipboard** to copy the words displayed in the message instead of the destination. Right-click the link in the message on Linux or Windows. On Linux, you can also right-click its row in the reader’s link list. With a link selected, **Shift+F10** opens the same menu. Copying the address includes its query and fragment; copying the text leaves them out unless they are part of the displayed words.

## Linux application menu

From this directory build the standalone installer with the same Rust toolchain (no Cargo dependencies):

```sh
mkdir -p target
rustc --edition=2021 -C opt-level=s -C strip=symbols install-linux-menu.rs -o target/install-linux-menu
```

Install the `email` executable on the graphical session's `PATH`, then run `target/install-linux-menu` as your normal user. It installs the **Email** launcher and its hicolor icons under `$XDG_DATA_HOME` (default `~/.local/share`). The launcher opens the default profile.

Alternatively, install a built Linux executable and its launcher together, or rerun the same command to update them:

```sh
target/install-linux-menu --binary /path/to/built/email --prefix "$HOME/.local"
```

This writes `bin/email` and the launcher/icons under `share/` within that prefix. For a custom prefix, include its `share` directory in the graphical session’s `XDG_DATA_DIRS` for menu discovery. The launcher points to the installed executable without needing its directory on `PATH`; rerun the installer after moving the prefix. Installation does not open a profile or enable a service.

The installer uses `update-desktop-database` (desktop-file-utils) to make Email discoverable to apps opening mailto links. It does not set your default mail app. If the destination already has a hicolor icon cache, it also needs `gtk-update-icon-cache` or `gtk4-update-icon-cache`. If an updater fails, fix the reported problem and rerun the same command; no uninstall is needed.

## Isolated Linux fixtures

Fixture executables are excluded from normal builds. Enable `desktop-fixtures` explicitly;
this feature is also required for the `portal_linux` integration test. From this directory:

```sh
cargo build --locked --features desktop-fixtures --bin mail-desktop-fixture --bin email
cargo test --locked --features desktop-fixtures --test portal_linux
rustc --edition=2021 install-linux-menu.rs -o target/install-linux-menu
xvfb-run -a dbus-run-session -- target/debug/mail-desktop-fixture menu target/install-linux-menu
target/debug/mail-desktop-fixture service-settings target/debug/email
```

These Rust commands replace `tests/linux-menu*.sh`, `tests/linux-service-settings.sh`
and their Python fixtures. Menu checks use synthetic launchers and private XDG trees;
service checks create a private profile, display, bus and fake service manager. Never
substitute a personal profile or a live service manager. The portal test supplies its
own activation-disabled D-Bus configuration. Direct internal fixture subcommands are
not standalone test entry points.

System dependencies include Xvfb, D-Bus, GTK 3, GLib/GIO, GdkPixbuf, AT-SPI,
`desktop-file-validate`, `update-desktop-database`, icon-cache tools and ImageMagick.
Python GI is no longer required. These commands describe verification entry points,
not evidence that the fixtures have been executed.
