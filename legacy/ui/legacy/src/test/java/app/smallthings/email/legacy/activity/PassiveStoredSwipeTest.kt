package app.smallthings.email.legacy.activity

import app.smallthings.email.compat.html.cleaner.HtmlHeadProvider
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.TestCoreResourceProvider
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor
import app.smallthings.email.legacy.message.html.HtmlProcessorFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.component.inject
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PassiveStoredSwipeTest : LegacyMailRobolectricTest() {
    @Test fun ordinaryPlainAndHtmlMatchSelectedBody() {
        assertStoredSwipe("text/plain; charset=utf-8", "Plain control", "Plain control", false)
        assertStoredSwipe("text/html; charset=utf-8", "<p>HTML control</p>", "HTML control", false)
    }

    @Test fun storedAlternativeReachesPassiveFactoryWithoutOpeningMailOrFetchingPictures() {
        val body = listOf("--alt", "Content-Type: text/plain; charset=utf-8", "", "Plain sibling",
            "--alt", "Content-Type: text/html; charset=utf-8", "", "<p>HTML target</p><img src='https://example.invalid/qa.png'>",
            "--alt--", "").joinToString("\r\n")
        assertStoredSwipe("multipart/alternative; boundary=alt", body, "HTML target", true)
    }

    @Test fun plainTouchPreparationFeedsSelectedGeneratedCacheWithoutOpeningMail() {
        val cache = ReaderHtmlCache.shared
        cache.clear()
        try {
            assertStoredSwipe("text/plain; charset=utf-8", "> Quoted fixture\r\nLiteral <b>plain</b>",
                "Quoted fixture", false, checkTouchPreparation = true)
        } finally {
            cache.clear()
        }
    }

    private fun assertStoredSwipe(
        contentType: String, body: String, marker: String, externalImage: Boolean, checkTouchPreparation: Boolean = false,
    ) {
        loadKoinModules(module { single<LocalMessageUidPrefixProvider> { mock() } })
        val id = AccountIdFactory.create()
        val accounts: LegacyAccountManager by inject()
        val account = FakeLegacyAccount.create(id).copy(isFinishedSetup = true, showPictures = ShowPictures.NEVER)
        whenever(accounts.findById(id)).thenReturn(account)
        val opened: LocalStoreProvider by inject()
        val storage: MessageStoreManager by inject()
        val messages: SaveMessageDataCreator by inject()
        val attachments: AttachmentInfoExtractor by inject()
        val store = opened.getInstance(id)
        val cache = ReaderHtmlCache.shared
        try {
            val folderId = store.createLocalFolder("Fixture inbox", FolderType.REGULAR)
            val uid = "swipe"
            val raw = "From: test@example.invalid\r\nSubject: Fixture\r\nMIME-Version: 1.0\r\nContent-Type: $contentType\r\n\r\n$body"
            val mime = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }
            storage.getMessageStore(id).saveRemoteMessage(folderId, uid, messages.createSaveMessageData(mime, MessageDownloadState.FULL))
            val folder = store.getFolder(folderId)
            val selected = checkNotNull(folder.getMessage(uid))
            val options = HtmlSettings(useDarkMode = false, useFixedWidthFont = false)
            val settings = mock<MessageReaderHtmlSettingsProvider>()
            whenever(settings.create()).thenReturn(options)
            val processors = mock<HtmlProcessorFactory>()
            whenever(processors.create(options)).thenReturn(HtmlProcessor(setOf("reader"), object : HtmlHeadProvider {
                override val headHtml = ""
            }))
            val extractors = MessageViewInfoExtractorFactory(attachments, processors, TestCoreResourceProvider())
            val factory = MessageLoaderHelperFactory(extractors, settings, mock(), accounts, opened)
            val reference = MessageReference(id, folderId, uid)
            val generation = cache.currentGeneration()
            if (checkTouchPreparation) {
                assertNull("Passive lookahead keeps its authored-only admission", runBlocking {
                    factory.prepareLocalReaderDocument(reference, generation, selected.databaseId, onImagePolicy = null)
                })
                assertEquals("Expected touch preparation for a stored plain message", generation,
                    runBlocking { factory.prepareLocalReaderDocument(reference, generation) })
                assertFalse(checkNotNull(folder.getMessage(uid)).isSet(Flag.SEEN))
            }
            assertNull(runBlocking { factory.neighborDocument(reference, selected.databaseId + 1, generation) })
            val passive = runBlocking { factory.neighborDocument(reference, selected.databaseId, generation) }
            assertNotNull("Expected passive document for $contentType", passive)
            val document = checkNotNull(passive)
            assertEquals(selected.messagePartId, document.messagePartId)
            val imagePolicy = checkNotNull(document.imagePolicy)
            assertEquals(externalImage, imagePolicy.hasExternalImages)
            assertEquals(ShowPictures.NEVER, imagePolicy.showPictures)
            assertTrue(factory.isCurrentReaderImagePolicy(imagePolicy))
            assertFalse(checkNotNull(folder.getMessage(uid)).isSet(Flag.SEEN))
            folder.fetch(listOf(selected), FetchProfile().apply { add(FetchProfile.Item.BODY) }, null)
            val authoritative = extractors.create(options).forHtmlDisplayOnly().extractMessageForView(selected, null, false)
            assertTrue(document.html.contains(marker))
            assertEquals(authoritative.text, document.html)
            if (checkTouchPreparation) {
                val phases = mutableListOf<String>()
                val owner = checkNotNull(cache.messageAtGeneration(generation, id.toString(), folderId, selected.databaseId, uid))
                val cached = extractors.create(options).forHtmlDisplayOnly()
                    .extractMessageForView(selected, null, false, owner.withQaObserver { phases.add(it) })
                assertEquals(authoritative.text, cached.text)
                assertTrue(checkNotNull(cached.text).contains("&lt;b&gt;plain&lt;/b&gt;"))
                assertTrue("Selected extraction phases: $phases", "cache-hit" in phases)
            }
        } finally {
            store.delete()
            opened.removeInstance(id)
        }
    }
}
