package app.smallthings.email.core.logging.internal

import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.app.common.ExceptionHandler
import app.smallthings.email.app.common.feature.LoggerLifecycleObserver
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.logging.SyncDebugLogExporter
import com.eygraber.uri.toKmpUri
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koin.dsl.koinApplication
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions

class DeliveryDebugLoggingTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun captureAndExportRemainDisabledWithoutAFileBinding() {
        val app = koinApplication { modules(coreLoggingModule) }
        try {
            val config = app.koin.get<DebugLogConfigurator>()
            config.updateSyncLogging(true)
            assertNull(config.recordingFlush())
            config.updateSyncLogging(false)
            val owner = mock<LifecycleOwner>()
            LoggerLifecycleObserver(config).onStop(owner)
            verifyNoInteractions(owner)

            val target = File(temporary.root, "unused.txt")
            val error = assertThrows(IllegalStateException::class.java) {
                runBlocking { app.koin.get<SyncDebugLogExporter>().export(target.toURI().toString().toKmpUri()) }
            }
            assertEquals("Sync log export is unavailable in this build", error.message)
            assertFalse(target.exists())
        } finally {
            app.close()
        }
    }

    @Test
    fun crashHandlerForwardsOriginalFailureWithRecordingDisabled() {
        val t = Thread.currentThread()
        val error = IllegalStateException("Synthetic failure")
        var forwarded = 0
        val handler = ExceptionHandler({ thread, cause ->
            assertSame(t, thread)
            assertSame(error, cause)
            forwarded++
        }, mock(), null)

        handler.uncaughtException(t, error)
        assertEquals(1, forwarded)
    }
}
