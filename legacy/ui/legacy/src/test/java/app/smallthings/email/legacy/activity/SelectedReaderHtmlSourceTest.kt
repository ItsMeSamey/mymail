package app.smallthings.email.legacy.activity

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mailstore.BinaryMemoryBody
import app.smallthings.email.legacy.mailstore.FileBackedBody
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.LocalMessage
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class SelectedReaderHtmlSourceTest {
    @get:Rule val files = TemporaryFolder()

    private val cache = ReaderHtmlCache.shared
    private val generation = cache.currentGeneration()
    private val owner = checkNotNull(cache.messageAtGeneration(generation, "owned", 1, 2, "selected"))

    @Test
    fun utf8LeaseMatchesNormalMimeDecodeIncludingBomAndMalformedBytes() {
        val bytes = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) +
            "<p>R\u00e9sum\u00e9 \uD83D\uDE00 \r\nNext line</p>".toByteArray() +
            byteArrayOf(0xf0.toByte(), 0x9f.toByte(), '!'.code.toByte())
        val part = MimeBodyPart(BinaryMemoryBody(bytes, "8bit"), "text/html; charset=utf-8; format=flowed")

        val lease = SelectedReaderHtmlSource(owner, ByteArrayInputStream(bytes), bytes.size)
        lease.use { assertEquals(MessageExtractor.getTextFromPart(part), it.readHtml()) }
    }

    @Test
    fun refusesShortOversizedAndPgpInputs() {
        val pgpHeader = "-----BEGIN PGP SIGNED MESSAGE-----"
        for ((html, expected) in listOf("short" to 6, "long" to 3, pgpHeader to pgpHeader.length)) {
            val data = html.toByteArray()
            val lease = SelectedReaderHtmlSource(owner, ByteArrayInputStream(data), expected)
            lease.use { assertNull(it.readHtml()) }
        }
    }

    @Test
    fun opensBoundedFileBodyAndRejectsLargerOrTransferEncodedBodies() {
        val bytes = ByteArray(160 * 1024) { 'a'.code.toByte() }
        val file = files.newFile().apply { writeBytes(bytes) }
        checkNotNull(SelectedReaderHtmlSource.capture(message(FileBackedBody(file, "7bit")), generation)?.open()).use {
            assertEquals(bytes.size, it.readHtml()?.length)
        }
        assertNull(SelectedReaderHtmlSource.capture(message(FileBackedBody(file, "base64")), generation))

        file.writeBytes(ByteArray(ReaderHtmlCache.MAX_INPUT_CHARS + 1))
        assertNull(SelectedReaderHtmlSource.capture(message(FileBackedBody(file, "7bit")), generation)?.open())
    }

    @Test
    fun rejectsBodyWithoutAnAccountOwner() {
        val file = files.newFile().apply { writeText("<p>Local HTML</p>") }
        val message = message(FileBackedBody(file, "7bit"), accountId = null)
        assertNull(SelectedReaderHtmlSource.capture(message, generation))
    }

    @Test
    fun authoritativeReadCompletesWhileTheOptionalFileSizeCheckIsBlocked() =
        readWhileOptionalStatIsBlocked(retireWhileOpening = false)

    @Test
    fun retiringDuringTheOptionalFileSizeCheckStillClosesTheStreamWithoutReadingIt() =
        readWhileOptionalStatIsBlocked(retireWhileOpening = true)

    private fun readWhileOptionalStatIsBlocked(retireWhileOpening: Boolean) {
        val sizeStarted = CountDownLatch(1)
        val finishStat = CountDownLatch(1)
        val input = RecordingInput("html")
        val file = files.newFile()
        val body = object : FileBackedBody(file, "7bit") {
            override fun getSize(): Long {
                sizeStarted.countDown()
                check(finishStat.await(5, TimeUnit.SECONDS))
                // Make the advisory read reject this length before creating an extractor.
                return 3
            }

            override fun getInputStream(): InputStream = input
        }
        val accountId = AccountIdFactory.create()
        val account = mock<LegacyAccount> { on { isFinishedSetup } doReturn true }
        val accounts = mock<LegacyAccountManager> { on { findById(accountId) } doReturn account }
        val factory = MessageLoaderHelperFactory(mock(), mock(), mock(), accounts, mock())
        val message = message(body, accountId)
        val preparation = SelectedReaderPreparation()
        val reference = MessageReference(accountId, 1L, "selected")
        val read = MessageLoaderHelperFactory.createSelectedReaderRead(reference, generation, preparation, trace = null) { message }
        val worker = Executors.newSingleThreadExecutor()
        try {
            read.run()
            verifyNoInteractions(accounts)
            val optional = worker.submit {
                runBlocking { factory.prepareSelectedReaderHtml(reference, generation, preparation, trace = null) }
            }

            assertTrue(sizeStarted.await(5, TimeUnit.SECONDS))
            assertSame(message, read.get(0, TimeUnit.SECONDS))
            assertFalse(optional.isDone)
            if (retireWhileOpening) preparation.close()
            finishStat.countDown()
            optional.get(5, TimeUnit.SECONDS)
            assertTrue(input.closed)
            assertEquals(if (retireWhileOpening) 4 else 0, input.available())
        } finally {
            finishStat.countDown()
            preparation.close()
            worker.shutdownNow()
        }
    }

    @Test
    fun pressIssuedBeforeCacheRetirementDoesNotOpenReplacementAccountOrStore() {
        val accounts = mock<LegacyAccountManager>()
        val stores = mock<LocalStoreProvider>()
        val factory = MessageLoaderHelperFactory(mock(), mock(), mock(), accounts, stores)
        val reference = MessageReference(AccountIdFactory.create(), 1L, "selected")
        val issued = cache.currentGeneration()
        cache.clear()

        assertNull(runBlocking { factory.prepareLocalReaderDocument(reference, issued) })
        verifyNoInteractions(accounts, stores)
    }

    @Test
    fun preparedImagePolicyRejectsAccountPolicyHtmlSettingsAndGenerationChanges() {
        val accountId = AccountIdFactory.create()
        val reference = MessageReference(accountId, 1L, "selected")
        val account = mock<LegacyAccount> {
            on { isFinishedSetup } doReturn true
            on { showPictures } doReturn ShowPictures.NEVER
        }
        val accounts = mock<LegacyAccountManager> { on { findById(accountId) } doReturn account }
        val normalSettings = HtmlSettings(useDarkMode = false, useFixedWidthFont = false)
        val settings = mock<MessageReaderHtmlSettingsProvider> { on { create() } doReturn normalSettings }
        val factory = MessageLoaderHelperFactory(mock(), settings, mock(), accounts, mock())
        val policy = MessageLoaderHelperFactory.PreparedReaderImagePolicy(
            reference, 2, 3, cache.currentGeneration(), normalSettings, ShowPictures.NEVER, true,
        )

        assertTrue(factory.isCurrentReaderImagePolicy(policy))
        whenever(settings.create()).thenReturn(normalSettings.copy(useDarkMode = true))
        assertFalse(factory.isCurrentReaderImagePolicy(policy))
        whenever(settings.create()).thenReturn(normalSettings)
        whenever(account.showPictures).thenReturn(ShowPictures.ALWAYS)
        assertFalse(factory.isCurrentReaderImagePolicy(policy))
        whenever(account.showPictures).thenReturn(ShowPictures.NEVER)
        cache.clear()
        assertFalse(factory.isCurrentReaderImagePolicy(policy))
    }

    @Test
    fun optionalReaderOnlyOpensAnEligibleAccountAndMatchingMessage() {
        val accountId = AccountIdFactory.create()
        val reference = MessageReference(accountId, 1L, "selected")
        val body = object : FileBackedBody(files.newFile(), "7bit") {
            override fun getSize(): Long = error("Ineligible source must stay unopened")
        }
        val account = mock<LegacyAccount> {
            on { isFinishedSetup } doReturn true
            on { isOpenPgpProviderConfigured() } doReturn true
        }
        val accounts = mock<LegacyAccountManager> { on { findById(accountId) } doReturn account }
        val factory = MessageLoaderHelperFactory(mock(), mock(), mock(), accounts, mock())
        val selection = SelectedReaderPreparation()
        val expected = message(body, accountId)
        val read = MessageLoaderHelperFactory.createSelectedReaderRead(reference, generation, selection, null) { expected }
        read.run()
        assertSame(expected, read.get())
        verifyNoInteractions(accounts)
        runBlocking { factory.prepareSelectedReaderHtml(reference, generation, selection, null) }

        val other = message(body, AccountIdFactory.create())
        val wrongAccount = MessageLoaderHelperFactory.createSelectedReaderRead(reference, generation, selection, null) { other }
        wrongAccount.run()
        assertSame(other, wrongAccount.get())
        assertNull(selection.take())
    }

    @Test
    fun retiringAnIssuanceDropsUnclaimedAndLateCandidatesWithoutOpeningThem() {
        val selection = SelectedReaderPreparation()
        val body = object : FileBackedBody(files.newFile(), "7bit") {
            override fun getSize(): Long = error("The optional file must stay unopened")
        }
        val candidate = checkNotNull(SelectedReaderHtmlSource.capture(message(body), generation))

        selection.offer(candidate)
        selection.close()
        selection.offer(candidate)

        assertFalse(selection.isCurrent)
        assertNull(selection.take())
    }

    private fun message(source: FileBackedBody, accountId: AccountId? = AccountIdFactory.create()): LocalMessage {
        val localFolder = mock<LocalFolder> { on { databaseId } doReturn 1L }
        return mock {
            on { isSet(Flag.X_DOWNLOADED_FULL) } doReturn true
            on { isMimeType("text/html") } doReturn true
            on { contentType } doReturn "text/html; charset=utf-8"
            on { folder } doReturn localFolder
            on { databaseId } doReturn 2L
            on { this.accountId } doReturn accountId
            on { uid } doReturn "selected"
            on { body } doReturn source
        }
    }

    private class RecordingInput(content: String) : ByteArrayInputStream(content.toByteArray()) {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }
}
