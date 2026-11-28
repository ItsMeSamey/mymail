package app.smallthings.email.visual;

import androidx.test.platform.app.InstrumentationRegistry;
import app.smallthings.email.readerbenchmark.ReleaseReaderBridge;
import org.junit.Test;

public final class PerformanceRoutesTest {
    @Test
    public void measureRealRoutes() {
        ReleaseReaderBridge.measure(
                InstrumentationRegistry.getInstrumentation(), InstrumentationRegistry.getArguments());
    }
}
