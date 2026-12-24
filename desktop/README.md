# MyMail for Qt 6

Qt Widgets uses a private Rust helper over standard input and output. Keep
both binaries together. The window offers three ways to read a mailbox.

- **Ctrl+I** opens IMAP over TLS on port 993. Enter the server, username and
  app password for this session. This path uses IMAP LOGIN and requires a
  provider that permits it. It does not persist credentials or sync to disk.
- **Ctrl+M** opens a Maildir. The shared Pimalaya client lists folders, pages
  envelopes and retrieves the selected message. MailCraft parses the message
  for passive plain-text display. The viewer limits messages to 8 MiB.
- **Ctrl+O** opens an existing offline account database using the compatibility
  adapter. Local drafts and replies are available only in this mode.

A directory or database path can also be passed as the first argument.
Filtering covers the current page. In IMAP and Maildir, use **Ctrl+N** for
a new message or **Ctrl+R** to reply when a single reply address is available.
Review the recipients and choose **Send…** to enter the sender, SMTP server,
username and app password for this submission. Lettre submits plain text over
implicit TLS on port 465. The app keeps no local Sent copy and does not retry
automatically. Desktop OAuth, attachment actions and rich rendering are pending.

Initialize the pinned MailCraft source with `git submodule update --init --depth 1 native/mailcraft`.

The build needs CMake 3.21+, Qt 6.3+ Widgets, Cargo and the
[desktop crate prerequisites](../native/mail-desktop/README.md), including
the existing native UI dependencies until the shared crate is separated.

From the repository root, after the build hold ends, use
`cmake -S desktop -B build/qt` and `cmake --build build/qt --config Release`.
