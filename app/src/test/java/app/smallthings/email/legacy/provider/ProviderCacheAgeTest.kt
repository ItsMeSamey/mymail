package app.smallthings.email.legacy.provider

import android.content.Context
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import java.io.File
import java.nio.file.Files
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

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
