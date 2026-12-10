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
`check-delivery-projection`, `compress-delivery-apks`, and `qa-prepare`.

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
already available clean SDK checkout; see its README. The feature flag and source-origin commands retain their isolated external-tool
fixtures. The delivery projection check calls the actual Rust projection code
without a JVM. All checks run only in an authorized verification lane. Python runtime
packages and shell test orchestration are no longer required for this tooling.


`compress-delivery-apks --request PATH` is called by the declarative Gradle APK
transform adapter. It consumes that adapter's ordered artifact list, uses the
SDK AAPT2 and zipalign tools, and never signs or installs. Its raw selected-entry
projection was ported from the registered Android Zipflinger 9.5.1 class bytes
(JAR SHA-256 `0a1984d14cc8070f734ddcc5a947f122dfee364cdbe18595afb691aa803890e0`).
Compressed payloads are copied unchanged; fresh entry headers follow that
specific source contract, and SDK zipalign remains the final alignment check.
This source migration has not been qualified by building or processing APKs.
