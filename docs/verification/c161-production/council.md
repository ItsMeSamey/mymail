# C161 delivery review

The original source publication, signing, install and independent readback processes each exited 0 and their output was drained. The source publication receipt identifies a clean fast-forward to producer `75c9bba03148f5b8819b5e39c19a8916f5db350b`, tree `a261beaedbcdbd4ca1bd6f0b76e4185801be35f9`. The signing review identified the installed C160 baseline by its signed APK digest. The retained records show one C161 replacement and a separate read-only verification.

| Artifact | SHA-256 |
| --- | --- |
| Optimized unsigned APK transferred for signing | `36f27e7bf61756d47ba3983bd9235aa075e782857b52ab1a5b7b2700ac5b2f83` |
| Matched unsigned and signed payload, 767 entries | `83038d2e8adbcad3c5ae10466e67ff59a6aec30799d066b209384fc36ffe98f7` |
| Signed APK and independently read installed APK, 13,550,202 bytes | `371b8687af9f2acb13a1e38a409b6add9abc9fafd38bbea81366abe8534ffe26` |
| Signing certificate retained from C160 | `2bf6936539754cf9c4454feaae31c6d89907cfb53fb2541dc74f837176f92987` |

The signing review confirmed APK signatures v2 and v3. The installed package is `app.smallthings.email.debug`, version `0.1.0`, code `4`. Independent readback confirmed the app ID, first-install time, credential-encrypted and device-encrypted directory inodes and owners, and digest of package permission grants and flags. The recorded foreground matched before and after replacement and at readback.

These checks establish in-place replacement and continuity of the app’s data containers and permissions. The review did not inspect account records, stored messages, or database contents. Physical interaction, rendering latency and whole-app behavior remain unverified by this delivery.
