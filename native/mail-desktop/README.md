# MyMail desktop helper

[Qt 6 Widgets](../../desktop/README.md) owns the desktop interface. CMake builds
and installs `mymail-core` with the GUI. It uses the shared Rust backend,
system SQLite, platform TLS, and on Linux GLib and ICU. Existing offline
profiles and draft formats are retained.

With no arguments the helper serves the local Qt process on standard IO.
Use `mymail-core --help` for offline profile setup and synchronization.
The optional `--profile PATH` selects the database. The offline importer
is separate from the live Pimalaya mailbox session.
