# C166 shared UI and delivery qualification

The frozen Email producer is `1a3e81e3ae08575079b5d63296bb8aaaf18bb08e`, tree `e43ba01fda599e48e3e1daa253acd7798ad8e81c`. It pins published shared UI and Mail source `a4d89634a442fb539c9e32014e4e28c49328783a` with 1,257 pinned inputs. The separate Mail source build finished in 2m 8s, its push succeeded, and remote main readback matched. [Mail source build](/workspace/verification/c166/mail-facade-build) · [Mail publication receipt](/workspace/verification/c166/mail-publication.json)

Email main was published and read back at the frozen producer `1a3e81e3ae08575079b5d63296bb8aaaf18bb08e`. The user-authorized Git credential transfer was encrypted and limited to the GitHub entry. No plaintext credential appears in the receipt. The push and remote main readback succeeded. [Access receipt](/workspace/verification/c166/access-and-transfer.json) · [Final Email publication](/workspace/verification/c166/email-publication.json)

## Consumer host check

At the frozen producer the first lane completed in 5m 26s with exit 1 and 51 of 53 cases passing. The glyph case failed during native NotoSansBengali extraction with a secondary teardown failure. The account badge case failed creating its temporary directory. Both failures came from exhausted disk space. Cleanup removed generated transforms and verified generated APK duplicates, keeping the staged artifacts and maps. The same-source glyph retry passed in 52s and the badge retry passed in 50s. All eight decoded RGBA frames and four geometry TSVs matched C165. This qualifies the bounded host checks and preserves their failed first executions. [Original XML and counts](/workspace/verification/c166/initial-consumer-host/results.json) · [Glyph recovery](/workspace/verification/c166/toolbar-native-recovery/results.json) · [Badge recovery](/workspace/verification/c166/badge-native-recovery/results.json) · [Frames](/workspace/verification/c166/header-frames) · [Space recovery](/workspace/verification/c166/native-recovery-space.json)

## Native CM file transfer

A 48-byte native attachment upload and a native text write to separate fresh paths both returned `permission_denied` in a fresh Termux context. An explicit Termux mode write to an absolute path also returned `permission_denied`, ruling out context argument handling as the sole cause. A native read succeeded. The Termux process reported the same UID for itself and the ordinary destination directory, found the directory writable, and confirmed both new paths were absent. The CM action permission was already set to Allow all actions. Filtered own-UID and system diagnostics found no matching error lines. The failures reproduce across native upload and text write. The receipts do not identify the denied operation or establish a common internal cause. No permission changes, alternate APK transport, or installation were performed. [Transfer and diagnostics receipt](/workspace/verification/c166/access-and-transfer.json)

A read-only review of Control checkout `40c5b05` found that the native text helper maps operating-system permission errors to the same receipt without reporting the failing operation. An ordinary Termux child under the matching UID successfully opened and immediately acquired and released a nonblocking exclusive lock on the destination directory. The filtered system log showed no matching directory denial. The checkout has not been tied to the installed helper, and its native text helper does not implement attachment upload. The exact denied operation and repair are still unverified. [Read-only lock and audit receipt](/workspace/verification/c166/native-file-parent-lock-diagnostic.json)

Read-only installed-package inspection found that the packaged and extracted
native file helper have identical SHA-256
`45e798a793bbacca49742834c6be5874229b2735adaf2fcff7d6540214fc6d6e`
and size 1,316,656 bytes. The checkout's generated helper and its existing debug
and release APK entries instead have SHA-256
`5ac4f00b32b99e2c388792afa58697ad41d1e2fddc2a4b4fb3e738421d50f335`
and size 904,416 bytes. The installed package and checkout both declare version code 36. The available checkout
therefore cannot attest to the installed helper's implementation. This difference
alone does not establish stale source or explain the denial; build configuration
could also change the binary. No helper replacement or Control modification was
performed. [Installed helper identity](/workspace/verification/c166/cm-native-helper-identity.json)

