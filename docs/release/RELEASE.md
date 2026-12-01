# Email version and build policy

Every product variant uses visible version `0.1.0` and internal Android version
code `4`. Neither value changes until the user explicitly requests it. Do not
append beta, daily, snapshot, date, Git, or CI suffixes, and do not automatically
increment either value.

The canonical values are in `app/build.gradle.kts`. The internal code remains
`4` so the already installed debug app can be replaced using the same application
ID and signing key without uninstalling or clearing account data.

## Validation

Build the requested variant with the existing build wrapper, then inspect the
actual APK using `aapt2 dump badging`. Confirm `versionName='0.1.0'` and
`versionCode='4'`. The read-only `printVersionInfo<Variant>` tasks remain available
for variant metadata checks; they never modify the version.

Release uses `app.smallthings.email`. Debug and optimized delivery use `app.smallthings.email.debug`. Their displayed app version is identical. Existing OAuth callback
registrations and protocol client-identity preset versions remain unchanged.

The old upstream branch-merge/suffix driver and publication workflows are not the
fork's release process. This policy does not authorize publication, signing-key
changes, or deletion of installed app data.
