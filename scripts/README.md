# Repository tooling

Maintained repository commands are implemented in the locked Rust `mail-tools` CLI:

```sh
cargo run --locked --manifest-path scripts/mail-tools/Cargo.toml -- <command> [arguments]
```

Commands: `locales`, `imports`, `notices`, `apk-size`, `verify-compression`,
`verify-visual-apk`, `oauth`, `reader-abi`, `rename`, `demo-mailbox`, `extract-eml`,
`app-cycle`, `screenshot`, `debian-build`, `changelog`, `render-notes`, `contributors`,
`manage-pr-comment`, `fluidscan`, `validate-actions`, `validate-labels`, `sentinel`,
`merged-pr-report`, `check-featureflags`, `check-source-origin`, and
`check-delivery-projection`, and `qa-prepare`.

Arguments and operation boundaries follow each replaced tool. Commands which
previously needed Git, GitHub CLI, Android tools, a compiler, network access or
credentials still need those external facilities. Running a reporting or device
command can have side effects; compilation does not authorize those operations.

Regression source is tested with:

```sh
cargo test --locked --manifest-path scripts/mail-tools/Cargo.toml
cargo test --locked --manifest-path native/android-runtime/producer/Cargo.toml
```

The native runtime's exact-pin locale regression is opt-in and requires an
already available clean SDK checkout; see its README. The feature flag, source
origin and delivery projection commands retain their isolated external-tool
fixtures and are run only in an authorized verification lane. Python runtime
packages and shell test orchestration are no longer required for this tooling.
