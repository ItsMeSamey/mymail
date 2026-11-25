package app.smallthings.email.legacy.activity.loader

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.activity.misc.Attachment
import app.smallthings.email.legacy.message.Attachment.LoadingState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

class ComposerAttachmentLoaderTest : LegacyMailRobolectricTest() {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val uri = Uri.parse("content://compose-attachment-test/1")

    @Test
    fun missingProviderTypeRetainsConcreteShareTypeAndLongSize() {
        registerProvider()
        val source = Attachment.createAttachment(uri, 1, "application/pdf", false, false)
        val loaded = requireNotNull(AttachmentInfoLoader(context, source).loadInBackground())
        assertEquals(LoadingState.METADATA, loaded.state)
        assertEquals("application/pdf", loaded.contentType)
        assertEquals(3_000_000_000L, requireNotNull(loaded.size))
    }

    @Test
    fun wildcardShareTypeFallsBackToFileExtension() {
        registerProvider()
        val source = Attachment.createAttachment(uri, 1, "image/*", false, false)
        val loaded = requireNotNull(AttachmentInfoLoader(context, source).loadInBackground())
        assertEquals(LoadingState.METADATA, loaded.state)
        assertEquals("image/png", loaded.contentType)
    }

    @Test
    fun restartingACompletedLoaderDeliversTheSameReadableAttachment() {
        val source = Attachment.createAttachment(uri, 1, null, false, true)
            .deriveWithMetadataLoaded("application/pdf", "fixture.pdf", 1)
        shadowOf(context.contentResolver).registerInputStream(uri, byteArrayOf(42).inputStream())
        val loader = AttachmentContentLoader(context, source)
        val completed = requireNotNull(loader.loadInBackground())
        assertEquals(LoadingState.COMPLETE, completed.state)
        val cachedFile = File(requireNotNull(completed.fileName))
        try {
            var delivered: Attachment? = null
            loader.registerListener(1) { _, data -> delivered = data }
            loader.startLoading()
            assertSame(completed, delivered)
            assertEquals(listOf<Byte>(42), cachedFile.readBytes().toList())
        } finally {
            cachedFile.delete()
        }
    }

    private fun registerProvider() {
        val info = ProviderInfo().apply {
            authority = uri.authority
            exported = true
        }
        Robolectric.buildContentProvider(MetadataProvider::class.java).create(info)
    }

    class MetadataProvider : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                addRow(arrayOf<Any>("fixture.png", 3_000_000_000L))
            }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    }
}
