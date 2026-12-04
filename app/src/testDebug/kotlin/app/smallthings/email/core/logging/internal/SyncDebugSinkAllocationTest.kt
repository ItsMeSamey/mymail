package app.smallthings.email.core.logging.internal

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.smallthings.email.app.common.ExceptionHandler
import app.smallthings.email.app.common.feature.LoggerLifecycleObserver
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.file.DirectoryProvider
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.logging.SyncDebugLogExporter
import com.eygraber.uri.Uri
import com.eygraber.uri.toKmpUri
import io.github.vinceglb.filekit.PlatformFile
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.logging.LogLevel
import net.thunderbird.components.core.logging.LogLevelProvider
import net.thunderbird.components.core.logging.composite.CompositeLogSink
import net.thunderbird.components.core.logging.file.FileLogSink
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koin.core.Koin
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module

class SyncDebugSinkAllocationTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private class Calls {
        var sinks = 0
        var fileDirectories = 0
    }

    private fun withLogging(debug: Boolean, block: (Koin, Calls) -> Unit) {
        val calls = Calls()
        val testModule = module {
            single<PlatformConfigProvider> { object : PlatformConfigProvider { override val isDebug = debug } }
            single<DirectoryProvider> {
                object : DirectoryProvider {
                    override fun getCacheDir(): Uri = error("Unexpected cache directory lookup")
                    override fun getFilesDir(): Uri {
                        calls.fileDirectories++
                        return temporary.root.toURI().toString().toKmpUri()
                    }
                }
            }
            single<CompositeLogSink>(named(SYNC_DEBUG_LOG)) {
                CompositeLogSink(logLevelProvider = LogLevelProvider { LogLevel.DEBUG }, sinks = emptyList())
            }
            single<FileLogSink>(named(SYNC_DEBUG_LOG)) {
                calls.sinks++
                FileLogSink(level = LogLevel.DEBUG, file = PlatformFile(File(temporary.root, "email-sync-debug.txt")))
            }
        }
        val app = koinApplication { modules(coreLoggingModule, testModule) }
        try {
            block(app.koin, calls)
        } finally {
            app.close()
        }
    }

    @Test
    fun disabledSettingsAndMerelyOpeningExporterNeverCreateASinkOrTouchItsFile() {
        for (debug in listOf(false, true)) {
            withLogging(debug) { koin, calls ->
                val config = koin.get<DebugLogConfigurator>()
                config.updateSyncLogging(false)
                if (!debug) config.updateSyncLogging(true)
                koin.get<SyncDebugLogExporter>()
                assertThat(calls.sinks, name = "FileLogSink constructors").isEqualTo(0)
                assertThat(calls.fileDirectories, name = "File directory resolutions").isEqualTo(0)
            }
        }
    }

    @Test
    fun enablingDebugCaptureCreatesAndReusesOneSink() {
        withLogging(true) { koin, calls ->
            val config = koin.get<DebugLogConfigurator>()
            config.updateSyncLogging(true)
            config.updateSyncLogging(false)
            config.updateSyncLogging(true)
            assertThat(calls.sinks).isEqualTo(1)
        }
    }

    @Test
    fun disabledProcessStopAndCrashSkipTheSinkAndDispatchOnlyAfterActivation() {
        val sink = mock<FileLogSink>()
        var created = 0
        val capture = SyncDebugCapture {
            created++
            sink
        }
        val owner = mock<LifecycleOwner>()
        val config = DefaultDebugLogConfigurator(mock(), capture, isDebugBuild = true)
        LoggerLifecycleObserver(config).onStop(owner)
        verifyNoInteractions(owner)

        var forwarded = 0
        val handler = ExceptionHandler(
            defaultHandler = { _, _ -> forwarded++ },
            logger = mock<Logger>(),
            debugLogging = config,
        )
        handler.uncaughtException(Thread.currentThread(), IllegalStateException("before capture"))
        assertThat(forwarded).isEqualTo(1)
        assertThat(created).isEqualTo(0)
        verifyNoInteractions(sink)

        capture.forRecording()
        handler.uncaughtException(Thread.currentThread(), IllegalStateException("after capture"))
        runBlocking { verify(sink).flush() }
        assertThat(forwarded).isEqualTo(2)
        assertThat(created).isEqualTo(1)
    }

    @Test
    fun failedFlushStillForwardsTheOriginalCrash() {
        val flushFailure = IllegalStateException("Synthetic flush failure")
        val crash = IllegalArgumentException("Synthetic crash")
        val config = object : DebugLogConfigurator {
            override fun updateSyncLogging(isSyncLoggingEnabled: Boolean) = Unit
            override fun recordingFlush(): suspend () -> Unit = { throw flushFailure }
        }
        var forwarded = 0
        val thread = Thread.currentThread()
        val handler = ExceptionHandler({ t, cause ->
            assertSame(thread, t)
            assertSame(crash, cause)
            forwarded++
        }, mock(), config)
        assertSame(flushFailure, assertThrows(IllegalStateException::class.java) {
            handler.uncaughtException(thread, crash)
        })
        assertThat(forwarded).isEqualTo(1)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun enabledStopFlushesThroughTheExistingLifecycle() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        try {
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            val flushed = CountDownLatch(1)
            val fileSink = FileLogSink(level = LogLevel.DEBUG, file = PlatformFile(File(temporary.root, "active.log")))
            val sink = object : FileLogSink by fileSink {
                override suspend fun flush() {
                    fileSink.flush()
                    flushed.countDown()
                }
            }
            val capture = SyncDebugCapture { sink }
            capture.forRecording()
            LoggerLifecycleObserver(DefaultDebugLogConfigurator(mock(), capture, isDebugBuild = true)).onStop(owner)
            assertThat(flushed.await(5, TimeUnit.SECONDS)).isTrue()
        } finally {
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            Dispatchers.resetMain()
        }
    }
}
