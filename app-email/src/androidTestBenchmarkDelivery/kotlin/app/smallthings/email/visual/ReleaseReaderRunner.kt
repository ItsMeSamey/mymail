package app.smallthings.email.visual

import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner

class ReleaseReaderRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle) {
        if (arguments.getString("class") ==
            "app.smallthings.email.visual.ReleaseReaderAccountGuardTest#secondSeedRejectsOccupiedPrivateFixture") {
            check(arguments.keySet() == setOf("class", "visualFixture", "visualSourceRevision", "visualRouteNonce"))
            check(arguments.getString("visualFixture") == "release-reader-account-guard")
            check(arguments.getString("visualRouteNonce")?.matches(Regex("[a-f0-9]{16}")) == true)
            check(arguments.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
            super.onCreate(arguments)
            return
        }
        check(arguments.keySet() == setOf(
            "class", "visualCapture", "visualDisplayIsolation", "visualRouteNonce", "visualDisplayWidthPx",
            "visualDisplayHeightPx", "visualDisplayDensityDpi", "visualSourceRevision", "visualFixtureScope",
            "visualFixture", "visualReaderTiming",
        ))
        check(arguments.getString("visualRouteNonce")?.matches(Regex("[a-f0-9]{16}")) == true)
        check(arguments.getString("visualSourceRevision")?.matches(Regex("[a-f0-9]{40}")) == true)
        check(arguments.getString("class") == "app.smallthings.email.visual.PerformanceRoutesTest#measureRealRoutes")
        check(arguments.getString("visualFixture") in setOf("perf-reader-plain", "perf-reader-html"))
        check(arguments.getString("visualCapture") == "true")
        check(arguments.getString("visualDisplayIsolation") == "private-own-focus")
        check(arguments.getString("visualFixtureScope") == "isolated-demo-performance")
        check(arguments.getString("visualReaderTiming") == "touch-down-open")
        check(!arguments.containsKey("visualReaderSampling") && !arguments.containsKey("visualSettingsSampling"))
        super.onCreate(arguments)
    }
}
