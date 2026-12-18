package app.smallthings.email.legacy.provider

import android.net.Uri
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import app.smallthings.email.legacy.helper.MimeTypeUtil
import java.io.FileNotFoundException
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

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