A bounded follow-up checked the Control checkout's documentation, native build
scripts and existing release metadata. No record matched the installed helper or
the installed APK (`d1bef29b09139d5e11417c85a373d5b31455607a06a533686569b468979470e6`,
35,821,907 bytes). The checked version interfaces do not expose a source revision.
All five read-only processes finished with empty closed drains. The remaining
source-level diagnosis needs a build manifest binding the installed hash to its
source/toolchain, or a diagnostic identifying the failed operation and OS error
from that installed helper. [Bounded provenance lookup](/workspace/verification/c166/cm-native-helper-provenance.json)

## Artifacts and device evidence

The exact C166 optimized delivery build passed in 8m 55s. The staged unsigned APK is **8,032,414 bytes**, SHA-256 `e82522564b33a686eefddf1adbf164c1ebbee97cae69102214cfced41603c7f0`. Independent readback verified all static input hashes and all eight R8 archive hashes and lengths. The audit passed app identity and version, manifest and XML policy, flags, demo compatibility, persisted workers and MCP constructor, Glide registration, icon resources, and notices. The notice run covered 161 runtime artifacts, 84 embedded texts, and 22 manual notices, with no unmatched text. [Artifact](/workspace/verification/final-local-email/c166-optimized-delivery.dqIIScCs/artifact.json) · [Static verdict](/workspace/verification/final-local-email/c166-delivery-static/verified.oidDi4b2/result.json)

The APK is 88 bytes larger than the exact C165 baseline. The resource table and 21 compiled layout entries changed at the binary level. An independent comparison resolving numeric resource IDs to names found identical decoded XML trees for all 21 layouts. Packaged legal payloads are byte-identical. [Size and resources](/workspace/verification/final-local-email/c166-delivery-static/verified.oidDi4b2/packaged-size.json)

The exact-source isolated QA package build passed in 5m 5s. The target is **13,576,828 bytes** (SHA-256 `6f50ca18e3c77390d14bc3e5152f0e3af40f49ef3006410eb84ab5b9851e63bd`). The instrumentation APK is **9,050,800 bytes** (SHA-256 `e0aa0f4c77f4ac4373fbf9d130e59717835f640f6ff47e3847820ac455390bf5`). Independent readback verified both APK hashes, signer, no Internet permission, 16 KiB alignment, and all 15 archived mapping hashes and lengths. The changed instrumentation DEX retains both runtime-annotated newsletter and compact-reader JUnit methods, selectors and isolation guard strings. [QA static receipt](/workspace/verification/final-local-email/c166-reader-qa.5g7oEAEn/qa-static.json)

The last verified CM install remains `5337d0e`. Physical reader latency and launcher acceptance remain unqualified. Account migration and personal mail provider access are outside the current delivery scope.

## Remaining dependency

The needed CM evidence is the installed file handler's failing operation and OS
error for upload job `6ce3fd39eec4fe2ede695ae0cd3fa3d5` and text-write jobs
`b795299a0d45c6819001de6ee94a166b` and `cdaf900c807cb48caf8c12e07a08cc26`.
The advertised receipt API omits that detail. The checked-out helper is not an
attestation of the installed binary. Neither a permission change nor a different
APK transfer path was used to get around these failures. Git authentication is
working and is no longer a delivery-preparation dependency.

CM signing, preserving installation, actual WebView captures and open/swipe
measurements still need the supported transfer path to work. The cloud checks do
not establish whole-app readiness or device performance. No real email was sent,
and no mail-provider credentials or email account data were migrated.

The original failures, staged artifacts and mapping archives are retained. Only
inactive generated outputs and unused standalone toolchain caches were reclaimed.
[Native-test space recovery](/workspace/verification/c166/native-recovery-space.json)
· [Delivery output archive](/workspace/verification/c166/delivery-output-rotation/manifest.json)
· [QA output archive](/workspace/verification/c166/qa-output-rotation/manifest.json)

## Subsequent CM delivery

The later explicit DC cross-transfer fallback recovered transport. C166 was signed and installed in place on CM with independent readback preserving its certificate, identity, data-container metadata and permissions. The diagnostic failures above remain historical evidence. Actual reader timing and the unqualified newsletter attempt are recorded in [C167’s delivery follow-up](../c167-reader/README.md).
