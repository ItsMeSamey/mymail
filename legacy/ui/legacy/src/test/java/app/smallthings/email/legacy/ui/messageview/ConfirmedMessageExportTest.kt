package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.feature.mail.message.export.MessageExportError
import app.smallthings.email.feature.mail.message.export.MessageExportResult
import app.smallthings.email.feature.mail.message.export.MessageExporter
import com.eygraber.uri.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConfirmedMessageExportTest {
    @Test
    fun admittedExportsFinishAndReportFailuresAfterReaderCloses() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (fails in listOf(false, true)) {
                val release = CompletableDeferred<Unit>()
                val written = StringBuilder()
                val source = Uri.parse("content://source/message")
                val destination = Uri.parse("content://destination/document")
                val exporter = object : MessageExporter {
                    override suspend fun export(sourceUri: Uri, destinationUri: Uri): MessageExportResult {
                        assertEquals(source, sourceUri)
                        assertEquals(destination, destinationUri)
                        written.append("header")
                        release.await()
                        if (fails) return Outcome.failure(MessageExportError.Io())
                        written.append("body")
                        return Outcome.success(Unit)
                    }
                }
                val owner = ConfirmedMessageExport(backgroundScope, exporter)
                var failures = 0
                val reader = launch {
                    owner.start(source, destination) { failures++ }
                    awaitCancellation()
                }
                runCurrent()
                assertEquals("header", written.toString())
                reader.cancelAndJoin()
                release.complete(Unit)
                runCurrent()
                assertEquals(if (fails) "header" else "headerbody", written.toString())
                assertEquals(if (fails) 1 else 0, failures)
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
