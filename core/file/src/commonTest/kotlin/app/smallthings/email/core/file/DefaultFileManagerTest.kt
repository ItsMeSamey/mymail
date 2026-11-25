package app.smallthings.email.core.file

import com.eygraber.uri.Uri
import com.eygraber.uri.toKmpUri
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import net.thunderbird.components.core.outcome.Outcome

class DefaultFileManagerTest {
    @Test
    fun `file operations dispatch before opening, deleting or creating files`() = runTest {
        val calls = mutableListOf<String>()
        val fileSystem = object : FileSystemManager {
            override fun openSource(uri: Uri): RawSource = Buffer().also { calls += "source" }

            override fun openSink(uri: Uri, mode: WriteMode): RawSink = Buffer().also { calls += "sink" }

            override fun delete(uri: Uri) {
                calls += "delete"
            }

            override fun createDirectories(uri: Uri) {
                calls += "mkdir"
            }
        }
        val manager = DefaultFileManager(fileSystem, StandardTestDispatcher(testScheduler))
        val source = "file:///source".toKmpUri()
        val destination = "file:///destination".toKmpUri()

        val copy = async(start = CoroutineStart.UNDISPATCHED) { manager.copy(source, destination) }
        val delete = async(start = CoroutineStart.UNDISPATCHED) { manager.delete(source) }
        val mkdir = async(start = CoroutineStart.UNDISPATCHED) { manager.createDirectories(destination) }

        assertTrue(calls.isEmpty())
        assertTrue(copy.await() is Outcome.Success)
        assertTrue(delete.await() is Outcome.Success)
        assertTrue(mkdir.await() is Outcome.Success)
        assertEquals(listOf("source", "sink", "delete", "mkdir"), calls)
    }
}
