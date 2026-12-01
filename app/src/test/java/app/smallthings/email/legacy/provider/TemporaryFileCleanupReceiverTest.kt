package app.smallthings.email.legacy.provider

import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Config(sdk = [35])
class TemporaryFileCleanupReceiverTest : LegacyMailRobolectricTest() {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun screenOffQueuesOneSweepAndCreationDuringDispatchKeepsRegistration() {
        val application = ApplicationProvider.getApplicationContext<Context>()
        var unregisters = 0
        val context = object : ContextWrapper(application) {
            override fun getCacheDir() = temporary.root
            override fun unregisterReceiver(receiver: BroadcastReceiver) {
                super.unregisterReceiver(receiver)
                unregisters++
            }
        }
        val jobs = ArrayDeque<Runnable>()
        val cleanup = TemporaryFileCleanup("fixture", "decrypted", { false }, Executor { jobs.addLast(it) })
        val old = File(temporary.newFolder("decrypted"), "synthetic").apply {
            writeText("old")
            assertThat(setLastModified(System.currentTimeMillis() - 4 * 60_000L)).isTrue()
        }
        fun screenOff() {
            application.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
        }
        cleanup.fileCreated(context)
        screenOff()
        assertThat(old.exists(), "Directory work must run after the receiver returns").isTrue()
        assertThat(jobs.size).isEqualTo(1)
        val redundant = mock<BroadcastReceiver.PendingResult>()
        cleanup.schedule(context, redundant)
        verify(redundant).finish()
        assertThat(jobs.size).isEqualTo(1)
        cleanup.fileCreated(context)
        jobs.remove().run()
        assertThat(old.exists()).isFalse()
        assertThat(unregisters).isEqualTo(0)
        screenOff()
        assertThat(jobs.size).isEqualTo(1)
        jobs.remove().run()
        assertThat(unregisters).isEqualTo(1)
        screenOff()
        assertThat(jobs.isEmpty()).isTrue()
    }

    @Test fun rejectedDispatchFinishesBroadcastAndAdmitsTheNextCleanup() {
        val context = mock<Context>().also { whenever(it.cacheDir).thenReturn(temporary.root) }
        var attempts = 0
        val cleanup = TemporaryFileCleanup("fixture", "decrypted", { false }, Executor {
            if (++attempts == 1) throw RejectedExecutionException("fixture")
            it.run()
        })
        val rejected = mock<BroadcastReceiver.PendingResult>()
        val succeeded = mock<BroadcastReceiver.PendingResult>()
        cleanup.schedule(context, rejected)
        cleanup.schedule(context, succeeded)
        verify(rejected).finish()
        verify(succeeded).finish()
        assertThat(attempts).isEqualTo(2)
    }

    @Test fun unavailableCacheDirectoryLeavesFilesAndRegistrationEligibleForRetry() {
        val context = mock<Context>()
        val cleanup = TemporaryFileCleanup("fixture", "decrypted", { false }, Executor { it.run() })
        assertThat(cleanup.sweep(context)).isFalse()
    }

    @Test fun replacedAppCacheDirectoryCannotRedirectTheProviderSweep() {
        val outside = temporary.newFolder("other-directory")
        val nested = File(outside, "decrypted").apply { assertThat(mkdir()).isTrue() }
        val sentinel = File(nested, "unrelated").apply {
            writeText("keep")
            assertThat(setLastModified(System.currentTimeMillis() - 4 * 60_000L)).isTrue()
        }
        val cache = temporary.root.toPath().resolve("cache")
        Files.createSymbolicLink(cache, outside.toPath())
        try {
            val context = mock<Context>().also { whenever(it.cacheDir).thenReturn(cache.toFile()) }
            assertThat(DecryptedFileProvider.deleteOldTemporaryFiles(context)).isFalse()
            assertThat(sentinel.readText()).isEqualTo("keep")
        } finally {
            Files.delete(cache)
        }
    }

    @Test fun aSlowAttachmentWriterRetainsItsPendingFileUntilRename() {
        val directory = temporary.newFolder("temp")
        val context = mock<Context>().also { whenever(it.cacheDir).thenReturn(temporary.root) }
        val resolver = mock<ContentResolver>()
        whenever(context.contentResolver).thenReturn(resolver)
        val uri = Uri.parse("content://synthetic-attachment/write")
        val bytes = byteArrayOf(4, 8, 15, 16)
        var checked = false
        val stream = object : ByteArrayInputStream(bytes) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (!checked) {
                    val staged = directory.listFiles()!!.single()
                    assertThat(staged.name.endsWith(".pending")).isTrue()
                    assertThat(staged.setLastModified(System.currentTimeMillis() - 4 * 60_000L)).isTrue()
                    assertThat(AttachmentTempFileProvider.deleteOldTemporaryFiles(context)).isFalse()
                    assertThat(staged.exists()).isTrue()
                    checked = true
                }
                return super.read(buffer, offset, length)
            }
        }
        whenever(resolver.openInputStream(uri)).thenReturn(stream)
        val completed = AttachmentTempFileProvider.stageAttachmentCopy(context, uri, directory)
        assertThat(checked).isTrue()
        assertThat(completed.readBytes().toList()).isEqualTo(bytes.toList())
        assertThat(directory.listFiles()!!.single()).isEqualTo(completed)
    }
}
