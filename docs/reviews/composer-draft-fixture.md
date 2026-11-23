# Composer draft fixture ownership review

Source-clear for build/native-ui-retirement/composer-draft-fixture/manifest.json, SHA-256 cae86a0197b00bfc26c901f42bf65a632992c45e6c9722c824238a33f55f7b9d. Both live preimages and staged afterimages were independently hashed and matched.

The Kotlin afterimage is exactly the original file after replacing its two com.google.android.material.R.style.Theme_Material3_Light_Dialog references with TestR.style.Theme_ComposerDraftTest_Dialog. Both versions contain 13 @Test cases. No case body, helper, lifecycle assertion, setup behavior other than those theme references, or test enablement changed.

The XML afterimage parses. Its dark fixture now inherits production-owned Theme2.Main.Dark. The existing light fixture still inherits Theme.Legacy.Test, whose staged production parent is Theme2.Main.Light. Existing recipient token/text colors and OpenPGP overrides are unchanged.

The new app-owned dialog fixture derives from Theme2.Main.Light and explicitly sets floating-window, null-frame, dimming, adjustPan, outside-touch and no-title/action-bar flags. Those values match the intended production floating-host subset in the thin-theme stage. The fixture does not reproduce every translucent window/background/animation attribute, and these tests do not establish production dialog rendering parity.

Reviewed afterimage identities:
- MessageComposeIncompleteDraftTest.kt: 3e016b45f50645e8682f2db927c4602694a3c553105f413b5b2c4e59f3b8bab6
- composer_draft_test_theme.xml: 231dcf2276da2f096eebc56d8b6efb2677bd5e2d9d12b193703e24ee51530d02

Integration still requires the referenced thin-themes stage and parent-owned Theme2/AppCompat graph. This is a finite fixture ownership review, not approval of that entire theme stage. No production file was changed, no build or test was run, and no post-change 13/13 pass is claimed.
