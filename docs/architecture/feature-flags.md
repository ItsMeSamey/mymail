# Feature flags

Mail defines its flags in the [catalog](../../config/featureflag/email_mobile_featureflag.catalog.json). Each flag has a stable key and a Boolean default. Its optional description appears in debug settings. Update the catalog version when changing flag definitions.

To change a default for a particular build, set the key under `overrides.thunderbird.<build_type>`. The Rust compiler maps this historical catalog name to the Email app. It validates the legacy `k9` section without using it for Email. An explicit debug override takes precedence over the build-specific value. Clearing it restores the build-specific value or the catalog default.

The `:app:generateFeatureFlags` task validates the catalog against its schema, rejects repeated keys and invalid overrides, and compiles the effective per-variant defaults in declaration order and emits them alongside the stable Kotlin key bindings. Android publishes one resolved snapshot at startup; no JSON resource, parser or catalog I/O is needed on the device. Production callers pass a generated key to `FeatureFlagProvider.provide()`, which returns enabled, disabled or unavailable. [Schema](../../config/featureflag/email_mobile_featureflag.schema.json) · [Rust generator](../../scripts/featureflags/main.rs)

Building the catalog requires a host Rust compiler and linker (also when using prebuilt Android libraries). Set `RUSTC` to select the compiler. The tool has no Cargo dependencies. Gradle requests `--android-baseline`; the existing key names are unchanged.
