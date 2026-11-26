# C152 shared UI verification

C152 application producer `df945c0048f651f2010d750aca126090add4ec96` (tree `5ae14bc476a98c5be6cffa515ca777888b9751a0`) pins published shared UI `f9d29bdbaadedd56f0f228141fd78707e5433c4a` (tree `7d9b45b961bfd1fb9e9e333cf769a98751f406a6`). The upstream observation confirmed ancestry from C151 pin `811bebc`. The reviewed manifest has 1,183 inputs, up from 1,174, and SHA-256 `53b1332498255efb2af267814a55979abf4c846f7e80087e5fdba8c53fa702ab`. [Observed revision](latest-observation.json) · [Pin review](pin-review.json)

## Menu cancellation and archive sheet checks

- The test-only baseline `f1659d1` with shared pin `811bebc` reached the attached, laid-out popup and focused menu row. Enter down was handled. After cancellation, Enter up incorrectly invoked the action once, where zero calls were expected. [Baseline XML](menu-cancel-baseline/selected.xml)
- With the `f9d29bd` pin, the same cancellation path kept the popup open and focus on the row without invoking the action. A fresh down/up pair invoked it exactly once and closed the popup. The sort choices and checked state, overflow icon alignment and error ink, and two popup retirement/misuse contract controls also passed.
- All seven selected host checks passed across four suites, including the archive sheet backward accessibility action and software viewport clip. The same V6 archive fixture at 2× kept the sheet frame `[0,0][320,480]` expanded at offset 0. Both accessibility actions were accepted, content scroll moved 0 → 65 → 0, and the error state, enabled Done control and checked row were preserved. [Staged reports](menu-cancel-candidate/) · [Three frames and geometry](menu-cancel-candidate/frames/) · [Run index](results.json)

Reviewers found no blocker within the checked source and visual scope. The three light 2× frames are byte-identical to C151’s corrected V6 frames. C149 reader and black-theme evidence and the C150 icon renders carry forward. [Review record](council-review.json)

The sealed subset contains XML, source bookends, run exits, and the final V6 frames and geometry. C151 reports remain in C151 evidence. The upstream review and selected host checks cover the exercised Email surfaces. Other shared consumers and physical accessibility, rendering and latency remain unverified.

## Publication and delivery

While publishing the prior C151 documentation, CM initially failed to start the worker and two stale-context calls returned `INVALID_ARGUMENT`. A fresh context reconciled a clean `e788851` checkout and matching remote main before the recovered ordinary publication of docs-only `2adbd19`. This record concerns C151 documentation and supplies the starting context for C152. [Publication recovery](cm-publication-recovery.json)

The first C152 source upload receipt poll returned a transient internal error. The original receipt confirmed completion without resubmission. Read-only preflight verified the installed C151 APK. The ordinary source push and readback confirmed `df945c0` on Email main. CM used the same producer for delivery. [Delivery preflight](delivery-preflight.json)

The optimized compact unsigned APK measured 13,536,909 bytes with SHA-256 `74b7382425fb80a143422dbef310563d6e16e7c8be3ea4614e925a15fd5ea654`. Static qualification covered 16 KiB alignment, all 765 ZIP payload entries, the compiled launcher resources including the shared #111111 Reverb plate, OAuth callbacks and notices covering 160 runtime archives. The original production seal SHA-256 is `9c0b30018d1fd6e12d8f23a7284c004a2fc34e117c3c45c3f2768391c520132d`. [Payload comparison](payload-comparison.json) · [Icon identity](icon-resource-identity.json) · [Notices](notices-summary.json)

CM signed with the existing certificate and installed in place. Independent readback confirmed 13,545,941 bytes and SHA-256 `f520aec8e3263c4750173fe8d579cd3a4738e7a27183252777796cd1e056e8f9`. Package version 0.1.0/code 4, app ID, first-install identity, data directories and grants were preserved. Foreground matched across installation and differed at independent readback. No foreground takeover or app action followed. [Delivery receipt](delivery.json)

Physical rendering, keyboard and spoken accessibility, and measured device latency remain unverified. Provider consent remains open. No credentials were transferred or mail sent.
