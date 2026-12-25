package app.smallthings.email.legacy.provider

import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.helper.MimeTypeUtil
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.ui.settings.general.ProtectedStorageFiles
import app.smallthings.email.legacy.ui.settings.general.StorageCategory
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class AttachmentProviderTest : LegacyMailRobolectricTest() {
    private val testSubject = AttachmentProvider()

    @Test
    fun getTypeWithInvalidAccountIdReturnsDefaultMimeType() {
        val result = testSubject.getType(Uri.parse("content://attachmentprovider/not-a-uuid/1"))

        assertThat(result).isEqualTo(MimeTypeUtil.DEFAULT_ATTACHMENT_MIME_TYPE)
    }

    @Test
    fun queryWithInvalidAccountIdReturnsNull() {
        val result = testSubject.query(Uri.parse("content://attachmentprovider/not-a-uuid/1"), null, null, null, null)

        assertThat(result).isNull()
    }

    @Test
    fun openFileWithInvalidAccountIdThrowsFileNotFound() {
        assertFailure {
            testSubject.openFile(Uri.parse("content://attachmentprovider/not-a-uuid/1"), "r")
        }.isInstanceOf<FileNotFoundException>()
    }

    @Test
    fun getTypeWithMissingPathReturnsDefaultMimeType() {
        val result = testSubject.getType(Uri.parse("content://attachmentprovider"))

        assertThat(result).isEqualTo(MimeTypeUtil.DEFAULT_ATTACHMENT_MIME_TYPE)
    }

    @Test
    fun getTypeAfterAttachmentRowDisappearsReturnsDefaultMimeType() {
        val accountId = AccountIdFactory.create()
        val uri = Uri.parse("content://attachmentprovider/$accountId/17")
        val store = mock<LocalStore>()
        val provider = mock<LocalStoreProvider>()
        val attachment = LocalStore.AttachmentInfo().apply { type = "application/pdf" }
        whenever(provider.getInstance(accountId)).thenReturn(store)
        whenever(store.getAttachmentInfo("17")).thenReturn(attachment, null)
        loadKoinModules(module { single { provider } })

        assertThat(testSubject.getType(uri)).isEqualTo("application/pdf")
        assertThat(testSubject.getType(uri)).isEqualTo(MimeTypeUtil.DEFAULT_ATTACHMENT_MIME_TYPE)
    }
}

class AttachmentTempFileProviderTest : LegacyMailRobolectricTest() {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun interruptedReadClosesSourceAndLeavesNoVisibleFileForRetry() {
        val context = mock<Context>()
        val resolver = mock<ContentResolver>()
        val source = Uri.parse("content://synthetic-attachment/12")
        val expected = byteArrayOf(1, 2, 3, 4)
        var firstRead = true
        var closed = false
        val interrupted = object : InputStream() {
            override fun read() = error("Fixture expects buffered reads")

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (!firstRead) throw IOException("Synthetic read failure")
                assertFalse(folder.root.list()!!.any { it.startsWith("complete-") })
                firstRead = false
                buffer[offset] = expected[0]
                return 1
            }

            override fun close() {
                closed = true
            }
        }
        whenever(context.contentResolver).thenReturn(resolver)
        whenever(resolver.openInputStream(source)).thenReturn(interrupted, ByteArrayInputStream(expected))

        assertThrows(IOException::class.java) {
            AttachmentTempFileProvider.stageAttachmentCopy(context, source, folder.root)
        }
        assertTrue(closed)
        assertEquals(0, folder.root.list()!!.size)

        val copy = AttachmentTempFileProvider.stageAttachmentCopy(context, source, folder.root)
        assertArrayEquals(expected, copy.readBytes())
    }

    @Test
    fun samePartUriWithChangedBytesCreatesIndependentViewSnapshot() {
        val context = mock<Context>()
        val resolver = mock<ContentResolver>()
        val source = Uri.parse("content://synthetic-attachment/12")
        val initial = byteArrayOf(1)
        val replacement = byteArrayOf(2)
        whenever(context.contentResolver).thenReturn(resolver)
        whenever(resolver.openInputStream(source))
            .thenReturn(ByteArrayInputStream(initial), ByteArrayInputStream(replacement))

        val before = AttachmentTempFileProvider.stageAttachmentCopy(context, source, folder.root)
        val after = AttachmentTempFileProvider.stageAttachmentCopy(context, source, folder.root)

        assertNotEquals(before, after)
        assertArrayEquals(initial, before.readBytes())
        assertArrayEquals(replacement, after.readBytes())
    }
}

class ProviderCacheAgeTest : LegacyMailRobolectricTest() {
    @get:Rule val temporary = TemporaryFolder()
    private val context: Context by lazy {
        mock<Context>().also { whenever(it.cacheDir).thenReturn(temporary.root) }
    }

    @Test fun missingDirectoriesAreNotCreatedDuringCleanup() {
        assertThat(DecryptedFileProvider.deleteOldTemporaryFiles(context)).isTrue()
        assertThat(AttachmentTempFileProvider.deleteOldTemporaryFiles(context)).isTrue()
        assertThat(File(temporary.root, "decrypted").exists()).isFalse()
        assertThat(File(temporary.root, "temp").exists()).isFalse()
    }

    @Test fun replacedDecryptedDirectoryIsAnInertRegularFile() {
        val unexpected = temporary.newFile("decrypted").apply { writeText("unexpected root") }
        assertThat(DecryptedFileProvider.deleteOldTemporaryFiles(context)).isTrue()
        assertThat(unexpected.readText()).isEqualTo("unexpected root")
    }

