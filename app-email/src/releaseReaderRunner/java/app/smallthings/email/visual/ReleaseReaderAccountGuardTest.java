package app.smallthings.email.visual;

import androidx.test.platform.app.InstrumentationRegistry;
import app.smallthings.email.readerbenchmark.ReleaseReaderBridge;
import org.junit.Test;

public final class ReleaseReaderAccountGuardTest {
    @Test
    public void secondSeedRejectsOccupiedPrivateFixture() {
        ReleaseReaderBridge.verifyAccountGuard(
                InstrumentationRegistry.getInstrumentation(), InstrumentationRegistry.getArguments());
    }
}
