# Google sign-in entry

The setup screen has a separate **Sign in with Google** action below its email field, using the existing native setup button recipe and translated OAuth label. Entering an email remains necessary to bind discovery and the authorization attempt. Normal Next is unchanged.

The shortcut validates the email and requests normal discovery. Only trusted OAuth settings recognized by the existing Google server-host classifier trigger automatic authorization. This supports Google-hosted custom email domains. Other providers and untrusted configurations remain on their normal configuration screen and never authorize automatically. The choice belongs only to its discovery generation; editing the email or going Back invalidates it. Rendering or replacing an owner cannot trigger another launch. Cancellation stays terminal until the user chooses Retry.

## Registrations and callback route

New setup currently selects `EMAIL_MOBILE` through `GetOAuthRequestIntent`. This change retains that default and every client/profile value. Google requests `https://mail.google.com/` through the existing authorization and token endpoints.

- Debug client: `560629489500-no2mlau7e4vn3psh5esaiodgri09jrj9.apps.googleusercontent.com`; callback `net.thunderbird.android.debug:/oauth2redirect`.
- Release client: `560629489500-kta4qnt6vrf1bj8ljcohj7cvbbqguauf.apps.googleusercontent.com`; callback `net.thunderbird.android:/oauth2redirect`.
- The retained Desktop profile uses `406964657835-aq8lmia8j95dhl1a2bvharmfk3t1hgqj.apps.googleusercontent.com` and its existing `http://localhost` loopback transport. The shortcut does not switch profiles or replace callback handling.

Browser authorization remains the available path on devices with or without Google Play Services. No native authorization SDK or unavailable native option was added. Mail access requires authorization for the mail scope, not merely a Google identity token. Google's current [Android authorization documentation](https://developer.android.com/identity/authorization) requires an Android client registered for the actual application package and signing SHA-1. The retained donor registrations do not establish that `app.smallthings.email` or `app.smallthings.email.debug` and their signing certificates are registered. A matching, verified registration is a prerequisite before enabling Play Services authorization. The [Gmail IMAP OAuth documentation](https://developers.google.com/workspace/gmail/imap/xoauth2-protocol) specifies `https://mail.google.com/` for IMAP/POP/SMTP access.

## Browser-return investigation and verification

This entry shortcut is separate from the reported failure to return from Google's browser page. It does not change or prove that callback fix. Existing callback routing work is recorded in [oauth-callback-routing.md](../bugs/oauth-callback-routing.md); the current source also retains attempt-scoped browser registration, durable one-time results, and discovery/storage generation checks. There is no new live-provider sign-in proof here.

Five focused regression methods cover Google-hosted domains and owner
replacement, other-provider/untrusted discovery, stale discovery, Back
invalidating a queued launch, and cancellation followed by explicit retry.
They use synthetic intents and actual setup/OAuth view models; no browser,
credentials or personal account data are accessed. All five passed within
48 selected bodies at `08e6098`, whose optimized debug remains installed.

The isolated APKs compile at `54f10a7e`. The existing
`oauth-google-signin` fixture renders a later OAuth screen, so it cannot
verify the initial **Sign in with Google** button. A separate `google-signin-entry`
fixture is committed at `0c48b9bc`: it renders the actual initial email-address
screen with inert blank input. It is source-reviewed but uncompiled and has no
capture result. No capture pass is claimed for either Google screen.

A read-only package-manager lookup found one matching callback handler,
the debug app's AppAuth receiver. That verifies registration only. It neither
proves browser return nor explains why the user's Google page stayed open.
Live Google completion and native Play Services authorization remain
unverified. See [the recorded increment](latest-increment.md).
