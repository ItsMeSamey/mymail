# C175 settings, compose and reader qualification

C175 integrates settings-owner updates for interaction choices, explicit override of a pending imported auto-expand folder, and fixed starred-count display in the drawer. Compose guards incomplete-draft retries and attachment loading. The reader preserves its idle-spare opportunity across a pending layout, admits flat and singleton rows, constructs the numeric progress label only when that feedback is needed, and applies a 16 CSS pixel text gutter to qualifying prose next to a standalone image. The compact diagnostic now records both operands if its pre-gesture wait fails. This batch uses shared UI revision `b43570350677333e57361ee8a26aa0cfb467686f`; the subsequent library update is separate.

## Host evidence

The following cloud run directories retain the command, source inputs, logs and available test XML under `/workspace/verification/final-local-email/`. Counts describe individual runs with overlapping selectors.

| Run | Result |
| --- | --- |
| `c175-baseline.f99dri8v` | 45 tests, five failures covering drawer counts and pending auto-expand selection |
| `c175-baseline.1y3sjyo8` | 101 tests, three failures: insufficient theme-dropdown fixture anchor space and the two idle-spare layout/scroll regressions |
| `c175-baseline.03_978md` | 83 tests, four failures covering reader feedback and prose/image gutters |
| `c175-candidate.p2jwdqo3` | 187 reported, one failure in retired swipe-renderer subscription and one skipped test. The native preference test worker hung in an unpaused Robolectric vsync drain; only that worker was terminated after two thread dumps. The swipe fixture failure was a missing theme color. No holder-contract XML was produced. Android fixture compilation succeeded. |
| `c175-candidate.qir5jzne` | 98 tests, one failure on flat-row idle-spare eligibility. Android fixture compilation succeeded. |
| `c175-candidate.24lwl18d` | All four stored-swipe tests passed, including corrected flat-row eligibility. |
| `c175-candidate.39f6o__m` | All 27 drawer tests passed, including the default-state expectation and badge/folder consumers. |

The behavior candidate recorded 38 passing incomplete-draft tests, 14 account settings tests, six MCP settings tests and five auto-expand refresh tests. The later settings run recorded 20 passing native preference tests. The recovery lane also passed all 69 list and three holder cases; later reader lanes passed nine idle-spare, 46 delayed-loading, 21 cleaner and seven theme cases. The known import-journal race, overlapping folder refresh qualification and OpenPGP provider launch-failure recovery edge remain open.

## Render evidence

Offline desktop Chromium rendered six synthetic documents per theme against the baseline and candidate cleaner and projection. In both themes the qualifying paragraph moved from x=0 to x=16 CSS pixels. At DPR 2 its first ink moved from x=1 to x=33 physical pixels. The 240 CSS pixel image retained its width and position. The authored 27-pixel inset, full-width table and authored card retained their geometry.

Original cloud evidence root: `/workspace/scratch/c175-blocked-flow/samples/`. Copies of the reports and four exact-message frames are in `renders/` beside this document. These Chromium frames establish geometry, not Android timing or native grain.

| Build | Geometry and exact fixture images |
| --- | --- |
| Baseline | `baseline/geometry.json`, `baseline/exact-light.png`, `baseline/exact-dark.png` |
| Candidate | `candidate/geometry.json`, `candidate/exact-light.png`, `candidate/exact-dark.png` |

Physical Android WebView gutter and swipe qualification at 1×, live private-provider workflows and full user acceptance remain pending. C174 phone measurements apply to the earlier artifact.
