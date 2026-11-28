# C195 reader follow-up

Email remains unqualified for production. No personal installation, account, permission or signing change occurred in this increment.

## Authored HTML canvas and padding

A neutral body stylesheet could lose the native reader canvas and side gutters when an empty sibling stylesheet was present, or when the same opaque colors used RGB notation instead of hex. The classifier now ignores only unqualified empty/ASCII-whitespace stylesheet peers and admits bounded, valid solid RGB declarations through the existing color parser. Authored spacing and unsupported layouts/paint remain unchanged. Malformed whitespace/digits, alpha colors, gradients and table layouts remain negative controls.

The six focused `:library:html-cleaner:test` cases reproduced two named assertion failures plus four passing controls on the baseline, then all six passed with the fixes. Original baseline run `c195-html-paint-host-28087dc-baseline.q35yzn3b` took 51.40 seconds (expected Gradle exit 1). Candidate `c195-html-paint-host-28087dc-candidate.wg4do959` took 41.55 seconds (Gradle exit 0). These durations are test-suite execution times, not rendering benchmarks. Baseline XML SHA256: `f86cb6d798d308b7d8d3ba23b1ba1da3229e72549e8af61c1c227f46baef5d2c`; candidate: `c21a844c83ba590ddeb745de6066f2ed78d7deb6f597da791c1fb3eac5f09947`. The original candidate admission failure `.1g_x_rzi` remains recorded; no Gradle task ran in that attempt. Independent XML/source review passed. Rendered physical qualification is pending.

## Optimized benchmark artifact failure

Candidate source `28087dcee45ee193e08926f14a36caabad3fb6d3` built both isolated full-R8 APKs in 13m41s, with release Android dependency variants and unchanged OOM counters. Original run `c194-reader-flagwait-candidate.ysbkvk_q` retained Gradle exit 0 and wrapper exit 1. The initial postprocessor could not decode modified UTF-8 from dexdump; a lossless decoder correction then exposed a real separate-APK callback ABI mismatch. Target Function5 dispatch used Serializable as its fifth parameter while the runner callback implemented Object. The runner also retained dangling flag-provider/coroutine references. The artifacts were not installed, and their baseline was not built. Subsequent failed focused/ordinary/flag-wait checks remain separate evidence.

The corrective benchmark-only ABI and target-owned flag verification changes require fresh compilation and emitted linkage checks before device timing. The C193 ordinary runs remain slower observations; no C194/C195 speedup is established.
