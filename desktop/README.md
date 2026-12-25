# MyMail for Qt 6

Qt Widgets uses a private Rust helper over standard input and output. Keep
both binaries together. The window offers three ways to read a mailbox.

- **Ctrl+I** opens IMAP over TLS on port 993. Enter the server, username and
  app password for this session. This path uses IMAP LOGIN and requires a
  provider that permits it. It does not persist credentials or sync to disk.
- **Ctrl+M** opens a Maildir. The shared Pimalaya client lists folders, pages
  envelopes and retrieves the selected message.
- **Ctrl+O** opens an existing offline account database using the compatibility
  adapter. Local drafts and replies are available only in this mode.

Use `MyMail --compose` or a quoted `mailto:` URI to open the composer
without a mailbox. Sending still requires an explicit SMTP confirmation.
The Linux launcher advertises this handler without changing the default.

A directory or database path can also be passed as the first argument.
IMAP and Maildir display messages up to 8 MiB. MailCraft extracts formatting
from HTML up to 2 MiB. The reader rebuilds headings, emphasis, quotes and
lists in the app theme, preserves bounded data tables, stacks layout tables and falls back
to plain text when the HTML is empty or exceeds rendering limits. Pictures
are represented by their alternative text. The reader blocks all resource
loads and navigation. Activate a web link to review and copy its address.

Opening a message in IMAP or Maildir marks it read. Use **Ctrl+U** to toggle
read status or **Ctrl+Shift+S** to toggle its star. Use **Ctrl+Shift+A** to
select an attachment and save it to a location you choose.
Filtering covers the current page. In IMAP and Maildir, use **Ctrl+N** for
a new message or **Ctrl+R** to reply when a single reply address is available.
Use **Attach…** to select up to 16 files totaling 12 MiB before encoding.
The composer keeps an in-memory copy of each selection. Select a file and
press **Delete** or use the remove button to detach it. Offline drafts
remain text-only.

Review the recipients and choose **Send…** to enter the sender, SMTP server,
username and app password for this submission. Lettre submits plain text and MIME attachments over
implicit TLS on port 465. The app keeps no local Sent copy and does not retry
automatically. Desktop OAuth is pending.

Initialize the pinned MailCraft source with `git submodule update --init --depth 1 native/mailcraft`.

The build needs CMake 3.21+, Qt 6.3+ Widgets, Cargo and the
[desktop crate prerequisites](../native/mail-desktop/README.md), including
the GLib account and collation adapters. CMake selects the Qt-only feature set.

From the repository root, after the build hold ends, use
`cmake -S desktop -B build/qt` and `cmake --build build/qt --config Release`.
