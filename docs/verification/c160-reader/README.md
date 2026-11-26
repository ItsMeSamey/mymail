# C160 reader recovery verification and delivery

C160 brings together the C158–C160 reader changes. Initial decoder failure now offers persistent Retry, and failed plain-text re-extraction preserves the readable HTML for complete and partial messages. A successful metadata-only result still follows the normal reader display. All 27 selected reader checks passed at final producer `35fbf33`. The separate nested Archive fixture passed on earlier source `f77c86a`; the Archive paths exercised by the fixture are unchanged in the final candidate.

Email application producer `35fbf3375bb35b229399f041be56afb046b6de16` with shared UI `416229b` was published, signed, installed in place and independently read back. C157 was the prior verified installation. The host checks cover targeted reader behavior and local Archive rendering. Device rendering, WebView speed and whole-app behavior remain unmeasured.

## Production and delivery

The exact-source optimized unsigned APK measured 13,545,036 bytes, SHA-256 `933ab903e11a929f61a155eb7ed590e42c0d7dc340f186a19612c33af9740697`. Static qualification covered alignment, package identity, compiled launcher resources, OAuth callbacks and notices. Compaction preserved compressed and decoded bytes for all 767 ZIP entries. The original production seal SHA-256 is `cf4bcb76a56f10a0f0c66711b6b59ada841b0104448b732053db11ddc8c87cb4`. [Payload comparison](payload-comparison.json) · [Launcher resources](icon-resource-identity.json) · [Notice summary](notices-summary.json)

The ordinary source push matched the delivery checkout. The source, signing, install and readback operations all exited 0 with original output drained. The signed installed APK measured 13,554,298 bytes, SHA-256 `ea172094ecf8a469cadca40b1559693bbdb34222c3c61ed5a22acef091465819`. The existing certificate, package and first-install identity, app data directories and grants were preserved. Foreground matched across signing and installation, then differed at independent readback. The cause is unknown, and no UI action or restoration was attempted. [Delivery receipt](delivery.json)

## Decoder Retry

Baseline `63856b9` reproduced the problem. The metadata-only control passed and displayed No text without Retry. The initial decoder failure instead landed in displayed child 2 with No text and no Retry, causing the new check to fail as intended (original `91208`, terminal `9d347f`, exit 1). [Baseline XML](c158-decode-baseline/)

The account reviewer checked the V4 fixture and source patch within the initial decode recovery scope. The proposed gate follows the existing remainder recovery guards so an already readable partial body remains eligible for its separate error path. All 17 selected host checks passed at exact `ecb02ba` (original `93619`, terminal `aa4b9e`, exit 0). The run receipt retains its original `c159-decode-candidate` label. [Reviewed fixture and source patches](reviewed-patches/) · [Candidate XML](c159-decode-candidate/)

## Full-body plain-text re-extraction recovery

A separate **View as plain text** re-extraction failure could discard readable HTML and its model. The full-body baseline at `c674546` reproduced that failure after the format request (original `30087`, terminal `ebfd33`, exit 1). The recovery retains the readable HTML and model on failure while preserving the format selection on a successful conversion. The full-only candidate `773117e` passed all 21 selected checks (original `13214`, terminal `552222`, exit 0). [Full-body baseline](c159-plaintext-baseline/) · [Candidate checks](c159-plaintext-candidate/) · [Reviewed packet](reviewed-plaintext-patches/)

## Partial-body follow-up

The distinct partial-body baseline `d8e7c66` reproduced all three failures (original `68027`, terminal `bc0d78`, exit 1). Failed conversion replaced the readable HTML view, left the plain-text toggle selected, or allowed a prior remainder network error to suppress the recovery. [Partial-body baseline XML](c160-partial-baseline/)

The reviewed V3 incremental source patch `fa14f7c8` and candidate controls `fac55ac0` are integrated at `35fbf3375bb35b229399f041be56afb046b6de16`, tree `d5ae2e5e2da118262e7937819b3e310dce4bd762`. All 27 selected reader cases passed at that exact candidate (original `39398`, terminal `32f39f`, exit 0). This final run covers the relevant full and partial conversion paths and recovery controls. The earlier 21 full-body checks were an intermediary qualification with overlapping scope. [Final candidate XML](c160-partial-candidate/)

If the helper's MIME source has been replaced or cleared, the format action keeps the visible partial HTML and reports a localized error. It does not decode a different source for that retained body.

The first scratch setup exited 1 after an empty directory reached quiet Git initialization and creation of `/legacy` was denied. The corrected scratch setup used an explicit isolated path. The tracked canonical checkout remained at `773117e` with an empty status after the incident. Git configuration byte identity was not checked. [Scratch setup receipt](reviewed-plaintext-patches/partial/scratch-setup-incident.md)

## Nested Archive list

One host check passed at exact C157 docs revision `f77c86a` (original `89540`, terminal `d75131`, exit 0). In the light 2× fixture, accessibility scrolling moved the inner folder list 0 → 144 → 0 px while the outer sheet stayed at 161 px. The restored frame matched the original byte for byte and the visible rows were legible. The error was partly outside the viewport at the outer bottom position. The fixture held no keyboard focus. One selection event carried folder ID 2. Saving and physical accessibility were outside the exercised scope. [Nested list XML](c158-archive-nested/) · [Frames and geometry](c158-archive-nested/frames/)

The C152 outer backward and C153 Page Up/Down checks remain historical evidence and were not rerun here. Physical rendering, measured device latency, and private provider consent remain open.

[Run and source index](status.json) · [Staged checksums](SHA256SUMS)
