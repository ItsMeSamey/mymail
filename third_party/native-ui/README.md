# SmallThingz Native UI

Email consumes `native-ui.aar` as an Android library dependency. It contains the compiled Kotlin UI, its original `smallthingz.ui` resource namespace, the generated AMOLED foreground and background, and the verified Reverb brand plate. The Android app checks its SHA-256 during configuration. The application also packages the upstream Apache-2.0 license in its legal assets. [Upstream source](https://github.com/SmallThingz/kotlin-ui)

`source.json` pins the source commit, individual source inputs, producer versions, AAR digest and AndroidX/coroutines dependencies. The Gradle wrapper and Android SDK 37 can reproduce the archive. Run the following from the repository root, using JDK 21. The source checkout may be reused between runs.

```sh
python3 scripts/prepare-native-ui.py /path/to/native-ui-source --rebuild /tmp/native-ui.aar
```

The regeneration command builds the original upstream release script in a temporary producer containing only the native library. It runs the pinned foreground exporter and brand plate check. ZIP metadata and entry ordering are normalized so debug and release archives with identical payloads compare byte for byte. Normal Email builds use the checked-in archive directly.
