# C173 offline multipart swipe display

The C172 baseline is `12411f92abab62a9ccacdea4c1a132787d306778`. C173 extends offline swipe rendering to the same bounded, fully stored, attachment-free plain-text and HTML alternatives that C172 could prepare for the selected reader. The direct lookup order for ordinary HTML and plain mail remains. The ready renderer stays offline during a drag. The selected reader owns opening the message and remote-image consent.

The passive path checks the current message row, cache generation and image policy. It can reuse an exact authored-HTML cache hit without changing selected cache retention order or joining an in-flight render. On a miss it sanitizes locally without admitting the result into the selected cache. Source review approved the passive admission and cache behavior.

## Evidence

- The C172 real-store baseline ran two tests. The expected failure was a missing passive document for the stored multipart alternative. The ordinary HTML and plain-text control passed. Inputs matched before and after. `/workspace/verification/final-local-email/c173-passive-baseline.q73932vq`
- The scoped C173 host run passed all 63 tests in 150.9 seconds. The recorded inputs matched before and after. `/workspace/verification/final-local-email/c173-passive-candidate.6idg0ysa`
- The reviewed physical fixture draft is `/workspace/scratch/c173-passive-swipe-fixture/multipart-swipe-fixture-v2.patch` (SHA-256 `16e264cfbc418d681729fbcffc095bdd0bd44854daa14f901d55462f493e6a66`). It covers a canceled drag, a second drag into selection and expected differences between native pending text and the offline renderer. The fixture was integrated and compiled successfully with the existing isolated c162 application identity. Its cloud compilation receipt is `/workspace/verification/final-local-email/c173-fixture-compile.xkz427t1`. It waits for a naturally provisioned spare. Its result is conditional on that readiness and cannot establish earliest-swipe latency. Device execution remains pending.

The latest sealed optimized APK is C172 and the latest isolated QA pair is C171. C173 packaging, Chromium behavior, physical frame continuity, open and swipe latency, and installation remain unverified. CM source preflight remains blocked at process capacity. C166 is the last verified personal CM installation. [C172 packaging, DC transfer and CM status](../c172-reader/README.md)

C172 native upload to CM shared Downloads also completed with a matching SHA-256; the earlier private-path denial is retained. The unsigned artifact awaits signing and installation. `/workspace/verification/c172/cm-shared-upload.json`
