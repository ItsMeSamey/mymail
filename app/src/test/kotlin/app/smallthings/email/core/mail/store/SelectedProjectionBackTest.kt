package app.smallthings.email.legacy.mailstore

import app.smallthings.email.compat.legacy.message.extractors.PreviewResult.PreviewType
import android.database.MatrixCursor
import android.os.Bundle
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.core.view.descendants
import android.webkit.WebView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import app.smallthings.email.android.R
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.TestCoreResourceProvider
import app.smallthings.email.legacy.mail.internet.MimeMessage
import app.smallthings.email.legacy.message.extractors.AttachmentInfoExtractor
import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.legacy.ui.messageview.MessageContainerView
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.NativeReaderProjection
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.legacy.view.WebViewConfigProvider
import org.jsoup.Jsoup
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class SelectedProjectionBackTest : LegacyMailRobolectricTest() {
    class Host : FragmentActivity() {
        lateinit var display: DisplayHtml
        lateinit var nextMessage: () -> MessageViewInfo
        var rootId = 0
    }
    class Inbox : Fragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
            val host = requireActivity() as Host
            return Button(host).apply {
                text = "Deployment check digest"
                setOnClickListener {
                    parentFragmentManager.beginTransaction().replace(host.rootId, Selected())
                        .addToBackStack("message").commit()
                }
            }
        }
    }
    class Selected : Fragment() {
        lateinit var pane: MessageContainerView
        lateinit var source: String
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
            val host = requireActivity() as Host
            val scroller = ScrollView(host)
            pane = inflater.inflate(R.layout.message_container, scroller, false) as MessageContainerView
            scroller.addView(pane)
            val config = mock<WebViewConfigProvider>()
            whenever(config.createForMessageView()).thenReturn(WebViewConfig(false, true, 100))
            ReflectionHelpers.setField(pane, "webViewConfigProvider\$delegate", lazyOf(config))
            ReflectionHelpers.setField(pane, "displayHtml\$delegate", lazyOf(host.display))
            pane.mountRenderer()
            pane.selectedForPresentation = { isResumed && isVisible }
            return scroller
        }
        override fun onViewCreated(view: View, state: Bundle?) {
            val host = requireActivity() as Host
            val info = host.nextMessage()
            source = requireNotNull(info.text)
            pane.displayMessageViewContainer(info, false, { false }, false, null, mock())
        }
        override fun onResume() {
            super.onResume()
            pane.resumeExtendedDocument()
            pane.resumeFrame()
        }
        override fun onDestroyView() {
            pane.release()
            super.onDestroyView()
        }
    }
    @Test fun backAndReopenUsesTheSameCompleteProjectionAndTypedFallback() {
        val cache = ReaderHtmlCache.shared
        cache.clear()
        val account = AccountIdFactory.create()
        val reference = MessageReference(account, 12L, "synthetic-digest-250")
        // The genuine row-span rejects compact layout before the Android-only native CSS call.
        val source = buildString {
            append("<html><head></head><body bgcolor='#ffffff'><h1>Deployment checks</h1><table>")
            append("<tr><td rowspan='2'>Build</td><td>First run</td></tr><tr><td>Second run</td></tr>")
            for (row in 1..250) {
                append("<tr><td>Deployment check $row</td><td><a href='https://example.invalid/check-$row'>Passed</a></td></tr>")
            }
            append("</table></body></html>")
        }
        val display = DisplayHtml(HtmlSettings(useDarkMode = false), object : CssClassNameProvider {
            override val defaultNamespaceClassName = "mail"
            override val rootClassName = "mail-root"
            override val mainContentClassName = "mail-main"
            override val plainTextMessagePreClassName = "mail-plain"
            override val signatureClassName = "mail-signature"
        }, emptyList())
        val extractor = MessageViewInfoExtractor(DI.get(AttachmentInfoExtractor::class.java),
            HtmlProcessor(setOf("mail"), display), TestCoreResourceProvider()).forReader()
        val folder = mock<LocalFolder>()
        whenever(folder.accountId).thenReturn(account)
        whenever(folder.databaseId).thenReturn(reference.folderId)
        val create = {
            val local = LocalMessage(mock(), reference.uid, folder, mock(), mock())
            // Exercise the same allocation and row metadata used by LocalFolder's database read.
            val columns = LocalStore.GET_MESSAGES_COLS.trim().split(", ").toTypedArray()
            MatrixCursor(columns).use { cursor ->
                val fields = arrayOfNulls<Any>(columns.size)
                fields[LocalStore.MSG_INDEX_UID] = reference.uid
                fields[LocalStore.MSG_INDEX_ID] = 52L
                fields[LocalStore.MSG_INDEX_FLAGS] = Flag.X_DOWNLOADED_FULL.name
                fields[LocalStore.MSG_INDEX_FOLDER_ID] = reference.folderId
                fields[LocalStore.MSG_INDEX_MESSAGE_PART_ID] = 54L
                fields[LocalStore.MSG_INDEX_MIME_TYPE] = "text/html"
                fields[LocalStore.MSG_INDEX_PREVIEW_TYPE] = PreviewType.NONE.databaseValue
                cursor.addRow(fields)
                check(cursor.moveToFirst())
                local.populateFromGetMessageCursor(cursor)
            }
            val wire = "MIME-Version: 1.0\r\nContent-Type: text/html; charset=utf-8\r\n\r\n" + source
            val parsed = MimeMessage.parseMimeMessage(wire.byteInputStream(), false)
            val owner = requireNotNull(cache.messageAtGeneration(cache.currentGeneration(), account.toString(), 12L, 52L, reference.uid))
            val info = extractor.extractMessageForView(parsed, null, false, owner)
            MessageViewInfo(local, false, info.rootPart, "Deployment check digest", false, info.text,
                info.textPlainFormatted, info.attachments, null, info.attachmentResolver, null, info.extraAttachments, null)
        }
        try {
            Robolectric.buildActivity(Host::class.java).setup().use { activity ->
                val host = activity.get()
                host.display = display
                host.nextMessage = create
                val root = FrameLayout(host).apply { id = View.generateViewId() }
                host.rootId = root.id
                host.setContentView(root, ViewGroup.LayoutParams(360, 600))
                val fm = host.supportFragmentManager
                fm.beginTransaction().replace(root.id, Inbox()).commitNow()
                activity.visible().windowFocusChanged(true)
                fun pump() {
                    shadowOf(Looper.getMainLooper()).idle()
                    fun exact(value: Int) = View.MeasureSpec.makeMeasureSpec(value, View.MeasureSpec.EXACTLY)
                    root.measure(exact(360), exact(600))
                    root.layout(0, 0, 360, 600)
                    root.viewTreeObserver.dispatchOnPreDraw()
                }
                fun open(): Pair<Selected, String> {
                    val inbox = fm.findFragmentById(root.id) as Inbox
                    check((inbox.requireView() as Button).performClick())
                    fm.executePendingTransactions()
                    val active = fm.findFragmentById(root.id) as Selected
                    val until = System.nanoTime() + 25_000_000_000L
                    while (ReflectionHelpers.getField<Long?>(active.pane, "nativeDocumentGeneration") == null && System.nanoTime() < until) {
                        pump()
                        val web = active.pane.descendants.filterIsInstance<WebView>().singleOrNull()
                        if (web != null) shadowOf(web).lastLoadDataWithBaseURL?.let { loaded ->
                            val document = Jsoup.parse(requireNotNull(loaded.data))
                            val links = document.select("a[href]")
                            assertThat(document.selectFirst("h1")?.text()).isEqualTo("Deployment checks")
                            assertThat(links.size).isEqualTo(250)
                            assertThat(links.last()?.attr("href")).isEqualTo("https://example.invalid/check-250")
                            web.webViewClient.onPageCommitVisible(web, loaded.baseUrl)
                        }
                        Thread.sleep(5)
                    }
                    check(ReflectionHelpers.getField<Long?>(active.pane, "nativeDocumentGeneration") != null) { "Real selected renderer did not commit" }
                    active.pane.resumeFrame()
                    val body = active.pane.findViewById<NativeMessageBodyView>(R.id.message_content)
                    val projection = ReflectionHelpers.getField<NativeReaderProjection>(body, "readerProjection")
                    val html = projection.layoutSource()
                    check(active.source.length > 16_384 && !active.pane.readableOnly)
                    val rejection = runCatching { projection.compactSource() }.exceptionOrNull()
                    assertThat(rejection is org.smallthingz.blitz.UnsupportedDocumentException).isTrue()
                    assertThat(rejection?.message).isEqualTo("Table cell spans multiple rows")
                    return active to html
                }
                fun back() {
                    val previous = fm.findFragmentById(root.id) as Selected
                    host.onBackPressedDispatcher.onBackPressed()
                    fm.executePendingTransactions()
                    pump()
                    assertThat(previous.view).isNull()
                    assertThat(fm.findFragmentById(root.id) is Inbox).isTrue()
                }
                val (first, initial) = open()
                back()
                val (again, repeated) = open()
                assertThat(first === again).isFalse()
                assertThat(again.source, name = "Both independent MIME extractions must return the authentic sanitizer entry").isSameInstanceAs(first.source)
                assertThat(repeated).isEqualTo(initial)
                assertThat(initial === repeated, name = "The new owner recomputed the completed projection").isTrue()
            }
        } finally { cache.clear() }
    }

}
