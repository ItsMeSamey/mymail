# Email for desktop

Launch `email` to open the default local Mail profile. To select an existing per-account Mail database, pass its file path.

```sh
email --profile "/path/to/mail.db"
```

On Linux the default database path is `$XDG_DATA_HOME/app.smallthings.email/mail.db`, falling back to `$HOME/.local/share/app.smallthings.email/mail.db`. On Windows the default is `%LOCALAPPDATA%\app.smallthings.email\mail.db`.

To mirror a local Maildir into a **separate** desktop profile, open the folder picker in Email, or use:

```sh
email --profile ./desktop.db --maildir /path/to/Maildir
email --profile ./desktop.db --sync
email --profile ./desktop.db
```

Maildir refresh reads local mail; it doesn't sign in to a provider, send messages or import credentials. Opening an existing Mail database in the reader doesn't convert it.

For an IMAP server that already admits this desktop client with a verified TLS PREAUTH greeting, register one mailbox using `--imap HOST PORT LABEL MAILBOX` with a **new** desktop profile and run `--sync`. Each request does bounded work and reports if another pass is needed. Ordinary password/OAuth sign-in, sending and remote flag/deletion reconciliation aren't implemented by this adapter.

## Linux application menu

Install the `email` executable in a directory on the graphical session's `PATH`. From this directory, install the desktop entry for the current user.

```sh
install -Dm644 email.desktop "${XDG_DATA_HOME:-$HOME/.local/share}/applications/app.smallthings.email.desktop"
```

Select **Email** in the application menu to open the default profile.
