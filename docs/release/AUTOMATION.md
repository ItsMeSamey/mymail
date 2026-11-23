# Build automation and fixed versions

The fork does not use upstream shippable or branch-based version automation.
Every app variant stays at version `0.1.0`, code `4`, until the user explicitly
requests a version change. Builds must not add suffixes or increment either value.

See [the version and build policy](RELEASE.md) for the canonical configuration and
actual-APK checks. The metadata-print tasks are read-only. Historical upstream
release instructions are provenance, not instructions to configure publication.