    @Test fun expiredRegularFilesAreRemovedAndActiveFilesRemainInBothProviders() {
        for ((name, sweep) in listOf("decrypted" to DecryptedFileProvider::deleteOldTemporaryFiles,
            "temp" to AttachmentTempFileProvider::deleteOldTemporaryFiles)) {
            val directory = temporary.newFolder(name)
            val expired = File(directory, "expired").apply { writeText("old"); expire(this) }
            val fresh = File(directory, "current").apply { writeText("active") }
            assertThat(sweep(context)).isFalse()
            assertThat(expired.exists()).isFalse()
            assertThat(fresh.readText()).isEqualTo("active")
            expire(fresh)
            assertThat(sweep(context)).isTrue()
            assertThat(directory.isDirectory).isTrue()
            assertThat(directory.listFiles()!!.isEmpty()).isTrue()
        }
    }

    @Test fun replacedRootAndUnexpectedChildrenAreNeverTraversed() {
        val sibling = temporary.newFolder("unrelated")
        val sentinel = File(sibling, "unrelated file").apply { writeText("keep"); expire(this) }
        val linkedRoot = temporary.root.toPath().resolve("decrypted")
        Files.createSymbolicLink(linkedRoot, sibling.toPath())
        try {
            assertThat(DecryptedFileProvider.deleteOldTemporaryFiles(context)).isTrue()
            assertThat(sentinel.readText()).isEqualTo("keep")
        } finally {
            Files.delete(linkedRoot)
        }
        val directory = temporary.newFolder("decrypted")
        val nested = File(directory, "nested").also { assertThat(it.mkdir()).isTrue() }
        val child = File(nested, "deep").apply { writeText("keep"); expire(this) }
        val link = directory.toPath().resolve("outside")
        Files.createSymbolicLink(link, sentinel.toPath())
        try {
            assertThat(DecryptedFileProvider.deleteOldTemporaryFiles(context)).isTrue()
            assertThat(Files.isSymbolicLink(link)).isTrue()
            assertThat(child.exists()).isTrue()
            assertThat(sentinel.readText()).isEqualTo("keep")
        } finally {
            Files.delete(link)
        }
    }

    private fun expire(file: File) {
        assertThat(file.setLastModified(System.currentTimeMillis() - 4 * 60_000L)).isTrue()
    }
}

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

    @Test fun selectedExpiredCopyRequiresTheSameUnpublishedFileAtConfirmation() = runBlocking {
        val cache = temporary.newFolder("cache")
        val data = temporary.newFolder("files")
        val provider = File(cache, "temp").apply { mkdir() }
        val past = System.currentTimeMillis() - 4 * 60_000L
        val original = File(provider, "attachment-82.pending").apply { writeText("old"); setLastModified(past) }
        val complete = File(provider, "complete-attachment-83").apply { writeText("shared"); setLastModified(past) }
        val fresh = File(provider, "attachment-84.pending").apply { writeText("fresh") }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val browser = ProtectedStorageFiles(cache, data, context::getString)
        suspend fun entries() = browser.page(StorageCategory.OTHER_CACHE, ProtectedStorageFiles.CACHE, null).items
        val presented = entries().single { it.removable }
        assertThat(presented.label).isEqualTo("Expired temporary attachment copy")
        val arabicContext = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ar-SA"))
        })
        val arabicRow = ProtectedStorageFiles(cache, data, arabicContext::getString)
            .page(StorageCategory.OTHER_CACHE, ProtectedStorageFiles.CACHE, null).items.single { it.removable }
        assertThat(arabicRow.label).isEqualTo("نسخة مؤقتة من مرفق انتهت صلاحيتها")
        assertThat(arabicRow.id).isEqualTo(presented.id)
        assertThat(arabicRow.detail?.substringBefore(" · ")).isEqualTo(original.name)
        assertThat(original.renameTo(File(data, "retired-fixture"))).isTrue()
        original.writeText("new")
        original.setLastModified(past)
        assertThat(AttachmentTempFileProvider.removeExpiredCopy(cache, presented.id)).isFalse()
        assertThat(original.readText()).isEqualTo("new")
        val replacement = entries().single { it.removable }
        assertThat(AttachmentTempFileProvider.removeExpiredCopy(cache, replacement.id)).isTrue()
        assertThat(AttachmentTempFileProvider.removeExpiredCopy(cache, replacement.id)).isFalse()
        assertThat(entries().all { !it.removable }).isTrue()
        assertThat(complete.readText()).isEqualTo("shared")
        assertThat(fresh.readText()).isEqualTo("fresh")
    }

    @Test fun swappedProviderDirectoryCannotRedirectASelectedFileRemoval() = runBlocking {
        val cache = temporary.newFolder("cache")
        val data = temporary.newFolder("files")
        val directory = File(cache, "temp").apply { mkdir() }
        val file = File(directory, "attachment-81.pending").apply {
            writeText("keep")
            setLastModified(System.currentTimeMillis() - 4 * 60_000L)
        }
        val id = ProtectedStorageFiles(cache, data, ApplicationProvider.getApplicationContext<Context>()::getString).page(StorageCategory.OTHER_CACHE, ProtectedStorageFiles.CACHE, null)
            .items.single().id
        val elsewhere = File(data, "moved")
        assertThat(directory.renameTo(elsewhere)).isTrue()
        Files.createSymbolicLink(directory.toPath(), elsewhere.toPath())
        try {
            assertThat(AttachmentTempFileProvider.removeExpiredCopy(cache, id)).isFalse()
            assertThat(File(elsewhere, file.name).readText()).isEqualTo("keep")
        } finally {
            Files.delete(directory.toPath())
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
                    val attrs = Files.readAttributes(staged.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
                    assertThat(AttachmentTempFileProvider.expiredCopyId(temporary.root, staged.name, attrs) == null).isTrue()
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
