package app.smallthings.email.legacy.view

import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.PreparedReaderImagePolicy
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.ui.messageview.PressedReaderDocument
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import org.mockito.kotlin.whenever
import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.legacy.ui.messageview.ReaderBodyPool
import app.smallthings.email.legacy.ui.messageview.ReaderBodyPoolTest.Home
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.mock
import org.robolectric.Robolectric

@org.robolectric.annotation.Config(sdk = [35], shadows = [ManualBodyWorker::class])
class PressedPlainNavigationTest : RobolectricTest() {
    private val html = "<html><body><pre>First local message</pre></body></html>"
    private val config = WebViewConfig(false, false, 100)

    private fun withPool(run: (Home, ReaderBodyPool, FrameLayout) -> Unit) {
        Robolectric.buildActivity(Home::class.java).setup().visible().use { controller ->
            val home = controller.get()
            val slot = FrameLayout(home)
            home.setContentView(slot)
            controller.windowFocusChanged(true)
            home.readerBodyPool.use { run(home, it, slot) }
        }
    }

    private fun layout(slot: FrameLayout, width: Int) {
        slot.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        slot.layout(0, 0, width, 480)
    }

    @Test
    fun cancellationAndTrimRetireTheSingleStagedViewAndRejectLatePublication() {
        for (trim in listOf(false, true)) withPool { _, pool, slot ->
            val row = mock<MessageListItem>()
            val reference = MessageReference(AccountIdFactory.create(), 5L, "pressed")
            whenever(row.messageReference).thenReturn(reference)
            whenever(row.databaseId).thenReturn(21)
            val generation = ReaderHtmlCache.shared.currentGeneration()
            val source = PreparedReaderImagePolicy(reference, 21, 22, generation,
                HtmlSettings(useDarkMode = false), ShowPictures.NEVER, false)
            val configProvider = mock<WebViewConfigProvider>()
            whenever(configProvider.current()).thenReturn(config)
            pool.warm()
            val press = PressedReaderDocument(pool, row, generation)
            try {
                press.stage(slot, 320, 480, html, source, configProvider)
                val hidden = slot.getChildAt(0) as NativeMessageBodyView
                assertEquals(View.INVISIBLE, hidden.visibility)
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, hidden.importantForAccessibility)
                assertFalse(hidden.allowsPictures)
                assertFalse(pool.hasReady)
                val old = checkNotNull(hidden.submission())
                assertNull(org.robolectric.util.ReflectionHelpers.getField<Any?>(hidden, "imageResolver"))
                assertEquals(0, hidden.childCount)
                if (trim) pool.trim() else press.close()
                assertEquals(0, slot.childCount)
                assertFalse(press.hasLease)
                assertNull(pool.pressedDocument)
                old.finish()
                assertNull(hidden.committedPreview)
                press.stage(slot, 320, 480, html, source, configProvider)
                assertEquals(0, slot.childCount)
            } finally {
                press.close()
            }
        }
    }

    @Test
    fun wrongRowUnselectedPageAndForeignContextCannotClaimTheLease() = withPool { home, pool, slot ->
        val staged = stagePlain(pool, slot)
        staged.press.use { press ->
            val (account, message, original, _) = staged
            val info = selectedInfo(message, html)
            fun take(active: Boolean = true, context: android.content.Context = home) =
                press.takeSelected(pool, context, info, { active })
            assertNull(take(active = false))
            assertNull(take(context = home.applicationContext))
            whenever(message.uid).thenReturn("different")
            assertNull(take())
            whenever(message.uid).thenReturn("pressed")
            assertSame("A quick selection reclaims this unfinished renderer", original, take())
            assertEquals(0, slot.childCount)
            assertFalse(press.hasLease)
            assertNull(pool.pressedDocument)
            assertNull(take())
            pool.release(original)
        }
    }

    @Test
    fun committedSmallPlainRowReusesItsProjectionOnlyForTheSameAuthoritativeSource() = withPool { home, pool, slot ->
        val id = AccountIdFactory.create()
        val cache = ReaderHtmlCache.shared
        cache.clear()
        val owner = checkNotNull(cache.messageAtGeneration(cache.currentGeneration(), id.toString(), 5, 21, "pressed"))
        val head = object : app.smallthings.email.compat.html.cleaner.HtmlHeadPrefixProvider {
            override val headHtml = "<meta charset=utf-8>"
            override val headPrefixHtml = app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot.HEAD_PREFIX_HTML
        }
        val processor = app.smallthings.email.compat.html.cleaner.HtmlProcessor(emptySet(), head)
        val prepared = checkNotNull(processor.prepareReaderDocumentForDisplay(html, true, owner) { true })
        val authoritative = processor.processForDisplay(String(html.toCharArray()), true, owner)
        assertSame(prepared, authoritative)

        fun projection(view: NativeMessageBodyView): NativeReaderProjection =
            org.robolectric.util.ReflectionHelpers.getField(view, "readerProjection")
        val staged = stagePlain(pool, slot, prepared, id)
        staged.press.use { press ->
            whenever(staged.message.isSet(app.smallthings.email.core.common.mail.Flag.X_DOWNLOADED_FULL)).thenReturn(true)
            val preview = checkNotNull(staged.renderer.submission())
            preview.finish()
            assertNotNull(staged.renderer.committedPreview)
            val preparedProjection = projection(staged.renderer)
            assertEquals(0, staged.renderer.childCount)
            val body = checkNotNull(press.takeSelected(pool, home, selectedInfo(staged.message, authoritative), { true }))
            assertSame(staged.renderer, body)
            assertFalse(body.hasPreview)
            slot.addView(body, FrameLayout.LayoutParams(320, 480))
            layout(slot, 320)
            var renders = 0
            fun display(source: String) {
                body.configure(config)
                body.displayExtended(source, config, null, { null }, false, { true }, { fail("Unexpected defer") }) {
                    assertNull(it)
                    renders++
                }
                checkNotNull(body.submission()).finish()
            }
            display(authoritative)
            assertEquals(1, renders)
            assertSame(preparedProjection, projection(body))
            assertTrue(body.getChildAt(0) is android.webkit.WebView)
            body.retireForSelected()
            display(String(authoritative.toCharArray()))
            assertEquals(2, renders)
            assertNotSame(preparedProjection, projection(body))
            slot.removeView(body)
            pool.release(body)
        }
    }

    private fun selectedInfo(message: LocalMessage, html: String) = MessageViewInfo(
        message, false, message, null, false, html, null, emptyList(), null, null, null, emptyList(), null,
    )

    private data class StagedRow(
        val account: LegacyAccount,
        val message: LocalMessage,
        val renderer: NativeMessageBodyView,
        val press: PressedReaderDocument,
    )

    private fun stagePlain(pool: ReaderBodyPool, slot: FrameLayout, html: String = this.html,
        id: app.smallthings.email.feature.account.AccountId = AccountIdFactory.create()): StagedRow {
        val account = mock<LegacyAccount>()
        val reference = MessageReference(id, 5L, "pressed")
        val row = mock<MessageListItem>()
        whenever(row.messageReference).thenReturn(reference)
        whenever(row.databaseId).thenReturn(21)
        whenever(row.account).thenReturn(account)
        val generation = ReaderHtmlCache.shared.currentGeneration()
        val source = PreparedReaderImagePolicy(reference, 21, 22, generation,
            HtmlSettings(useDarkMode = false), ShowPictures.NEVER, false)
        val configProvider = mock<WebViewConfigProvider>()
        whenever(configProvider.current()).thenReturn(config)
        val message = mock<LocalMessage>()
        val folder = mock<LocalFolder>()
        whenever(folder.databaseId).thenReturn(5)
        whenever(message.folder).thenReturn(folder)
        whenever(message.accountId).thenReturn(id)
        whenever(message.uid).thenReturn("pressed")
        whenever(message.isMimeType("text/plain")).thenReturn(true)
        whenever(message.databaseId).thenReturn(21)
        whenever(message.messagePartId).thenReturn(22)
        pool.warm()
        val press = PressedReaderDocument(pool, row, generation)
        press.stage(slot, 320, 480, html, source, configProvider)
        layout(slot, 320)
        return StagedRow(account, message, slot.getChildAt(0) as NativeMessageBodyView, press)
    }
}
