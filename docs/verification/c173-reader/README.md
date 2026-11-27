# C173 offline multipart swipe display

The C172 baseline is `12411f92abab62a9ccacdea4c1a132787d306778`. C173 extends offline swipe rendering to the same bounded, fully stored, attachment-free plain-text and HTML alternatives that C172 could prepare for the selected reader. The direct lookup order for ordinary HTML and plain mail remains. The ready renderer stays offline during a drag. The selected reader owns opening the message and remote-image consent.

The passive path checks the current message row, cache generation and image policy. It can reuse an exact authored-HTML cache hit without changing selected cache retention order or joining an in-flight render. On a miss it sanitizes locally without admitting the result into the selected cache. Source review approved the passive admission and cache behavior.

## Evidence

- The C172 real-store baseline ran two tests. The expected failure was a missing passive document for the stored multipart alternative. The ordinary HTML and plain-text control passed. Inputs matched before and after. `/workspace/verification/final-local-email/c173-passive-baseline.q73932vq`
- The scoped C173 host run passed all 63 tests in 150.9 seconds. The recorded inputs matched before and after. `/workspace/verification/final-local-email/c173-passive-candidate.6idg0ysa`
- The physical fixture compiled for the isolated c162 identity. Its passive-handoff route requires a naturally provisioned renderer spare. `/workspace/verification/final-local-email/c173-fixture-compile.xkz427t1`

## Delivery and physical result

Producer `9f9813eafc3e84e0e276157e81c4102fd466331f` built the 8,048,882-byte optimized APK, SHA-256 `89e95ba517b9e18f409641f9d932337999621466df10bef264fcd554935444b7`. Native uploads delivered the optimized APK and both QA APKs to CM. Signing produced SHA-256 `92ad6341da20ad2519a4bcd99c4f607f03b2d750cbb22da6cf0feb3a5e9b119e`. C166 remains the last verified personal installation. `/workspace/verification/final-local-email/c173-optimized-delivery.uRf0gUx8/artifact.json`

The isolated QA target and runner passed signer, 16 KiB alignment and absent-INTERNET checks. CM replaced both packages and independently read back the target SHA-256 `6b9afcd9c6beb7e0c25cb2ea138e26212a3a55100120c206a4132ed814735235` and runner SHA-256 `d5ff423b86d8ea5989d34866ae224f11084024c253fc455c565c88643d9594db`. For each package, UID, data-container inodes, first-install time and permissions digest matched the pre-install values. `/workspace/verification/final-local-email/c173-reader-qa.7qeU1w0t/qa-static.json`

On CM, the multipart compact-reader JUnit case failed with `NoSuchFieldError` for `R$string.message_view_show_remote_images_action` before captures or swipe. Display 351 closed after 13 frames, two inputs and zero escapes. The caller boundary was unchanged, QA display ownership was absent after cleanup, and the final process read was closed with empty output. Native download retained the 7,243-byte transcript, SHA-256 `36c5dbd2ad191920ed2238317d04169b162f9713ba78c9c789782306937ccf89`. Physical multipart rendering, frame continuity and swipe latency remain unqualified. `/workspace/verification/c173/delivery/cm-delivery-and-qa.json`

Earlier process-capacity holds and C172 private-path denial remain recorded with their original receipts. [C172 packaging and transfer history](../c172-reader/README.md)
