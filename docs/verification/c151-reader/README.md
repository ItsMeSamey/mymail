# C151 reader and archive sheet verification

The installed C151 application source is Email `e7888512e70258c065da01bd76dd647544702d1c` (tree `500c1365344d2afbb3c645e7f24575417f8def56`) with its published shared UI pin `811bebc5941623bd853f8b0d8c8d11bf9f3bd0b0`. The native input manifest SHA-256 is `12353f079a6c93118585003fa782b8601af53bb8804bf6086c03f4ce3c399c15`. Email application source and shared UI source were published through ordinary pushes with exact remote readback. The final application render run passed at these revisions. Production APK qualification, signing, installation and independent installed-APK readback all passed. Shared main subsequently advanced to `f9d29bd`, which is under separate review.

## Reader decode failures and missing plain text

The reader now delivers the decoder's first failure to the existing error path, even when the result is null. Deduplication applies to repeated delivery from the same loader, and replacing or resetting a loader does not suppress the next loader's initial result. The explicit plain-text branch leaves an absent body absent instead of passing null to the reader HTML wrapper. Available plain text still uses the existing reader wrapper. The C149 AMOLED-black backdrop and plain-text gutter evidence carries forward unchanged from [C149](../c149-reader/README.md).

| Run | Source | Outcome |
| --- | --- | --- |
| [Initial fixture](reader-first-decode-baseline-compile/) | Email `75ec050` | Test compilation failed because the fixture reused an existing private test helper name. No reader behavior ran. |
| [Corrected baseline fixture](reader-first-decode-baseline-v2/) | Email `75ec050` | Three intended failures and one passing control. The initial and replacement loader failure callbacks were missed, and missing formatted plain text raised a null-pointer exception. |
| [Reader candidate](reader-first-decode-candidate/) | Email `d0fd79c` | 32 checks passed: 28 repository tests plus four unchanged external comparison cases covering decoder delivery, draft loading, absent formatted plain text and attachment refresh. |

## Archive sheet scroll, accessibility and clipping

Forward and backward accessibility paging should scroll the active sheet content and keep the sheet frame stationary. The shared UI change keeps accessibility and keyboard paging local only for sheet-owned viewports. Ordinary viewports retain nested scrolling, and real drags retain their existing parent transfer. The dedicated host controls exercise paging and boundary handling. Focus reveal continues through the existing content-in-view path. A separate parent-draw regression covers the software viewport clip so a child cannot paint beyond the visible viewport.

| Run | Source | Outcome |
| --- | --- | --- |
| [V5 partial render run](archive-render-v5/) | Email `75ec050` | Two failures. This partial attempt is retained separately from the later measured geometry failure. |
| [V6 geometry baseline](archive-render-v6/) | Email `75ec050` | Backward paging moved the sheet down 374 px, from `Rect(0, 0 - 320, 480)` to `Rect(0, 374 - 320, 854)`. |
| [Shared UI paging candidate](native-sheet-accessibility-candidate/) | Native UI `56b4ac1` | 47 host tests passed across sheet state, scroll owner, accessibility and content-in-view suites. |
| [Application paging candidate](archive-sheet-candidate/) | Email `46c276e` | Three host checks passed, with 19 PNGs sealed in the originating run. The known software parent-draw clip defect remained at this source. |
| [Software clip baseline](native-viewport-clip-baseline/) | Native UI `56b4ac1` | Parent compositing pixel red. Pixel `(75,35)` showed child paint where the surrounding background was expected. |
| [Software clip candidate](native-viewport-clip-candidate/) | Native UI `811bebc` | The same parent compositing pixel fixture passed. |
| [Final app and software viewport](archive-sheet-final/) | Email `e788851`, Native UI `811bebc` | Four host checks passed. The run includes dark and light recovery paint, backward accessibility paging and the software parent-draw clip regression. [Frames and geometry](archive-sheet-final/frames/) |

Final host frame review covered all 19 PNGs and three geometry reports. Sixteen PNGs match the preceding application candidate byte for byte. The remaining three differ only within x24–278 and y0–40. In both 2× scrolled states, the 320×41 handle strip matches the unscrolled strip byte for byte. All 36 selection samples passed, along with Done, retry focus and backward scroll.

[Results index](results.json) records the exit codes, XML suite counts and SHA-256 of the originating seals and logs. The staged XML and source records were checked against their original seals. [Local copy seal](SHA256SUMS) verifies the staged subset. Full logs, earlier frames and APKs are retained separately.

## Optimized APK and installed readback

The optimized local build and static qualification passed at the exact C151 source. The compact unsigned APK is 13,535,884 bytes with SHA-256 `cb4c6f7f930f228c61930406911d411661703be3eae446bcc2b0fc0018d63c17`. Compaction removed ZIP inter-entry gaps while preserving compressed and decoded bytes for all 765 entries. Checks covered alignment, manifest and application identity, compiled launcher resources, static OAuth callbacks and the notice inventory covering 160 runtime archives. [Payload comparison](payload-comparison.json) · [Production seal](reader-sheet-production.SHA256)

CM signed with the existing app certificate and updated `app.smallthings.email.debug` in place. A separate read-only check confirmed the installed SHA-256 `484f2b5f11d480df452db04cb8086523d8776ff78cf200919ba36771a3d9db16` and size 13,541,845 bytes. Package version 0.1.0/code 4, app ID, first-install identity, CE and DE data directories, grants and foreground state were preserved. Source preparation, signing, installation and readback each exited successfully and drained. [Publication receipt](publication.json) · [Delivery receipt](delivery.json)

## Remaining qualification

The tests establish local JVM and software-render behavior at the named revisions. Archive checks use the production dialog with a synthetic state producer; they verify presentation and retry event dispatch, not a real folder-server retry. Keyboard paging is covered at the owner boundary, not with a physical keyboard. Physical rendering, foreground accessibility flows and device latency remain unverified. Foreground CM admission is unresolved. Installed byte and identity checks do not establish device rendering or interaction behavior. Supported account-setting import and provider authorization still require a free foreground CM window and private user sign-in/consent. The donor Google release registration differs from the destination debug client/callback; Microsoft Desktop registration compatibility does not establish a stored grant’s binding or validity. [Account investigation](../c149-reader/README.md#account-compatibility-limits). There was no foreground takeover, credential transfer, account import or mail sending during this increment. All compilation was local under `/workspace`, with no DC/RD operations. No measured speedup or whole-app signoff is claimed.
