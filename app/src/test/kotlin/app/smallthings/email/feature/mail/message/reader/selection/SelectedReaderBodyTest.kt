package app.smallthings.email.legacy.activity

import app.smallthings.email.legacy.storage.messages.createLocalFolder
import androidx.fragment.app.FragmentActivity
import androidx.loader.app.LoaderManager
import app.smallthings.email.compat.html.cleaner.HtmlHeadPrefixProvider
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ui.messageview.SelectedReaderTheme
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.UiTestCoreResourceProvider
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor
import app.smallthings.email.legacy.message.html.HtmlProcessorFactory
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import org.junit.Test
import org.koin.core.component.inject
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.SQLiteMode

@Config(application = ReaderTestApp::class, sdk = [28])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SelectedReaderBodyTest : LegacyUiRobolectricTest() {
    @Test fun scopedCompletedReadSeedsTheNormalSelectedLoaderAfterItsHeader() {
        // A completed initial read bypasses the network controller; constructing the normal Loader still needs its binding.
        loadKoinModules(module { single<MessagingController> { mock() } })
        val id = AccountIdFactory.create()
        val account = UiFakeLegacyAccount.create(id).copy(isFinishedSetup = true)
        val accounts: LegacyAccountManager by inject()
        whenever(accounts.tryGetLoadedAccount(id)).thenReturn(account)
        whenever(accounts.findById(id)).thenReturn(account)
        val stores: LocalStoreProvider by inject()
        val storage: MessageStoreManager by inject()
        val data: SaveMessageDataCreator by inject()
        val attachments: AttachmentInfoExtractor by inject()
        val settings = HtmlSettings(useDarkMode = false)
        val factories = mock<HtmlProcessorFactory>()
        fun processor(head: String) = HtmlProcessor(emptySet(), object : HtmlHeadPrefixProvider {
            override val headHtml = head
            override val headPrefixHtml = MessageHtmlThemeSlot.HEAD_PREFIX_HTML
        })
        whenever(factories.create(settings)).thenReturn(processor("<meta charset=utf-8>"))
        val extractors = MessageViewInfoExtractorFactory(attachments, factories, UiTestCoreResourceProvider())
        val factory = MessageLoaderHelperFactory(extractors, mock { on { create() }.thenReturn(settings) }, accounts, stores)
        val store = stores.getInstance(id)
        val worker = Executors.newSingleThreadExecutor()
        val cache = ReaderHtmlCache.shared
        cache.clear()
        try {
            val folderId = store.createLocalFolder("Fixture", FolderType.REGULAR)
            val reference = MessageReference(id, folderId, "1")
            val folder = store.getFolder(folderId).also { it.open() }
            val raw = "From: Local <sender@example.invalid>\r\nSubject: Offline receipt\r\nMIME-Version: 1.0\r\n" +
                "Content-Type: text/html; charset=utf-8\r\nContent-Transfer-Encoding: 8bit\r\n\r\n" +
                "<table><tr><td>Deployment is ready</td></tr></table>"
            val parsed = MimeMessage.parseMimeMessage(raw.byteInputStream(), false)
            storage.getMessageStore(id).saveRemoteMessage(folderId, "1", data.createSaveMessageData(parsed, MessageDownloadState.FULL))
            val phases = java.util.concurrent.CopyOnWriteArrayList<String>()
            ReaderOpenQaTrace.observeForQa { _, stage, _, _, _ -> phases += stage }
            ReaderOpenQaTrace.setSelectionForQa(this)
            val trace = ReaderOpenQaTrace.takeSelection()
            fun issue() = factory.selectedReaderRead(reference, cache.currentGeneration(), SelectedReaderPreparation(), trace) {
                checkNotNull(folder.getReaderMessage("1")).also { check(folder.fetchReaderBody(it)) }
            }.also { read -> worker.submit(read).get(5, TimeUnit.SECONDS) }

            val read = issue()
            val message = read.get()
            assertThat(message.readerBodyStamp).isNotNull()
            Robolectric.buildActivity(FragmentActivity::class.java).setup().use { owner ->
                val host = owner.get()
                val window = checkNotNull(host.window.decorView.windowToken)
                val captured = checkNotNull(read.selectedBody?.authoredInfoForProjection())
                fun theme() = SelectedReaderTheme(reference, cache.currentGeneration(), trace).apply {
                    capture(host, window, original = false)
                }
                val selection = checkNotNull(read.selectedBody)
                assertThat(selection.deliveredToPage(captured)).isFalse()
                val candidateTheme = theme()
                worker.submit { candidateTheme.prepare(captured) }.get(5, TimeUnit.SECONDS)
                val staleWindow = theme()
                worker.submit { staleWindow.prepare(captured) }.get(5, TimeUnit.SECONDS)
                assertThat(staleWindow.take(captured, android.os.Binder())).isNull()
                val cancelled = theme()
                cancelled.close()
                cancelled.prepare(captured)
                assertThat(cancelled.take(captured, window)).isNull()
                val callbacks = mock<MessageLoaderHelper.MessageLoaderCallbacks>()
                val loader = factory.createForMessageView(host, LoaderManager.getInstance(host), host.supportFragmentManager, callbacks)
                loader.setIncludePlainText(false)
                loader.startSelectedReader(reference, account, read, trace)
                val result = argumentCaptor<MessageViewInfo>()
                inOrder(callbacks) {
                    verify(callbacks).onMessageDataLoadFinished(message)
                    verify(callbacks).onMessageViewInfoLoadFinished(result.capture())
                }
                assertThat(selection.deliveredToPage(result.firstValue)).isTrue()
                assertThat(selection.deliveredToPage(mock())).isFalse()
                assertThat(selection.authoredInfoForProjection()).isSameInstanceAs(result.firstValue)
                val projection = checkNotNull(candidateTheme.take(result.firstValue, window))
                assertThat(projection.source).isSameInstanceAs(result.firstValue.text)
                assertThat(projection.compactSource().contains("Deployment is ready")).isTrue()
                assertThat(candidateTheme.take(result.firstValue, window)).isNull()
                assertThat(result.firstValue.message).isSameInstanceAs(message)
                assertThat(result.firstValue.text.contains("Deployment is ready")).isTrue()
                assertThat(result.firstValue.text.contains("<table")).isTrue()
                assertThat("selected-decode-prepared" in phases).isTrue()
                assertThat("selected-decode-hit" in phases).isTrue()
                assertThat("extract-worker-start" in phases).isFalse()
                loader.onDestroy()
            }
            fun ready() = issue().let { issued -> checkNotNull(issued.selectedBody) to issued.get() }
            val requestedPlain = ready()
            assertThat(requestedPlain.first.take(requestedPlain.second, account, extractors.create(settings), true)).isNull()
            assertThat(requestedPlain.first.take(requestedPlain.second, account, extractors.create(settings), false)).isNull()
            val otherMessage = ready()
            assertThat(otherMessage.first.take(message, account, extractors.create(settings), false)).isNull()
            val accountChange = ready()
            assertThat(accountChange.first.take(accountChange.second, account.copy(openPgpProvider = "synthetic"), extractors.create(settings), false)).isNull()
            val changedSettings = ready()
            whenever(factories.create(settings)).thenReturn(processor("<meta name=fixture content=changed>"))
            assertThat(changedSettings.first.take(changedSettings.second, account, extractors.create(settings), false)).isNull()
            fun rejectPart(uid: String, part: String, state: MessageDownloadState) {
                val other = MessageReference(id, folderId, uid)
                val mime = MimeMessage.parseMimeMessage(("From: Fixture <sender@example.invalid>\r\n" +
                    "Subject: Offline fixture\r\nMIME-Version: 1.0\r\n" + part).byteInputStream(), false)
                storage.getMessageStore(id).saveRemoteMessage(folderId, uid, data.createSaveMessageData(mime, state))
                val before = phases.count { it == "selected-decode-prepared" }
                val ticket = factory.selectedReaderRead(other, cache.currentGeneration(), SelectedReaderPreparation(), trace) {
                    checkNotNull(folder.getReaderMessage(uid)).also { check(folder.fetchReaderBody(it)) }
                }
                worker.submit(ticket).get(5, TimeUnit.SECONDS)
                assertThat(phases.count { it == "selected-decode-prepared" } == before).isTrue()
                assertThat(checkNotNull(ticket.selectedBody).take(ticket.get(), account, extractors.create(settings), false)).isNull()
            }
            val plainHeader = "Content-Type: text/plain; charset=utf-8\r\n\r\n"
            rejectPart("2", plainHeader + "Only partial", MessageDownloadState.PARTIAL)
            rejectPart("3", plainHeader + "x".repeat(16_385), MessageDownloadState.FULL)
            rejectPart("4", plainHeader + "-----BEGIN PGP MESSAGE-----\r\n\r\nZm9v\r\n-----END PGP MESSAGE-----",
                MessageDownloadState.FULL)
            rejectPart("5", "Content-Type: multipart/mixed; boundary=pair\r\n\r\n" +
                "--pair\r\n" + plainHeader + "Body\r\n--pair\r\nContent-Type: application/octet-stream\r\n" +
                "Content-Disposition: attachment; filename=fixture.bin\r\n\r\nabc\r\n--pair--", MessageDownloadState.FULL)
            val retired = ready()
            cache.clear()
            assertThat(retired.first.take(retired.second, account, extractors.create(settings), false)).isNull()
        } finally {
            ReaderOpenQaTrace.observeForQa(null)
            worker.shutdownNow()
            cache.clear()
            store.delete()
            stores.removeInstance(id)
        }
    }
}
