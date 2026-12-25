# OAuth and client identity port

Source: `ItsMeSamey/thunderbird-android`, commit `a64b527938b973a8bde6715cdadd3792db5b9629` (the donor's spoofing proof of concept).

## Retained registrations

All seven Mobile client IDs, authorization endpoints and token endpoints in each of the four build variants match the upstream checkout. Registered callback schemes remain the original variant-specific values through `OAUTH_REDIRECT_SCHEME` / `oauthRedirectScheme`; they deliberately differ from the fork's application ID.

Desktop IDs and protocol identity literals retain the donor values. The matching IDs were checked against Mozilla's current `mailnews/base/src/OAuth2Providers.sys.mjs`. Its registered Yahoo callback is `net.thunderbird://oauth/yahoo`; Fastmail uses loopback path `/fastmail`. Desktop Google uses its public installed-application client authentication for both exchange and refresh, selected only from the original request's client ID and trusted token endpoint.

Desktop AOL is unavailable: that legacy registration requires a TLS loopback callback. No embedded certificate bypass or TLS interception was added. Mobile remains available.

## Behavior

- Global Client identity offers Mobile/Desktop. Account settings offer Default/Mobile/Desktop/Custom using the existing native form controls.
- IMAP ID uses the account selection; outgoing email User-Agent uses the global identity. Existing send-client-info and hide-user-agent opt-outs remain effective.
- External browser HTTP User-Agent is unchanged.
- Custom accounts can set protocol name/version, OAuth client ID and a receivable callback URI. Provider authorization/token endpoints remain fixed. No user-entered secret field was added.
- Profile changes invalidate only authorization in the unsaved editing transaction. A successful validated save replaces the persisted authorization. Canceling retains the saved account.
- Refresh uses the captured original request, never the current profile selector. Compare-and-set storage prevents stale success/failure from overwriting or clearing newly saved authorization; timeouts and interruption retain tokens.
- Existing import/export XML format remains. Version 114 adds the global preference; the existing generic server-extra format carries account fields.

## Donor defects corrected locally

1. Custom OAuth branch was unreachable because Custom was not a built-in preset.
2. Default inheritance and live global identity changes were inconsistent.
3. Account creation/settings updates could discard profile fields.
4. Changing OAuth clients could reuse authorization from the previous client.
5. Outgoing reauthorization ignored the incoming account's client selection.
6. Import token-exchange failures could overwrite saved authorization.
7. Desktop browser callbacks had no receiver.
8. Renaming the application ID broke retained Mobile callback registrations.
9. Invalid custom IMAP identity values could fall back to an unrelated identity.

## Verification boundary

Added resolver, identity, account-state isolation, stale-refresh, callback-validation and loopback-session regression tests. Source registration comparison and `git diff --check` passed during implementation. Central build/test results are tracked separately; these tests must pass before release.

The first selected OAuth/import batch executed 33 tests with no failures, errors or skips: repository (6), callback validator (8), loopback sessions (7), profile resolver (7), and guarded import writer (5). Refresh-CAS/updater and additional device checks retain separate pending results.

The corrected 0.1.0/code4 FossDebug APK passed its actual packaged callback check. Root verified the installed app resolves the expected debug mobile scheme, Microsoft host and desktop Yahoo path; the wrong release callback does not resolve to the debug app. See [the local callback defect record](https://github.com/SmallThingz/BetterMail/blob/0cf0cad96185d4fbcca69c95704fdb913968809d/docs/bugs/oauth-callback-routing.md) for artifact identity, evidence and verification boundaries.

Real provider login, complete external-browser return, device process-death behavior and visual coverage still require verification. No authenticated provider login is claimed by this port.
