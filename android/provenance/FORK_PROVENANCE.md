# Source provenance

This fork began from [Thunderbird for Android](https://github.com/thunderbird/thunderbird-android),
which originated from K-9 Mail. The initial inspected source commit was
`2d881297d9005af4d8035d382f078d07aaa0e079`.

The original Apache license is retained byte-for-byte as
`LICENSE-APACHE` at the repository root and in the Android legal assets.
The original NOTICE, required copyright attribution and dependency licenses
remain unchanged. Newly authored MyMail code is MIT-licensed under the
root `LICENSE` (also provided in the Android legal assets as
`LICENSE-MIT`); this does not change any inherited code's license. These historical references document
source origin; the fork's temporary product identity is Email,
`app.smallthings.email`.

The initial APK comparison used the published Thunderbird 25.0 release. Its
measurements describe that original release, not a completed fork build.
Reference evidence, issue snapshots and independent reviews retain their original
source names and URLs for traceability.

## Historical evidence

The [verification archive](https://github.com/SmallThingz/BetterMail/tree/0cf0cad96185d4fbcca69c95704fdb913968809d/docs/verification) includes the original screenshots, failed runs, issue snapshots and release measurements. To read the reports or replay a fixture with its original neighbors, open a separate checkout with `git worktree add --detach ../mail-evidence 0cf0cad96185d4fbcca69c95704fdb913968809d`. Each report identifies the revision and variant it tested.

The [archived Android developer book](https://github.com/SmallThingz/BetterMail/tree/1614b2b25f86e2d8ec7fcd1d68be5e6a3774c6fb/docs) contains the earlier module designs, release instructions and QR transfer format.
