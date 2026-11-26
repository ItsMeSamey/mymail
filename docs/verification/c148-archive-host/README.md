# Archive sheet: bounded host rendering evidence

These are host Bitmap captures of the production Archive DialogFragment and shared NativeActionSheet, with a controlled synthetic state producer. They are not physical-device screenshots. Email source was `96ae7fa921b013b1ccc29c0424fc2f73bcd2ca0c`, with application inputs unchanged from APK producer `cc82def0a3beb7c9ae41e15d1b4c74bcf6519841`. Shared UI was `eeaec693da26d192d577942fd4df0da8bb497e03`. No product source changed for this check.

V4 passed one API 35 Robolectric native-graphics case at a 320 × 480 mdpi light viewport, with requested font scales 1 and 2. The six captures show lookup failure, save failure and retry focus. Actual title paint grew from 22 to 35 px and error paint from 14 to 26 px. Lookup errors and folder names are readable. Selecting Saved mail clears the save error. Direct focus requests and click dispatch passed; keyboard traversal, spoken accessibility and real backend retries were not exercised.

## Findings still open

- At large text, the save-error sheet has 65 px of overflow; only 5 px of the Done label are initially visible. The fixture attempted scrolling only after selection cleared the error and removed that overflow. Reaching Done while the error remains is unverified.
- Both retry images paint Archive and Saved mail blue although the state selects Saved mail. The preceding save-error images paint all three rows gray although Archive is selected. Selection paint is therefore **unqualified**, despite the host test passing.

Independent source review found one selected-folder equality binding and a transparent focused-but-unselected target. The color surface draws an interpolated value. V4 advances a paused shadow Choreographer and checks stable bounds, alpha and scale, but never checks terminal color or clock alignment between System.nanoTime and frame timestamps. Host animation lag is plausible, not proven. These images alone do not establish a shipping selection defect or justify changing production code.

## Failed fixture attempts retained

V1 produced the regular-text lookup image, then stalled in the shadow Choreographer; the owned test executor was terminated and Gradle exited 1. Its skipped/cancelled XML is not a test pass. V2 failed on host Activity focus admission and produced no image. V3 produced three regular-text frames then failed on the second Activity focus admission; its save-error layout also clipped rows. V4 waited for actual ViewRoot attachment, interleaved layout with positive frame time and loaded choices before inducing a save error. The previous runs remain failures, not replaced passes.

The original qualification seals reference retained absolute local paths; the relative SHA256SUMS covers the evidence copied here. Build logs and earlier partial images remain in the local sealed records. The archived init script names its original external fixture location and is not wired into normal repository tests.

No new physical input, installation, account operation, timing result, dark-theme qualification, compositor check, IME check or whole-app signoff is provided. C147 production and visual APK identities remain unchanged. CM installation still awaits an admitted free window; DC/RD remain stopped. The local QA certificate still differs from the deployed QA certificate.
