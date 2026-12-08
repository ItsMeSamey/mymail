# Feature flags

Mail defines its flags in the [catalog](../../config/featureflag/email_mobile_featureflag.catalog.json). Each flag has a stable key and a Boolean default. Its optional description appears in debug settings. Update the catalog version when changing flag definitions.

To change a default for a particular build, set the key under `overrides.thunderbird.<build_type>`. Mail reads this historical catalog name. The `k9` section remains part of the catalog format. An explicit debug override takes precedence over the build-specific value. Clearing it restores the build-specific value or the catalog default.

The `:app:generateFeatureFlags` task validates the catalog against its schema, rejects repeated keys and invalid overrides, and generates the Kotlin keys and bundled Android resource. Production callers pass a generated key to `FeatureFlagProvider.provide()`, which returns enabled, disabled or unavailable. [Schema](../../config/featureflag/email_mobile_featureflag.schema.json) · [Generator](../../scripts/GenerateFeatureFlags.java)
