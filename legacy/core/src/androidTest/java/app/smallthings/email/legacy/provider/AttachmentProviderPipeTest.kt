package app.smallthings.email.legacy.provider

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.legacy.mailstore.LocalStore
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** Uses a real Android pipe in the isolated no-permissions SQLite harness. */
@RunWith(AndroidJUnit4::class)
class AttachmentProviderPipeTest {
    @Before
    fun requireIsolatedFixture() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertEquals("app.smallthings.email.sqlite.tests", instrumentation.targetContext.packageName)
        assertEquals("app.smallthings.email.sqlite.tests", instrumentation.context.packageName)
    }

    @Test(timeout = 5000)
    fun producerFailureAfterWritingPrefixIsAnErrorToTheReader() {
        val store = mock<LocalStore>()
        doAnswer {
            it.getArgument<OutputStream>(1).write(42)
            throw IOException("Synthetic provider failure")
        }.whenever(store).writeAttachmentDataToOutputStream(eq("17"), any())
        val pipe = AttachmentProvider.openAttachmentPipe(store, "17")

        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
            assertEquals(42, input.read())
            assertThrows(IOException::class.java) { input.read() }
        }
    }

    @Test(timeout = 5000)
    fun successfullyWrittenBytesEndWithOrdinaryEof() {
        val bytes = byteArrayOf(1, 2, 3)
        val store = mock<LocalStore>()
        doAnswer {
            it.getArgument<OutputStream>(1).write(bytes)
            null
        }.whenever(store).writeAttachmentDataToOutputStream(eq("17"), any())
        val pipe = AttachmentProvider.openAttachmentPipe(store, "17")

        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
            assertArrayEquals(bytes, input.readBytes())
        }
    }
}
