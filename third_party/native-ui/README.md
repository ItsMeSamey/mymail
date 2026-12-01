# SmallThingz Native UI

Email consumes `native-ui.aar` as an Android library dependency. It contains the compiled Kotlin UI, its original `smallthingz.ui` resource namespace, the generated AMOLED foreground and background, and the verified Reverb brand plate. The Android app checks its SHA-256 during configuration. The application also packages the upstream Apache-2.0 license in its legal assets. [Upstream source](https://github.com/SmallThingz/kotlin-ui)

`source.json` pins the full upstream source inventory, producer versions, AAR digest and AndroidX/coroutines dependencies. Mail compiles the shared controls, Email and Mail adapters, and eight original Reverb source files used by Mail settings and shared credential controls. The adapter policy lists the selected files and the omitted Gallery, file manager, AllDoc and Injector families. The producer retains the original upstream resources. [Producer policy](source.json)

The Gradle wrapper and Android SDK 37 can reproduce the archive. Run the following from the repository root using JDK 21. The source checkout may be reused between runs.

```sh
python3 scripts/prepare-native-ui.py /path/to/native-ui-source --rebuild /tmp/native-ui.aar
```

The command verifies the clean upstream checkout and its source hashes before selecting files for a temporary producer. It runs the original release script, foreground exporter and brand plate check. It verifies the packaged control classes and normalizes ZIP metadata for reproducibility. Normal Mail builds consume the resulting AAR directly.
