# Google sign-in during account setup

Enter the email address and choose **Next** to discover the server configuration. When the discovered server supports Google OAuth, including for a Google-hosted custom domain, the configuration screen shows **Sign in with Google**. Browser authorization starts when the user chooses that action. Untrusted configurations require explicit approval.

## Registrations and callback route

New setup currently selects `EMAIL_MOBILE` through `GetOAuthRequestIntent`. This change retains that default and every client/profile value. Google requests `https://mail.google.com/` through the existing authorization and token endpoints.

- Debug client: `560629489500-no2mlau7e4vn3psh5esaiodgri09jrj9.apps.googleusercontent.com`; callback `net.thunderbird.android.debug:/oauth2redirect`.
- Release client: `560629489500-kta4qnt6vrf1bj8ljcohj7cvbbqguauf.apps.googleusercontent.com`; callback `net.thunderbird.android:/oauth2redirect`.
- The retained Desktop profile uses `406964657835-aq8lmia8j95dhl1a2bvharmfk3t1hgqj.apps.googleusercontent.com` and its existing `http://localhost` loopback transport. The browser flow uses the configured profile and callback.

Browser authorization remains the available path on devices with or without Google Play Services. No native authorization SDK or unavailable native option was added. Mail access requires authorization for the mail scope, not merely a Google identity token. Google's current [Android authorization documentation](https://developer.android.com/identity/authorization) requires an Android client registered for the actual application package and signing SHA-1. The retained donor registrations do not establish that `app.smallthings.email` or `app.smallthings.email.debug` and their signing certificates are registered. A matching, verified registration is a prerequisite before enabling Play Services authorization. The [Gmail IMAP OAuth documentation](https://developers.google.com/workspace/gmail/imap/xoauth2-protocol) specifies `https://mail.google.com/` for IMAP/POP/SMTP access.

## Browser-return investigation and verification

Existing callback routing work is recorded in [oauth-callback-routing.md](../bugs/oauth-callback-routing.md). The setup model retains attempt-scoped browser registration, one-time results and discovery/storage generation checks.

The current synthetic renderer IDs are `setup-email-entry` for the initial email field and Next action and `oauth-google-signin` for the later Google OAuth action.

### Historical shortcut verification

Five focused regression methods cover Google-hosted domains and owner
replacement, other-provider/untrusted discovery, stale discovery, Back
invalidating a queued launch, and cancellation followed by explicit retry.
They use synthetic intents and actual setup/OAuth view models; no browser,
credentials or personal account data are accessed. All five passed within
48 selected bodies at `08e6098`, the previously installed optimized debug.

The former `google-signin-entry` fixture rendered the actual initial
email-address screen with inert blank input. Its `4a1cf067` capture passed
and was viewed by root and council. The separate `oauth-google-signin` fixture
renders the later OAuth screen; it passed at `4a1cf067` and again at
`4894cc1` after redundant support copy was removed. These are synthetic static
UI checks, not live authorization.

The built application revision is `b41b3dbd`; subsequent commits only refresh
dependency baselines and documentation. The final optimized debug APK built,
passed its separate saved-state compatibility proof and was installed on CM
without clearing data. Initial-button and later-OAuth screenshots retain the
earlier revision labels above; no fresh live Google flow was exercised.

After installation, a read-only package-manager lookup found exactly one
matching debug callback handler: the expected AppAuth receiver. That verifies
registration only; it does not establish successful browser return or resolve
the user's reported Google page staying open. Live Google completion and
native Play Services authorization remain unverified.
See [the recorded Google increment](latest-increment.md#historical-google-and-settings-increment).
