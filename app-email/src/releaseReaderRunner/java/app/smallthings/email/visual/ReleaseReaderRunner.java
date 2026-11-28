package app.smallthings.email.visual;

import android.os.Bundle;
import androidx.test.runner.AndroidJUnitRunner;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public final class ReleaseReaderRunner extends AndroidJUnitRunner {
    private static final String ACCOUNT_TEST =
            "app.smallthings.email.visual.ReleaseReaderAccountGuardTest#secondSeedRejectsOccupiedPrivateFixture";
    private static final String ROUTE_TEST =
            "app.smallthings.email.visual.PerformanceRoutesTest#measureRealRoutes";

    private static Set<String> keys(String... names) {
        return new HashSet<>(Arrays.asList(names));
    }

    private static void require(boolean accepted) {
        if (!accepted) throw new IllegalArgumentException("Invalid benchmark instrumentation arguments");
    }

    @Override
    public void onCreate(Bundle arguments) {
        require(arguments != null);
        String nonce = arguments.getString("visualRouteNonce");
        String revision = arguments.getString("visualSourceRevision");
        require(nonce != null && nonce.matches("[a-f0-9]{16}"));
        require(revision != null && revision.matches("[a-f0-9]{40}"));
        String fixture = arguments.getString("visualFixture");
        if (ACCOUNT_TEST.equals(arguments.getString("class"))) {
            require(arguments.keySet().equals(keys("class", "visualFixture", "visualSourceRevision", "visualRouteNonce")));
            require("release-reader-account-guard".equals(fixture));
        } else {
            require(ROUTE_TEST.equals(arguments.getString("class")));
            require(arguments.keySet().equals(keys(
                    "class", "visualCapture", "visualDisplayIsolation", "visualRouteNonce", "visualDisplayWidthPx",
                    "visualDisplayHeightPx", "visualDisplayDensityDpi", "visualSourceRevision", "visualFixtureScope",
                    "visualFixture", "visualReaderTiming")));
            require("perf-reader-plain".equals(fixture) || "perf-reader-html".equals(fixture));
            require("true".equals(arguments.getString("visualCapture")));
            require("private-own-focus".equals(arguments.getString("visualDisplayIsolation")));
            require("isolated-demo-performance".equals(arguments.getString("visualFixtureScope")));
            require("touch-down-open".equals(arguments.getString("visualReaderTiming")));
        }
        super.onCreate(arguments);
    }
}
