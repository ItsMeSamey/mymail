# Visual verification status

Native settings root and actual home captures passed and were inspected by root and council_ui. The first Display leaf exposed a real preference-host layout crash. The corrected APK reached capture preparation, where the strict editable-content/foreground guard rejected it before any accepted screenshot. That guard's old combined message does not identify the runtime cause. A test-only readiness/diagnostic correction is staged; Interaction remains held. No unchanged retry is authorized.

The latest direction is a Reverb reskin, with home and the email list remaining familiar. Compare actual home/list against the same-source original; assess other screens against the native design, state behavior and accessibility. No blanket pixel parity or inset defect is claimed.

See [Reverb guidance](REVERB_UI.md), [capture plan](visual-parity/HARNESS.md), [fixture matrix](visual-parity/fixtures.json) and [artifact ledger](visual-parity/manifest.json). Accepted captures are bound to their recorded APK/source hashes and configuration; they do not validate newer builds or unrendered cases.

The actual primary-home fixture uses an owned offline synthetic account, real production Activity/list and explicit message readiness. Passing cleanup removes only its recorded account and asserts the isolated store is empty. Settings root uses the same owned-session precondition. Broader source-prepared fixtures are not automatically runtime-validated.

The personal app.smallthings.email.debug install is never a fixture target. Separate app.smallthings.email.visual and .visual.tests packages have independently checked UIDs and isolated manifests. Root owns install/update/capture gates; no personal data, live OAuth, global-device setting changes or whole-display screenshots are permitted.

The exact-original production base 2d881297d9005af4d8035d382f078d07aaa0e079 has a reviewed, applied isolated test/build overlay. Its actual reference build/capture and paired home geometry comparison remain pending. Old settings/server/reader designs are behavior references, not new-design pixel goldens.
