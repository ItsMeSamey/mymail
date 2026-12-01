# Local fork defect: OAuth callbacks missing in the debug APK

Status: **packaged and installed callback routing corrected**. Authenticated provider completion remains unverified. This is a local port regression, not an upstream issue claim.

## Report and diagnosis

The user reported Google sign-in staying on Google's page instead of returning to the app. The debug authorization request retained the original registered callback `net.thunderbird.android.debug:/oauth2redirect`, but the first APK exported only the release mobile scheme `net.thunderbird.android` and release Microsoft host.

A library-level default for `oauthRedirectScheme` resolved before the application's variant override. Earlier comparisons of source registration values did not detect this final-manifest mismatch. Read-only installed PackageManager lookup found no handler for the required debug callback.

## Correction

The AppAuth redirect receiver belongs to the product manifest (currently `app/src/main/AndroidManifest.xml`), with an app-level replace marker and the variant's original registered mobile scheme and Microsoft host. Its exact desktop Yahoo callback remains `net.thunderbird://oauth/yahoo`. The legacy/common receiver and premature placeholder default were removed.

Client registrations, token exchange, request state and PKCE were not changed by this correction. Council independently approved the source change and artifact checker.

## Verified evidence

- Nine Python checker regressions pass, covering all four expected variant identities, observed release-filter leakage, receiver export, Microsoft host, required categories, Yahoo path, package identity and both literal/typed aapt2 booleans.
- The checker rejects the actual preserved first APK for the observed wrong mobile scheme and Microsoft host.
- The rebuilt FossDebug APK passes `scripts/check_oauth_callbacks.py`. Evidence is under `build/termux/evidence/auth-fix-debug-apk/`: APK, `callback-check.txt`, `badging.txt`, and `artifact.json`.
- APK SHA-256: `f50bf815f3ab21d1cf1d7c351004c3dc738300601e6ff72650b0b859d8b89be7`; visible version `0.1.0`, version code `4`.
- Root confirmed successful replacement installation with the same signing certificate.
- Root's installed PackageManager VIEW+BROWSABLE queries, constrained to `app.smallthings.email.debug`, resolve `net.thunderbird.android.debug:/oauth2redirect`, `msauth://net.thunderbird.android.debug/`, and `net.thunderbird://oauth/yahoo` to the app's AppAuth receiver.
- The wrong release callback, queried against the same debug package, resolves no activity.

These artifact and device results were reported by the build owner/root from their tool checks; they were not independently repeated by the OAuth author or council reviewer. Queries supplied no authorization code, state, token or credentials and did not launch the app/browser or retry the user's account.

## Remaining boundary

Routing verification does not establish successful authenticated Google or other provider completion. No such completion is claimed. Other variants' expected identities have checker coverage, but their built/installed artifacts were not verified in this checkpoint. Separate lifecycle-order and refresh/import isolation changes keep their own test records.
