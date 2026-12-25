package app.smallthings.email.legacy.job

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import app.smallthings.email.backend.LaunchBackend
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.logging.SyncDebugLogExporter
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.debugging.DebuggingSettings
import assertk.assertThat
import assertk.assertions.isEqualTo
import com.eygraber.uri.Uri
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class PeriodicMailPolicyTest {
    @Test fun eachDenialStopsEarlierThanEveryFollowingObservation() {
        for (deny in 0..6) {
            var state = 0
            val observed = mutableListOf<Int>()
            while (state in 0..5) {
                observed.add(state)
                state = LaunchBackend.periodicAdvance(state, state != deny)
            }
            check(observed == (0..minOf(deny, 5)).toList())
            if (deny == 6) {
                check(state == 6)
            } else {
                check(state.inv() == deny)
                check(LaunchBackend.periodicSkipMessage(state).isNotEmpty())
            }
        }
        check(LaunchBackend.periodicSkipMessage(-1) == "Retiring periodic mail sync for a missing account.")
        check(LaunchBackend.periodicSkipMessage(-6) == "Account requires sign-in. Skipping mail sync.")
    }

    @Test fun mailboxFailureOverridesIncompletenessButAmbiguityNeverRetries() {
        val finish = LaunchBackend.SyncRule.PeriodicResult
        check(finish.plan(a = false, b = false) == 2)
        check(finish.plan(a = false, b = true) == 0)
        check(finish.plan(a = true, b = false) == 1)
        check(finish.plan(a = true, b = true) == 1)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class SyncDebugWorkerTest {
    @JvmField
    @Rule
    val folder = TemporaryFolder()

    @Test
    fun `release execution does not export or overwrite an existing destination`() = runBlocking {
        val fixture = createFixture(isDebugBuild = false)
        fixture.destination.writeText("existing destination")

        val result = fixture.worker.doWork()

        assertThat(result).isEqualTo(Result.failure())
        assertThat(fixture.exporter.calls).isEqualTo(0)
        assertThat(fixture.destination.readText()).isEqualTo("existing destination")
        assertThat(fixture.logFile.readText()).isEqualTo("synthetic sync log")
        fixture.assertLoggingDisabled()
    }

    @Test
    fun `release execution does not create an export destination`() = runBlocking {
        val fixture = createFixture(isDebugBuild = false)

        val result = fixture.worker.doWork()

        assertThat(result).isEqualTo(Result.failure())
        assertThat(fixture.exporter.calls).isEqualTo(0)
        assertThat(fixture.destination.exists()).isEqualTo(false)
        assertThat(fixture.logFile.readText()).isEqualTo("synthetic sync log")
        fixture.assertLoggingDisabled()
    }

    @Test
    fun `debug execution exports and still disables sync logging`() = runBlocking {
        val fixture = createFixture(isDebugBuild = true)

        val result = fixture.worker.doWork()

        assertThat(result).isEqualTo(Result.success())
        assertThat(fixture.exporter.calls).isEqualTo(1)
        assertThat(fixture.exporter.lastDestination).isEqualTo(EXPORT_URI)
        assertThat(fixture.destination.readText()).isEqualTo("synthetic sync log")
        assertThat(fixture.logFile.readText()).isEqualTo("")
        fixture.assertLoggingDisabled()
    }

    private fun createFixture(isDebugBuild: Boolean): Fixture {
        val logFile = File(folder.root, "synthetic-sync-log.txt").apply { writeText("synthetic sync log") }
        val destination = File(folder.root, "export.txt")
        val exporter = RecordingExporter(logFile, destination)
        val debugLogConfigurator = mock<DebugLogConfigurator>()
        val platformConfigProvider = mock<PlatformConfigProvider> {
            on { isDebug } doReturn isDebugBuild
        }
        val initialSettings = GeneralSettings(
            platformConfigProvider = platformConfigProvider,
            debugging = DebuggingSettings(isDebugLoggingEnabled = false, isSyncLoggingEnabled = true),
        )
        val settingsManager = mock<GeneralSettingsManager>()
        val data = Data.Builder().putString("exportUriString", EXPORT_URI.toString()).build()
        val parameters = mock<WorkerParameters> {
            on { inputData } doReturn data
        }
        val worker = SyncDebugWorker(
            context = ApplicationProvider.getApplicationContext<Context>(),
            baseLogger = mock(),
            logExporter = exporter,
            debugLogConfigurator = debugLogConfigurator,
            parameters = parameters,
            generalSettingsManager = settingsManager,
            isDebugBuild = isDebugBuild,
        )
        return Fixture(worker, exporter, logFile, destination, debugLogConfigurator, settingsManager, initialSettings)
    }

    private data class Fixture(
        val worker: SyncDebugWorker,
        val exporter: RecordingExporter,
        val logFile: File,
        val destination: File,
        val debugLogConfigurator: DebugLogConfigurator,
        val settingsManager: GeneralSettingsManager,
        val initialSettings: GeneralSettings,
    ) {
        fun assertLoggingDisabled() {
            verify(debugLogConfigurator).updateSyncLogging(false)
            val admitted = argumentCaptor<(GeneralSettings) -> GeneralSettings>()
            verify(settingsManager).update(admitted.capture())
            assertThat(admitted.firstValue(initialSettings)).isEqualTo(
                initialSettings.copy(debugging = initialSettings.debugging.copy(isSyncLoggingEnabled = false)),
            )
        }
    }

    private class RecordingExporter(
        private val logFile: File,
        private val destinationFile: File,
    ) : SyncDebugLogExporter {
        var calls = 0
            private set
        var lastDestination: Uri? = null
            private set

        override suspend fun export(destination: Uri) {
            calls++
            lastDestination = destination
            destinationFile.writeText(logFile.readText())
            logFile.writeText("")
        }
    }

    private companion object {
        val EXPORT_URI = Uri.parse("content://synthetic-sync-log/export")
    }
}
