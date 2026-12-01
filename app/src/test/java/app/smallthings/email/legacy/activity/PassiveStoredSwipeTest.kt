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
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.reader.api.html.MessageReaderHtmlSettingsProvider
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.UiTestCoreResourceProvider
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.FolderType
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor
import app.smallthings.email.legacy.message.html.HtmlProcessorFactory
import app.smallthings.email.legacy.ui.messagelist.MessageListItemMapper
import app.smallthings.email.legacy.ui.messageview.isEligibleForReaderSwipeSpare
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.koin.core.component.inject
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@Config(application = ReaderTestApp::class, sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PassiveStoredSwipeTest : LegacyUiRobolectricTest() {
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

    @Test fun plainTouchPreparationFeedsPassiveAndSelectedGeneratedCacheWithoutOpeningMail() {
        val cache = ReaderHtmlCache.shared
        cache.clear()
        try {
            assertStoredSwipe("text/plain; charset=utf-8", "> Quoted fixture\r\nLiteral <b>plain</b>",
                "Quoted fixture", false, checkTouchPreparation = true)
        } finally {
            cache.clear()
        }
    }

    @Test fun flatRowsAndSingletonThreadsQualifyForIdleSpareWhileGroupedConversationsDoNot() {
        val id = AccountIdFactory.create()
        val accounts: LegacyAccountManager by inject()
        val account = UiFakeLegacyAccount.create(id).copy(isFinishedSetup = true, openPgpProvider = null)
        whenever(accounts.findById(id)).thenReturn(account)
        val opened: LocalStoreProvider by inject()
        val storage: MessageStoreManager by inject()
        val messages: SaveMessageDataCreator by inject()
        val store = opened.getInstance(id)
        try {
            val folderId = store.createLocalFolder("Fixture inbox", FolderType.REGULAR)
            val messageStore = storage.getMessageStore(id)
            fun insert(uid: String, date: String, parent: String? = null) {
                val raw = buildList {
                    add("From: test@example.invalid")
                    add("Subject: $uid")
                    add("Date: $date")
                    add("Message-ID: <$uid@example.invalid>")
                    if (parent != null) add("In-Reply-To: <$parent@example.invalid>")
                    add("Content-Type: text/plain; charset=utf-8")
                    add("")
                    add("Stored reader fixture")
                }.joinToString("\r\n")
                val mime = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }
                messageStore.saveRemoteMessage(folderId, uid, messages.createSaveMessageData(mime, MessageDownloadState.FULL))
            }
            insert("single", "Tue, 1 Jan 2030 10:00:00 +0000")
            insert("parent", "Tue, 1 Jan 2030 11:00:00 +0000")
            insert("reply", "Tue, 1 Jan 2030 12:00:00 +0000", parent = "parent")
            val preferences = mock<MessageListPreferencesManager> {
                on { getConfig() }.thenReturn(DisplayMessageListSettings())
            }
            val mapper = MessageListItemMapper(MessageHelper(UiTestCoreResourceProvider(), mock(), preferences),
                account, preferences, null)
            val selection = "folder_id = ?"
            val args = arrayOf(folderId.toString())
            val grouped = messageStore.getThreadedMessages(selection, args, "date DESC", mapper)
            assertEquals(listOf("reply" to 2, "single" to 1), grouped.map { it.messageUid to it.threadCount })
            assertFalse(grouped.first().isEligibleForReaderSwipeSpare())
            assertTrue(grouped.last().isEligibleForReaderSwipeSpare())

            val flat = messageStore.getMessages(selection, args, "date DESC", mapper)
            assertEquals(listOf("reply" to 0, "parent" to 0, "single" to 0), flat.map { it.messageUid to it.threadCount })
            val folder = store.getFolder(folderId)
            flat.forEach { row ->
                assertTrue("Stored flat row ${row.messageUid} represents an individual message", row.isEligibleForReaderSwipeSpare())
                assertFalse(checkNotNull(folder.getMessage(row.messageUid)).isSet(Flag.SEEN))
            }
        } finally {
            store.delete()
            opened.removeInstance(id)
        }
    }

    private fun assertStoredSwipe(
        contentType: String, body: String, marker: String, externalImage: Boolean, checkTouchPreparation: Boolean = false,
    ) {
        val id = AccountIdFactory.create()
        val accounts: LegacyAccountManager by inject()
        val account = UiFakeLegacyAccount.create(id).copy(isFinishedSetup = true, showPictures = ShowPictures.NEVER)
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
            val extractors = MessageViewInfoExtractorFactory(attachments, processors, UiTestCoreResourceProvider())
            val factory = MessageLoaderHelperFactory(extractors, settings, mock(), accounts, opened)
            val reference = MessageReference(id, folderId, uid)
            val generation = cache.currentGeneration()
            var stagedPlain: String? = null
            runBlocking {
                factory.prepareLocalReaderDocument(reference, generation, selected.databaseId, includePlainText = true,
                    onPressedPlain = { html, policy ->
                        assertEquals(reference, policy.reference)
                        assertEquals(selected.messagePartId, policy.messagePartId)
                        assertFalse(policy.hasExternalImages)
                        stagedPlain = html
                    }, onImagePolicy = null)
            }
            if (!contentType.startsWith("text/plain")) assertNull(stagedPlain)
            if (checkTouchPreparation) {
                assertNotNull(stagedPlain)
                assertNull("Passive lookahead keeps its authored-only admission", runBlocking {
                    factory.prepareLocalReaderDocument(reference, generation, selected.databaseId, onImagePolicy = null)
                })
                assertEquals("Expected touch preparation for a stored plain message", generation,
                    runBlocking { factory.prepareLocalReaderDocument(reference, generation) })
                assertFalse(checkNotNull(folder.getMessage(uid)).isSet(Flag.SEEN))
            }
            assertNull(runBlocking { factory.neighborDocument(reference, selected.databaseId + 1, generation) })
            val palette = app.smallthings.email.legacy.view.PassiveReaderPalette.capture(
                org.robolectric.RuntimeEnvironment.getApplication(),
            )
            val passive = runBlocking { factory.neighborDocument(reference, selected.databaseId, generation, palette) }
            assertNotNull("Expected passive document for $contentType", passive)
            val document = checkNotNull(passive)
            if (contentType.startsWith("text/plain")) {
                assertNull(document.projection)
            } else {
                assertEquals(palette.recipe().project(document.html), checkNotNull(document.projection).take(document.html, palette.recipe()))
            }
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
                assertSame("Passive swipe reuses the touch-prepared immutable document", stagedPlain, document.html)
                val phases = mutableListOf<String>()
                val owner = checkNotNull(cache.messageAtGeneration(generation, id.toString(), folderId, selected.databaseId, uid))
                val cached = extractors.create(options).forHtmlDisplayOnly()
                    .extractMessageForView(selected, null, false, owner.withQaObserver { phases.add(it) })
                assertEquals(authoritative.text, cached.text)
                assertSame("The selected cache hit carries the same immutable document", stagedPlain, cached.text)
                assertTrue(checkNotNull(cached.text).contains("&lt;b&gt;plain&lt;/b&gt;"))
                assertTrue("Selected extraction phases: $phases", "cache-hit" in phases)
            }
        } finally {
            store.delete()
            opened.removeInstance(id)
        }
    }
}
