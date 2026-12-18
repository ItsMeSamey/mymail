package app.smallthings.email.legacy.activity

import app.smallthings.email.legacy.storage.messages.createLocalFolder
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
import app.smallthings.email.core.common.mail.html.HtmlSettingsProvider
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.ReaderTestApp
import app.smallthings.email.legacy.UiTestCoreResourceProvider
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.MessageViewInfoExtractorFactory
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor
import app.smallthings.email.legacy.message.html.HtmlProcessorFactory
import kotlinx.coroutines.runBlocking
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isNotNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isNotEqualTo
import org.junit.Test
import org.koin.core.component.inject
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.legacy.mailstore.LocalFolder.ReaderBodyStamp
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.messagelist.LegacyMessageListFragment
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.ui.messageview.PressedReaderDocument
import app.smallthings.email.legacy.ui.messageview.ReaderBodyPoolTest.Home
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.NativeReaderProjection
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.legacy.view.allowsPictures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import org.robolectric.Robolectric
import org.robolectric.util.ReflectionHelpers

/** Real store, extraction, cache and transfer. No injected sanitized String identity or revision proof. */
@Config(application = ReaderTestApp::class, sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PressedStoredAlternativeTest : LegacyUiRobolectricTest() {
    private val smallHtml = "<html><body><p>Authored target</p>" +
        "<img src='https://example.invalid/blocked.png'><!--revision-a--></body></html>"

    private inner class Fixture : AutoCloseable {
        val id = AccountIdFactory.create()
        val accounts: LegacyAccountManager by inject()
        val opened: LocalStoreProvider by inject()
        val storage: MessageStoreManager by inject()
        val messages: SaveMessageDataCreator by inject()
        val attachments: AttachmentInfoExtractor by inject()
        val account = UiFakeLegacyAccount.create(id).copy(isFinishedSetup = true, showPictures = ShowPictures.NEVER)
        init {
            whenever(accounts.findById(id)).thenReturn(account)
            whenever(accounts.tryGetLoadedAccount(id)).thenReturn(account)
        }
        val store = opened.getInstance(id)
        val folderId = store.createLocalFolder("Synthetic pressed alternative", FolderType.REGULAR)
        val folder = store.getFolder(folderId)
        val reference = MessageReference(id, folderId, "pressed")
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val options = HtmlSettings(useDarkMode = false)
        val settings = mock<HtmlSettingsProvider>()
        val processors = mock<HtmlProcessorFactory>()
        val extractors: MessageViewInfoExtractorFactory
        val factory: MessageLoaderHelperFactory
        val controller = Robolectric.buildActivity(Home::class.java).setup().visible()
        val home = controller.get()
        val pool = home.readerBodyPool
        val host = FrameLayout(home)
        val config = mock<WebViewConfigProvider>()
        val row = mock<MessageListItem>()
        val list = LegacyMessageListFragment()
        val destination = MessageViewContainerFragment.newInstance(reference, false)
        val press: PressedReaderDocument
        var prepared: String? = null
        var policy: MessageLoaderHelperFactory.PreparedReaderImagePolicy? = null
        var stamp: ReaderBodyStamp? = null
        var projection: NativeReaderProjection? = null
        val phases = mutableListOf<String>()
        init {
            whenever(accounts.findById(id)).thenReturn(account)
            whenever(accounts.tryGetLoadedAccount(id)).thenReturn(account)
            whenever(settings.create()).thenReturn(options)
            whenever(processors.create(options)).thenReturn(HtmlProcessor(emptySet(), object : HtmlHeadProvider {
                override val headHtml = ""
            }))
            extractors = MessageViewInfoExtractorFactory(attachments, processors, UiTestCoreResourceProvider())
            factory = MessageLoaderHelperFactory(extractors, settings, accounts, opened)
            insert("pressed", smallHtml)
            val initial = checkNotNull(folder.getMessage("pressed"))
            whenever(row.messageReference).thenReturn(reference)
            whenever(row.databaseId).thenReturn(initial.databaseId)
            whenever(row.account).thenReturn(account)
            whenever(config.current()).thenReturn(WebViewConfig(false, false, 100))
            home.setContentView(host)
            controller.windowFocusChanged(true)
            val decor = home.window.decorView
            decor.measure(View.MeasureSpec.makeMeasureSpec(421, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(935, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, 421, 935)
            pool.warm()
            press = PressedReaderDocument(pool, row, generation)
            ReflectionHelpers.setField(list, "pressedRenderer", press)
        }
        fun insert(uid: String, html: String, plain: String = "Plain sibling", htmlHeader: String = "") {
            val encoded = html.replace("=", "=3D")
            val raw = "From: sender@example.invalid\r\nSubject: Synthetic alternative\r\nMIME-Version: 1.0\r\n" +
                "Content-Type: multipart/alternative; boundary=alt\r\n\r\n--alt\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n\r\n$plain\r\n--alt\r\n" +
                "Content-Type: text/html; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n" +
                "$htmlHeader\r\n$encoded\r\n--alt--\r\n"
            val mime = raw.byteInputStream().use { MimeMessage.parseMimeMessage(it, false) }
            storage.getMessageStore(id).saveRemoteMessage(folderId, uid,
                messages.createSaveMessageData(mime, MessageDownloadState.FULL))
        }
        suspend fun prepare() {
            factory.prepareLocalReaderDocument(reference, generation, row.databaseId, includePlainText = true,
                onPressedPlain = { _, _ -> error("Multipart must not expose its plain sibling") },
                onPressedHtml = { _, _ -> error("Multipart must carry its alternative proof") },
                onPressedAlternativeHtml = { html, imagePolicy, proof -> prepared = html; policy = imagePolicy; stamp = proof },
                onImagePolicy = null)
        }
        suspend fun stage(resolve: suspend (NativeReaderProjection) -> Boolean = factory::resolvePressedProjection) {
            press.stageAuthored(host, checkNotNull(prepared), checkNotNull(policy), config, false,
                { projection = it; resolve(it) }, { true },
                PressedReaderDocument.AuthoredBody.AlternativeHtml(checkNotNull(stamp)))
        }
        fun selected(uid: String = "pressed") = checkNotNull(folder.getReaderMessage(uid)).let { message ->
            assertThat(folder.fetchReaderBody(message)).isTrue()
            val owner = checkNotNull(ReaderHtmlCache.shared.messageAtGeneration(generation, id.toString(), folderId,
                message.databaseId, uid))
            extractors.create(options).forReader().forHtmlDisplayOnly()
                .extractMessageForView(message, null, false, owner.withQaObserver { phases.add(it) })
        }
        fun transfer(uid: String = "pressed") = list.transferPressedRenderer(MessageReference(id, folderId, uid), destination)
        fun take(info: MessageViewInfo) = destination.pressedRenderer?.takeSelected(pool, home, info, { true },
            currentAccount = factory::currentPressedAccount)
        fun consume(body: NativeMessageBodyView, info: MessageViewInfo, hit: Boolean) {
            val marks = mutableListOf<String>()
            ReaderOpenQaTrace.observeForQa { _, phase, _, _, _ -> marks.add(phase) }
            ReaderOpenQaTrace.setSelectionForQa("synthetic")
            body.nextSelectedProjectionTrace = ReaderOpenQaTrace.takeSelection()
            body.configure(config.current())
            body.display(checkNotNull(info.text), null, { null }, false) {}
            assertThat("selected-renderer-projection-${if (hit) "hit" else "miss"}" in marks, marks.toString()).isTrue()
            val request = ReflectionHelpers.getField<Any>(body, "message")
            val actual = ReflectionHelpers.callInstanceMethod<String>(request, "layoutSource")
            if (hit) assertThat(actual, "Native request consumes the previously resolved projection").isSameInstanceAs(checkNotNull(projection).compactSource())
            assertThat(actual.contains("Authored target")).isTrue()
            assertThat(actual.contains("Plain sibling")).isFalse()
            assertThat(body.allowsPictures).isFalse()
            pool.release(body)
        }
        override fun close() {
            ReaderOpenQaTrace.observeForQa(null)
            press.close()
            destination.releasePressedRenderer()
            pool.close()
            controller.close()
            store.delete()
            opened.removeInstance(id)
            ReaderHtmlCache.shared.clear()
        }
    }
    @Test fun completedStoredAlternativeTransfersAndConsumesThePreviouslyResolvedProjection() {
        ReaderHtmlCache.shared.clear()
        Fixture().use { f ->
            runBlocking { f.prepare(); f.stage() }
            assertThat(f.press.hasLease).isTrue()
            assertThat(f.host.childCount, "Pure projection adds no early preview/assets").isEqualTo(0)
            val info = f.selected()
            assertThat(info.hasReaderAlternativeProjection()).isTrue()
            assertThat(info.text, "Real extractor/cache must supply identity").isSameInstanceAs(f.prepared)
            assertThat("cache-hit" in f.phases, f.phases.toString()).isTrue()
            f.transfer()
            f.consume(checkNotNull(f.take(info)), info, hit = true)
            assertThat(checkNotNull(f.folder.getMessage("pressed")).isSet(Flag.SEEN)).isFalse()
        }
    }
    @Test fun unpressedStoredAlternativeUsesNormalProjection() {
        ReaderHtmlCache.shared.clear()
        Fixture().use { f ->
            val info = f.selected()
            assertThat(info.hasReaderAlternativeProjection()).isTrue()
            f.transfer()
            assertThat(f.take(info)).isNull()
            f.consume(f.pool.acquire(f.home), info, hit = false)
        }
    }
    @Test fun earlyClickRetiresLateProjectionInsteadOfPublishingAStaleLease() {
        ReaderHtmlCache.shared.clear()
        Fixture().use { f -> runBlocking {
            f.prepare()
            val entered = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                f.stage { projection -> entered.complete(Unit); resume.await(); f.factory.resolvePressedProjection(projection) }
            }
            entered.await()
            f.transfer()
            assertThat(f.press.hasLease).isFalse()
            resume.complete(Unit)
            pending.await()
            assertThat(f.press.hasLease).isFalse()
            assertThat(f.pool.pressedDocument).isNull()
            assertThat(f.take(f.selected())).isNull()
            assertThat(f.host.childCount).isEqualTo(0)
        } }
    }
    @Test fun shortDwellRecordsCompletionAndUsesOnlyAnAlreadyCompletedLease() {
        ReaderHtmlCache.shared.clear()
        Fixture().use { f -> runBlocking {
            val start = System.nanoTime()
            val pending = async { f.prepare(); if (f.prepared != null) f.stage() }
            delay(80)
            val readyAtClick = f.press.hasLease
            f.transfer()
            val clickNanos = System.nanoTime() - start
            pending.await()
            val info = f.selected()
            val adopted = f.take(info)
            assertThat(adopted != null).isEqualTo(readyAtClick)
            println("pressed-alternative dwellNanos=$clickNanos completedAtClick=$readyAtClick")
            f.consume(adopted ?: f.pool.acquire(f.home), info, hit = readyAtClick)
        } }
    }
    @Test fun cancellationAndDifferentRowCannotAdoptThePreparedAlternative() {
        ReaderHtmlCache.shared.clear()
        Fixture().use { f ->
            runBlocking { f.prepare(); f.stage() }
            f.list.retirePressedRenderer()
            f.insert("different", smallHtml)
            f.transfer("different")
            assertThat(f.take(f.selected("different"))).isNull()
            assertThat(f.press.hasLease).isFalse()
            assertThat(f.pool.pressedDocument).isNull()
            assertThat(f.host.childCount).isEqualTo(0)
        }
    }
    @Test fun sameRootPlainRevisionWithUnchangedHtmlIdentityRejectsTheOldLease() {
        ReaderHtmlCache.shared.clear()
        Fixture().use { f ->
            runBlocking { f.prepare(); f.stage() }
            val before = f.selected()
            val root = (before.message as LocalMessage).messagePartId
            f.store.database.execute(false) { db ->
                // Only this synthetic leaf; normal trigger changes revision without replacing root/id.
                db.execSQL("UPDATE message_parts SET data = CAST(replace(CAST(data AS TEXT), 'Plain sibling', 'Plain changed') AS BLOB) " +
                    "WHERE root = ? AND mime_type = 'text/plain'", arrayOf<Any>(root))
                null
            }
            val after = f.selected()
            val message = after.message as LocalMessage
            assertThat(message.messagePartId).isEqualTo(root)
            assertThat(message.readerBodyStamp).isNotNull()
            assertThat(message.readerBodyStamp).isNotEqualTo(f.stamp)
            assertThat(after.hasReaderAlternativeProjection()).isTrue()
            assertThat(after.text, "Only the plain sibling changed; actual HTML cache identity survives").isSameInstanceAs(f.prepared)
            f.transfer()
            assertThat(f.take(after)).isNull()
        }
    }
    @Test fun changedImagePolicyRejectsTheLease() {
        ReaderHtmlCache.shared.clear()
        Fixture().use { f ->
            runBlocking { f.prepare(); f.stage() }
            val info = f.selected()
            whenever(f.accounts.tryGetLoadedAccount(f.id)).thenReturn(f.account.copy(showPictures = ShowPictures.ALWAYS))
            f.transfer()
            assertThat(f.take(info)).isNull()
            assertThat(f.host.childCount).isEqualTo(0)
        }
    }
    @Test fun authoritativeProtectedAlternativeCannotAdoptTheLease() {
        ReaderHtmlCache.shared.clear()
        Fixture().use { f ->
            f.insert("pressed", smallHtml, htmlHeader = "Sensitivity: private\r\n")
            // Re-read the saved row; normal replacement may change its database/root identity.
            val row = checkNotNull(f.folder.getMessage("pressed"))
            whenever(f.row.databaseId).thenReturn(row.databaseId)
            runBlocking { f.prepare(); f.stage() }
            val info = f.selected()
            assertThat(info.hasReaderAlternativeProjection()).isFalse()
            f.transfer()
            assertThat(f.take(info)).isNull()
        }
    }
    @Test fun normallySavedLargeAlternativeRemainsFileBackedAndCannotUseTheTouchLease() {
        ReaderHtmlCache.shared.clear()
        Fixture().use { f ->
            val html = checkNotNull(javaClass.getResource("/reader/pressed-alternative.html")).readText()
            assertThat(html.toByteArray().size).isEqualTo(27669)
            f.insert("large", html, plain = "p".repeat(2413))
            val selected = f.selected("large")
            val rich = (selected.message.body as app.smallthings.email.legacy.mail.Multipart).getBodyPart(1)
            assertThat(rich.body is app.smallthings.email.legacy.mailstore.FileBackedBody).isTrue()
            assertThat(checkNotNull(selected.text).length < 16384).isTrue()
            assertThat(f.folder.getSmallCachedSwipeBody("large")).isNull()
            var offered = false
            runBlocking {
                f.factory.prepareLocalReaderDocument(MessageReference(f.id, f.folderId, "large"), f.generation,
                    includePlainText = true, onPressedAlternativeHtml = { _, _, _ -> offered = true }, onImagePolicy = null)
            }
            assertThat(offered).isFalse()
        }
    }
}
