# C153 reader recovery and accessibility verification

The prior C152 installation used Email application producer `df945c0` with native UI `f9d29bd`. C152's published documentation follow-up `d4cbc51fb75af1ef1b6c1f8773c738018d7765c0` is the exact source of the host keyboard run. C153 was subsequently published and installed as recorded below.

## Archive keyboard paging

One host check passed at `d4cbc51` (tree `21373d78f56de18fa2e649efc85ef1cd357b4619`). A real Android Dialog in the Robolectric fixture received Page Down and Page Up down/up events while its native folder chip held focus. Each keydown was handled and each keyup returned false as expected. The 2× light fixture scrolled its content 0 → 65 → 0 px, revealing Done, then returning to the error view. The sheet stayed expanded at offset zero, with no modal shift or event. Root and UI reviewers checked this bounded host result. [Test XML](archive-keyboard/selected.xml) · [Frames and geometry](archive-keyboard/frames/) · [Run and source index](status.json)

The staged source records, XML and three frames with geometry were validated against the originating run seal. [Staged checksums](SHA256SUMS)

## Reader recovery, deferred CID lookup and Archive focus baselines

| Run | Exact source | Outcome |
| --- | --- | --- |
| [Initial reader setup](reader-recovery-baseline/) | `5dbac1b` | Three setup failures constructing the native text style. These did not exercise persistent recovery. |
| [Corrected reader baseline](reader-recovery-baseline-v2/) | `c7dd409` | Three reproduced behavior failures. The loading UI never exposed the expected persistent error for local load failure, network failure or a missing remote message. |
| [Deferred CID baseline](reader-cid-baseline/) | `5dbac1b` | Nine passed and one failed. Ordinary rendering inspected attachment availability eagerly, before the CID context menu requested a lookup. |
| [Archive selected-focus baseline](archive-focus-baseline/) | `5dbac1b` | Both 2× host runs failed visually. Light and dark expected the selected radio to gain a visible focus outline, then lose it when focus moved away. Both top/bottom gain and loss samples were zero in each theme. [Six frames and metrics](archive-focus-baseline/frames/) |

## Candidate checks and fixture limitations

The initial combined candidate run used `f93d01f93ced6ef83572b230a5f8c3a9da47ba5d`, tree `160c91b474effe32261c17337fc55b0dd73fd0ac` and shared UI `f9d29bd`. It passed 49 of 54 checks, including all 10 deferred CID checks. Five recovery cases stopped during fixture inflation on API 28 because the host's legacy typeface used weight zero. Those five did not reach recovery assertions. [Initial candidate XML](c153-functional/)

Test-only `894ca25` adds the existing `WeightAwareTypefaceShadow` to the recovery fixture. In the five-case rerun, both partial-body checks passed. The other three reached their persistent error text and Retry controls, then failed to invoke the retry callback from the detached test view. The pinned shared button requires attachment for activation. The follow-up retained that production guard. [Fixture rerun XML](c153-recovery-fixed/)

Test-only `b879f74` moves the functional recovery fixture into an attached native input window. All five checks passed, including the three initial error and Retry paths and the two retained partial-body checks. [Attached-window XML](c153-recovery-attached/)

The separate Archive selected-focus check passed in both 2× themes at Email `894ca25`. Root and UI reviewers inspected the six frames. The selected interior matched in all samples. Both top and bottom focus gain and loss samples scored 1 in both themes, and the final samples matched the initial outline state. [Archive render XML](archive-focus-candidate/) · [Six frames and metrics](archive-focus-candidate/frames/)

### Reader error paint fixture

The separate paint harness targets the full reader layout at 320 dp and 2× text, with a focused Retry button in light and dark themes. V2 stopped during compilation on nullable accessibility-node access and produced no case result. V3 added the non-null assertion and compiled, then both cases stopped before frames because the platform-only theme could not resolve AppCompat `controlBackground` (`0x7f0400cb`) in the full reader layout. V4 uses the actual `Theme2_Main_DayNight` application theme ancestor. At `b879f74` both cases inflated the full layout, verified the localized copy and captured a loading PNG. Both then failed because the error's accessibility live region was NONE instead of POLITE. The production native XML text adapter had not forwarded the inflated source's live-region value. No focused error frame was captured in these failing runs. [V4 failures and loading frames](reader-error-paint-v4/)

Candidate `0b82ad4` forwards the source TextView's live-region value. It adds a core regression with a real TextView control and default NONE, POLITE and ASSERTIVE witnesses after text-role binding. The core check passed at `0b82ad4` (tree `6a7acf330247540e90471829e26db2ed8bf3d634`). Both themes passed the unchanged V4 fixture at the same revision. [Core XML](c153-live-region/) · [Paint XML and six frames](reader-error-paint-live-region/)

Root and UI reviewers checked all six reader frames. At host 320 × 480 mdpi and 2× font scale, the error occupied one line at 28 px with 16 px padding and no clipping, and Retry measured 112 × 54 px. The dark pane used a black backdrop. The focused Retry exposed a button node named Retry with click action. One accessibility activation returned to the prior blank loading child. These captures verify the error layout, backdrop and transition to that child. They do not show a visible loading indicator or qualify animation, focus styling relative to an unfocused state, or spoken TalkBack.

Both Archive focus checks passed separately. Independent review covered all twelve baseline and candidate frames. The baseline lacked an outline change, while each candidate theme gained the outline during focus and restored the original unfocused appearance after focus moved away. This scope is selected-radio host paint at 2×, distinct from device focus and speech. [V2 compile record](reader-error-paint-v2/) · [V3 XML](reader-error-paint-v3/)

## Production and delivery

The optimized local APK at `0b82ad4` passed static qualification. The compact unsigned APK measured 13,539,725 bytes, SHA-256 `d489920a181200522aa583eabed4775d9ccfcdb6a38adef9b51431f9ed3363ee`. Compaction preserved compressed and decoded bytes for all 766 ZIP entries. Static checks covered alignment, package identity, launcher resources, OAuth callbacks and notices for 160 runtime archives. The original production seal SHA-256 is `44c532e3dcd2b0b4fcb396ec73e8854a721a6bbbc3488b4fa11fdbc771378540`. [Payload](payload-comparison.json) · [Launcher resources](icon-resource-identity.json) · [Notice summary](notices-summary.json)

Email main read back `0b82ad4`. Collection of the original publication run briefly returned `read_pending`. Read-only reconciliation observed the published remote revision while the separate device checkout read still showed the prior clean checkout. The original publication run then exited successfully and its output was drained. The publication operation was not replayed.

CM signed with the existing certificate and installed the app in place. Independent readback confirmed 13,546,021 bytes and SHA-256 `3621e2e9faf87c7596824183cfca6236c9624173189dd4e2b90c7cde6b06c85b`. Package version 0.1.0/code 4, app identity, first install, data directories and grants were preserved. Foreground was unchanged across installation and at independent readback. [Delivery receipt](delivery.json)

## Remaining work

| Item | Current evidence or dependency |
| --- | --- |
| C154 | Separate follow-up pending. No later installation is established here. |
| Physical rendering, keyboard and spoken accessibility, device latency | Requires admission on an authorized physical test device with its active owner’s coordination. DC/RD remains stopped, and CM is reserved for final installation. Host Dialog dispatch does not qualify physical input, speech or timing. |
| Provider accounts | Private consent is still needed for account authorization. No credentials were copied, accounts changed or mail sent. |
