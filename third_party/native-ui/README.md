# Native UI dependency

Email uses the ordinary Android View components from [SmallThingz Kotlin UI](https://github.com/SmallThingz/kotlin-ui). The source revision and build inputs are pinned in `source.json`; Gradle verifies their SHA-256 values before including `:native-ui`.

The dependency is Apache-2.0 licensed. Its unmodified license is preserved in `LICENSE.txt`, and the fetched source retains its original copyright and provenance notices.

The source requires Android API 28 or later, compile SDK 37, and JVM 17 bytecode. It does not depend on Jetpack Compose.
