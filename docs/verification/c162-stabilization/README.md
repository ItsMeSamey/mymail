# C162 stabilization status

This work is not whole-app acceptance. C161 remains the personal CM installation. C162 is installed only as a separate offline QA app on RD and CM; the personal CM app remains C161.

## Implemented

Reader loading keeps current message flags and existence authoritative, prepares bounded sanitized HTML ahead of settled swipes, and moves advisory account lookup off the tap path. Generated plain text has proportional type and 16 CSS-pixel gutters. The reader uses the shared retained backdrop, scopes WebView darkening to authored HTML, and honors its own context's accessibility font scale.

Settings home includes theme and search. Stars/counts remain enabled and retired choices normalize at import/runtime boundaries. Dropdown selection commits through its owner on completed outside-tap/Back dismissal. Notifications use severity styling and responsive actions. The launcher icon uses the shared dark brand plate.

Authenticated MCP connections have full feature access and revocation, with no per-action permissions. The catalog has 30 tools including threaded drafts, copy/spam, synchronization, remote search, settings/navigation and bounded attachment access. This is not every application feature: folder rename/delete and some attachment workflows remain incomplete. IMAP folder creation now uses the existing protocol owner and has no live-provider qualification. Ambiguous multipart and inline-CID replies require the native editor rather than producing lossy drafts. No real email was sent or private provider accessed.

## Verification and retained failures

- V4 at `0b287cd`: 401 host cases, 85 failures. 75 were caused by exhausted cloud disk/native-runtime setup; 10 were JUnit/Mockito fixture defects. Full original XML retained.
- V5 at `258f74a`: 143 cases, six failures. New MCP/backend/navigation cases passed. Remaining failures came from the shared test application's asynchronous notification startup outliving its Koin scope.
- At `a1ff13f`: the repaired preference fixture and reader theme checks passed all 23 cases. Both isolated Android APKs assembled successfully. This does not duplicate previously passing suites as new coverage.
- Target APK: `23b65290fa898eaca38457fc21ff7d19f71d3eb7eea56d32a2da16b3c8d56399`, 13,408,752 bytes.
- Companion: `faa581946d3d57b8058ea9e86409cee903c336176296e52d2ce707bac3deade0`, 8,912,796 bytes.
- Both certificate SHA-256: `9bd8f43327109b713e2baea9498d1de817dd03f42f7753b3fb0bec8e9fc9fa19`. Manifest audit confirms dedicated target/runner, no Internet permission or personal OAuth receivers, and package-specific provider authorities.
- RD new-package installs returned Success at original receipts 101085 and 101086. Independent readback101095 confirmed hashes, app IDs11559/11560 and exact original Launcher window/task/activity. The initial focus query101073 found no lines and stopped before mutation; corrected metadata query101079 succeeded. No test outcome is inferred from installation.

RD has Android16/API36 and WebView153.0.8010.36. Window and transition scales are0.0; animator scale0.5; font scale1.0. These were not changed. Any timing must retain those conditions, and cannot establish ordinary1× motion.

`optimizeVisual` and `optimizeDebug` shrink/package a debuggable app. AGP9.5.1 explicitly disables code optimization and obfuscation in those targets. Do not describe APK compaction as a runtime speedup or call this a release benchmark.

## Latest source

`83fbbd8` updates the pin from `cb8aac89` to public UI main `64304fd4`, observed 2026-11-26 15:49:44UTC. All 1,215 preceding inputs are byte-identical; two Gallery-only files are added. The build passed and produced byte-identical target and companion APKs to the `a1ff13f/cb8aac89` producer. No redundant target reinstall is needed. `f6c41af` strengthens only the reader test fixture; its new companion SHA-256 is `cd38a541c2b6a0cba05dd4976d05fe2baaa5950c70ef66073130d3880bdf1df9`, 8,917,697 bytes, built successfully and installed as the dedicated test companion on RD and CM.

## First Android behavior result

The original dropdown run101219→101221 passed one test in3.195s. The bottom cue revealed the clipped option without persisting it; selecting50 persisted50 and reopened50, then restored25. The private display785 closed with released=true, zero escapes and no lingering owned Activities; the outer synthetic-account cleanup reached JUnit OK. Independent caller metadata before/after matched the same Launcher Activity/task/window/display. This test captured no screenshot and does not establish outside-tap persistence or reader appearance.

## Remaining qualification

Actual reader open/swipe/scroll latency, plain/HTML background and padding, dark authored tables, 2× font rendering, dropdown saving, accessibility and recovery require the prepared Android checks. Real DuckDuckGo/private provider behavior is unqualified. No claim of zero bugs, complete MCP feature coverage, faster-than-Thunderbird performance or completed personal CM delivery is justified yet.

## Follow-up source and physical evidence

`db75fb5` adds MCP folder creation. The exact selected IMAP connection authenticates before the existing one-shot admission, and a factory-owned store closes on exit. All 192 selected host tests passed (131 transport, six folder-creator, 20 codec, 35 backend). No real remote folder was created.

`872041e` shares the reader fragment’s immediately resolved account snapshot with its selected loader, removing a duplicate main-thread lookup. Account-ID validation runs before helper state changes. All 39 reader/draft host tests passed. No runtime speedup is inferred from that result.

CM dedicated QA installation completed for target `23b65290` and companion `cd38a541`, UIDs10770/10771. The original dropdown-account run776975 failed at pixel stability before the save path: one changing pixel at[616,80]. No PNG was saved. Its private display322 was released with zero escapes/lingering activities. Primary window changed from Control to Injector during the invocation; unchanged caller is not established, and no attribution or attempted restoration is claimed. CM animation scales were0.5/0.5/0.5 and font0.9; unchanged. `0bc0d71` waits for the dropdown scrim to settle and reuses the existing bounded triple-identical-frame capture; its device recovery remains pending.

RD reader2x original101552→101554 failed the ink-gutter oracle0px/0px after saving a PNG. Display786 released with zero escapes/lingering activities; exact original Launcher and IMEfalse were observed afterward. The hash-verified screenshot8e02c2f9 shows light text on a dark backdrop, with visible gutters. The oracle incorrectly counted dark backdrop pixels as ink. This diagnosis does not convert the failed instrumentation result into a pass. Requested light mode also did not match captured dark configuration; fixture correction and rerun remain pending. The source setting scales were not changed.
