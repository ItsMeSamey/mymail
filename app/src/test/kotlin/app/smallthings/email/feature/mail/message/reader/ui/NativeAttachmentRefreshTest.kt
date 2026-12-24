package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.html.cleaner.ReaderEmptyBody
import android.content.res.Configuration
import android.net.Uri
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.android.R as ThemeR
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.feature.mail.message.reader.api.domain.ReplyAction
import app.smallthings.email.feature.mail.message.reader.api.ui.MessageReaderViewContract
import app.smallthings.email.feature.mail.message.reader.api.ui.attachment.AttachmentUiItem
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.Part
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.DefaultAttachmentViewInfoMapper
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.message.html.DisplayHtml
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.submission
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import app.smallthings.email.legacy.view.ToolableViewAnimator
import com.bumptech.glide.request.target.DrawableImageViewTarget
import java.io.ByteArrayInputStream
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.same
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.xmlpull.v1.XmlPullParser
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import kotlin.math.roundToInt
import org.smallthingz.ui.NativeWindowBackdrop
import org.robolectric.util.ReflectionHelpers.ClassParameter
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.RaisedIconAction
import org.smallthingz.ui.SettingsActionRow
import app.smallthings.email.android.R as MessageReaderR

/** Real Container/native cards; unrelated HTML/text widgets are inert, with no account or network. */
@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NativeAttachmentRefreshTest : RobolectricTest() {
    private lateinit var controller: ActivityController<AppCompatActivity>
    private lateinit var activity: AppCompatActivity
    private lateinit var container: MessageContainerView
    private lateinit var host: LinearLayout
    private lateinit var callback: AttachmentViewCallback
    private lateinit var model: RecordingAttachmentModel
    private class SavedFrameClock(val paused: Boolean, val delay: Duration)
    private var savedFrameClock: SavedFrameClock? = null

    private fun usePacedFrameClock() {
        if (savedFrameClock != null) return
        savedFrameClock = SavedFrameClock(ShadowChoreographer.isPaused(), ShadowChoreographer.getFrameDelay())
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    private val mapper = DefaultAttachmentViewInfoMapper { "$it bytes" }
    private val readerDisplayHtml = DisplayHtml(
        HtmlSettings(useDarkMode = false),
        object : CssClassNameProvider {
            override val defaultNamespaceClassName = "app"
            override val rootClassName = "app-root"
            override val mainContentClassName = "app-main"
            override val plainTextMessagePreClassName = "app-plain"
            override val signatureClassName = "app-signature"
        },
        emptyList(),
    )

    private fun bodyContainer() = MessageContainerView(activity, null).also { body ->
        val provider = mock<WebViewConfigProvider>()
        whenever(provider.current()).thenReturn(WebViewConfig(false, true, 100))
        ReflectionHelpers.setField(body, "webViewConfigProvider\$delegate", lazyOf(provider))
    }

    @Before
    fun setUp() {
        Log.logger = TestLogger()
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        activity = controller.get()
        activity.setTheme(R.style.Theme_Legacy_Test)
        controller.create().start().resume()
        container = bodyContainer()
        host = LinearLayout(activity)
        container.addView(host)
        ReflectionHelpers.setField(container, "attachmentsContainer", host)
        ReflectionHelpers.setField(container, "nativeBody", mock<NativeMessageBodyView>())
        callback = mock()
        ReflectionHelpers.setField(container, "attachmentCallback", callback)
        model = RecordingAttachmentModel()
        activity.setContentView(container)
        controller.visible().windowFocusChanged(true)
    }

    @After
    fun tearDown() {
        try {
            reset()
            if (!activity.isDestroyed) controller.pause().stop().destroy()
        } finally {
            savedFrameClock?.let { saved ->
                ShadowChoreographer.setFrameDelay(saved.delay)
                ShadowChoreographer.setPaused(saved.paused)
            }
            savedFrameClock = null
        }
    }

    @Test
    fun selectedNewsletterAppliesFitPreferenceOnInitialBindAndRefresh() {
        val body = NativeMessageBodyView(activity)
        ReflectionHelpers.setField(container, "nativeBody", body)
        var fit = false
        val config = mock<WebViewConfigProvider>()
        whenever(config.current()).thenAnswer { WebViewConfig(false, fit, 100) }
        ReflectionHelpers.setField(container, "webViewConfigProvider\$delegate", lazyOf(config))
        val html = "<table width='900'><tr><td>Wide newsletter</td></tr></table>"
        val message = MessageViewInfo(mock(), false, null, null, false, html, null,
            emptyList(), null, null, null, emptyList(), null)

        container.displayMessageViewContainer(message, false, { false }, false, callback, model)
        assertEquals(html, body.submission()?.html)
        assertFalse(ReflectionHelpers.getField<WebViewConfig>(body, "configured").autoFitWidth)

        fit = true
        container.dispatchConfigurationChanged(Configuration(activity.resources.configuration))
        assertEquals(html, body.submission()?.html)
        assertTrue(ReflectionHelpers.getField<WebViewConfig>(body, "configured").autoFitWidth)
    }

    @Test
    fun unsignedSectionIsAbsentForPlainBodyBeforeAndAfterConfigurationRefresh() {
        checkUnsignedBody(extra = null, hideDivider = false)
    }

    @Test
    fun unsignedTextAndWarningArePublishedDuringBindAndRecoloredOnRefresh() {
        checkUnsignedBody(extra = "Unsigned footer", hideDivider = false)
    }

    @Test
    fun signOnlyPreferenceHidesTheDividerAndKeepsTheUnsignedText() {
        checkUnsignedBody(extra = "Unsigned footer", hideDivider = true)
    }

    private fun checkUnsignedBody(extra: String?, hideDivider: Boolean) {
        val config = mock<WebViewConfigProvider>()
        whenever(config.current()).thenReturn(WebViewConfig(useDarkMode = false, autoFitWidth = true, textZoom = 100))
        startKoin { modules(module { single { config } }) }
        try {
            val themed = ContextThemeWrapper(activity, ThemeR.style.Theme2_Main_Light)
            val page = LayoutInflater.from(activity).cloneInContext(themed)
                .inflate(R.layout.message_container, null) as MessageContainerView
            page.mountRenderer()
            assertFalse(page.context.nativeThemeIsDark())
            val originalWeb = page.findViewById<NativeMessageBodyView>(R.id.message_content)
            val renderer = mock<NativeMessageBodyView>()
            try {
                activity.setContentView(page)
                ReflectionHelpers.setField(page, "nativeBody", renderer)
                if (extra == null) assertNull(page.findViewById<View>(R.id.message_unsigned_container))
                val info = MessageViewInfo(mock(), false, null, null, false, "Body", null, emptyList(),
                    null, null, extra, emptyList(), null)
                fun assertDisclosure() {
                    val section = page.findViewById<View>(R.id.message_unsigned_container)
                    if (extra == null) {
                        assertNull(section)
                        return
                    }
                    checkNotNull(section)
                    assertTrue(section.isShown)
                    assertEquals(0, page.indexOfChild(originalWeb))
                    assertEquals(1, page.indexOfChild(section))
                    assertEquals(2, page.indexOfChild(page.findViewById(R.id.attachments_container)))
                    val text = section.findViewById<TextView>(R.id.message_unsigned_text)
                    assertTrue(text.isShown)
                    assertEquals(extra, text.text.toString())
                    val divider = section.findViewById<View>(R.id.message_unsigned_divider)
                    assertEquals(if (hideDivider) View.GONE else View.VISIBLE, divider.visibility)
                    val warningLabel = descendants(divider).filterIsInstance<TextView>().single()
                    assertEquals(page.context.getString(R.string.unsigned_text_divider_label), warningLabel.text.toString())
                    assertEquals(!hideDivider, warningLabel.isShown)
                    if (!hideDivider) {
                        val colors = page.context.nativeSemanticPalette()
                        val expected = colors.error
                        for (id in listOf(R.id.unsigned_divider_start, R.id.unsigned_divider_end)) {
                            val stripe = divider.findViewById<View>(id)
                            val paint = ReflectionHelpers.getField<android.graphics.Paint>(stripe.background as NativeWindowBackdrop, "paper")
                            assertEquals(expected, paint.color)
                        }
                    }
                }
                // Check both the initial publication and the configuration rebind inside renderer dispatch.
                doAnswer {
                    assertDisclosure()
                    null
                }.whenever(renderer).displayExtended(eq("Body"), any(), anyOrNull(), any(), any(), any(), any(), anyOrNull(), any(), any())
                page.displayMessageViewContainer(info, false, { false }, hideDivider, callback, model)
                verify(renderer).displayExtended(eq("Body"), any(), anyOrNull(), any(), any(), any(), any(), anyOrNull(), any(), any())
                val section = page.findViewById<View>(R.id.message_unsigned_container)
                themed.setTheme(ThemeR.style.Theme2_Main_Dark)
                assertTrue(page.context.nativeThemeIsDark())
                if (extra != null && !hideDivider) {
                    val wrongInk = page.context.nativeSemanticPalette().error xor 0x00ffffff
                    for (id in listOf(R.id.unsigned_divider_start, R.id.unsigned_divider_end)) {
                        val background = section.findViewById<View>(id).background as NativeWindowBackdrop
                        background.bind(wrongInk, page.context.nativeThemeIsDark())
                    }
                }
                val night = Configuration(page.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
                }
                page.dispatchConfigurationChanged(night)
                assertSame(section, page.findViewById<View>(R.id.message_unsigned_container))
                assertDisclosure()
                verify(renderer, times(2)).displayExtended(eq("Body"), any(), anyOrNull(), any(), any(), any(), any(), anyOrNull(), any(), any())
            } finally {
                ReflectionHelpers.setField(page, "nativeBody", originalWeb)
                page.release()
            }
        } finally {
            stopKoin()
        }
    }

    @Test
    fun imageConsentDoesNotReparseTheSelectedBody() {
        val renderer = ReflectionHelpers.getField<NativeMessageBodyView>(container, "nativeBody")
        val info = MessageViewInfo(mock(), false, null, null, false, "Checked body", null, emptyList(),
            null, null, null, emptyList(), null)
        container.displayMessageViewContainer(info, false, { false }, false, callback, model)
        container.showPictures()
        verify(renderer).displayExtended(eq("Checked body"), any(), anyOrNull(), any(), eq(false), any(), any(), anyOrNull(), any(), any())
        verify(renderer).showPictures()
    }

    @Test
    @Config(sdk = [29])
    fun selectedAttachmentsAndPagerWaitForSubmittedFrame() {
        val frame = FrameFixture(true)
        frame.bind("selected text")
        frame.fence()
        frame.idle()
        frame.assertCounts(0, 0)
        frame.preDraw()
        frame.idle()
        frame.assertCounts(0, 0)
        val submitted = frame.commits.single()
        submitted.run()
        frame.idle()
        frame.assertCounts(1, 1)
        submitted.run()
        frame.idle()
        frame.assertCounts(1, 1)
    }

    @Test
    @Config(sdk = [29])
    fun frameFixtureAdvancesSuccessiveVsyncsDuringIdle() {
        val frame = FrameFixture(true)
        val scheduler = android.view.Choreographer.getInstance()
        val timestamps = mutableListOf<Long>()
        scheduler.postFrameCallback { first ->
            timestamps += first
            scheduler.postFrameCallback { second -> timestamps += second }
        }
        val start = android.os.SystemClock.uptimeMillis()
        frame.idle()
        assertEquals(2, timestamps.size)
        assertTrue(timestamps.last() > timestamps.first())
        assertTrue(android.os.SystemClock.uptimeMillis() >= start + 120L)
    }

    private inner class FrameFixture(hardware: Boolean) {
        val renderer = ReflectionHelpers.getField<NativeMessageBodyView>(container, "nativeBody")
        private val observer = mock<android.view.ViewTreeObserver>()
        private val before = mutableListOf<android.view.ViewTreeObserver.OnPreDrawListener>()
        private val draws = mutableListOf<android.view.ViewTreeObserver.OnDrawListener>()
        val commits = mutableListOf<Runnable>()
        private val viewport = android.widget.ScrollView(activity)
        private val anchor = View(activity)
        private val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        private val gap = View(activity)
        private var presented = 0

        init {
            usePacedFrameClock()
            // Use real viewport clipping for below-fold, scroll and zero-height controls.
            content.addView(gap, LinearLayout.LayoutParams(200, 0))
            content.addView(anchor, LinearLayout.LayoutParams(200, 80))
            content.addView(View(activity), LinearLayout.LayoutParams(200, 300))
            viewport.addView(content)
            container.orientation = LinearLayout.VERTICAL
            container.addView(viewport, LinearLayout.LayoutParams(200, 120))
            layoutViewport()
            whenever(renderer.isHardwareAccelerated).thenReturn(hardware)
            whenever(renderer.isAttachedToWindow).thenReturn(true)
            whenever(renderer.windowToken).thenReturn(android.os.Binder())
            whenever(renderer.viewTreeObserver).thenReturn(observer)
            whenever(renderer.isShown).thenReturn(true)
            whenever(renderer.windowVisibility).thenReturn(View.VISIBLE)
            whenever(renderer.hasWindowFocus()).thenReturn(true)
            whenever(renderer.getGlobalVisibleRect(any())).thenAnswer {
                anchor.getGlobalVisibleRect(it.getArgument(0))
            }
            whenever(observer.isAlive).thenReturn(true)
            doAnswer { before.add(it.getArgument(0)); null }.whenever(observer).addOnPreDrawListener(any())
            doAnswer { before.remove(it.getArgument<android.view.ViewTreeObserver.OnPreDrawListener>(0)); null }
                .whenever(observer).removeOnPreDrawListener(any())
            doAnswer { draws.add(it.getArgument(0)); null }.whenever(observer).addOnDrawListener(any())
            doAnswer { draws.remove(it.getArgument<android.view.ViewTreeObserver.OnDrawListener>(0)); null }
                .whenever(observer).removeOnDrawListener(any())
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                doAnswer { commits.add(it.getArgument(0)); null }.whenever(observer).registerFrameCommitCallback(any())
            }
            container.onBodyDrawn = { presented++ }
        }

        private fun layoutViewport() {
            viewport.measure(View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY))
            viewport.layout(0, 0, 200, 120)
        }

        fun placeBody(gapPx: Int, height: Int) {
            gap.layoutParams = LinearLayout.LayoutParams(200, gapPx)
            anchor.layoutParams = LinearLayout.LayoutParams(200, height)
            layoutViewport()
        }

        fun hasVisibleBody() = anchor.isAttachedToWindow && anchor.getGlobalVisibleRect(android.graphics.Rect())

        fun scrollToBody() = viewport.scrollTo(0, gap.height)
        fun preDraw() { before.toList().forEach { it.onPreDraw() } }
        fun draw() { draws.toList().forEach { it.onDraw() } }
        fun idle() {
            val main = shadowOf(android.os.Looper.getMainLooper())
            // A paused display receiver wakes on clock advances. Pump each interval so a VSync
            // requested by one frame is still inside this same 120 ms observation window.
            repeat(7) { main.idleFor(Duration.ofMillis(16)) }
            main.idleFor(Duration.ofMillis(8))
        }

        fun bind(text: String?, files: List<AttachmentViewInfo> = listOf(attachment()),
            extractedWithoutViewables: Boolean = false, evidence: ReaderEmptyBody = ReaderEmptyBody.UNKNOWN,
            plainPresentation: Boolean = false) {
            model.publish(with(mapper) { files.map { it.toUiItem(encrypted = false) } })
            val info = MessageViewInfo(mock(), false, null, null, false, text,
                if (plainPresentation) text else null, files, null, null, null, emptyList(), null)
            if (extractedWithoutViewables) ReflectionHelpers.setField(info, "hasNoViewableBodyParts", true)
            if (evidence != ReaderEmptyBody.UNKNOWN) ReflectionHelpers.setField(info, "emptyBodyEvidence", evidence)
            container.displayMessageViewContainer(info, plainPresentation, { false }, false, callback, model)
        }

        fun fence() {
            val done = argumentCaptor<NativeMessageBodyView.RenderListener>()
            verify(renderer, org.mockito.kotlin.atLeastOnce()).displayExtended(any(), any(), anyOrNull(), any(), any(), any(), any(), anyOrNull(), any(), done.capture())
            done.lastValue.onFinished(null)
        }

        fun assertCounts(updates: Int, notifications: Int) {
            assertEquals("native attachment updates", updates, model.events.count {
                it is MessageReaderViewContract.Event.UpdateAttachments<*>
            })
            assertEquals("selected pager notifications", notifications, presented)
            assertEquals("native attachment groups", updates, host.childCount)
        }
    }

    @Test
    @Config(sdk = [29])
    fun selectedFrameAfterPauseOrDocumentReuseCannotPublishToReplacement() {
        val frame = FrameFixture(true)
        var selected = true
        container.selectedForPresentation = { selected }
        frame.bind("first document")
        frame.fence()
        frame.preDraw()
        val paused = frame.commits.single()
        selected = false
        container.pauseFrame()
        selected = true
        container.resumeFrame()
        frame.preDraw()
        val resumed = frame.commits.last()
        assertNotSame(paused, resumed)
        paused.run()
        frame.idle()
        frame.assertCounts(0, 0)
        // Configuration changes rebind the same renderer to a new document generation.
        container.dispatchConfigurationChanged(Configuration(container.resources.configuration))
        frame.fence()
        frame.preDraw()
        val rebound = frame.commits.last()
        assertNotSame(resumed, rebound)
        resumed.run()
        frame.idle()
        frame.assertCounts(0, 0)
        rebound.run()
        frame.idle()
        frame.assertCounts(1, 1)
        paused.run()
        resumed.run()
        frame.idle()
        frame.assertCounts(1, 1)
    }

    @Test
    @Config(sdk = [29])
    fun selectedBodyBelowViewportArmsOnlyAfterScroll() {
        val frame = FrameFixture(true)
        frame.bind("below viewport")
        frame.fence()
        frame.idle()
        frame.placeBody(240, 80)
        frame.preDraw()
        assertTrue(frame.commits.isEmpty())
        frame.assertCounts(0, 0)
        frame.scrollToBody()
        frame.preDraw()
        frame.commits.single().run()
        frame.idle()
        frame.assertCounts(1, 1)
    }

    @Test
    @Config(sdk = [29])
    fun zeroHeightAttachmentOnlyBodyCanPresentItsNativeCards() {
        startKoin { modules(module { single { readerDisplayHtml } }) }
        try {
            val frame = FrameFixture(true)
            // The extractor can wrap an empty source in a nonempty HTML document.
            frame.bind("<html><body></body></html>", extractedWithoutViewables = true)
            frame.placeBody(0, 0)
            whenever(frame.renderer.isLaidOut).thenReturn(true)
            whenever(frame.renderer.width).thenReturn(200)
            whenever(frame.renderer.height).thenReturn(0)
            frame.fence()
            frame.preDraw()
            frame.assertCounts(0, 0)
            frame.idle()
            frame.assertCounts(1, 0)
            assertEquals(1, cards().childCount)
            host.visibility = View.INVISIBLE
            frame.preDraw()
            assertTrue(frame.commits.isEmpty())
            host.visibility = View.VISIBLE
            frame.idle()
            val bounds = android.graphics.Rect()
            assertTrue("The restored native attachment host must have a visible window rectangle",
                host.isShown && host.isLaidOut && host.getGlobalVisibleRect(bounds) && !bounds.isEmpty)
            val row = cardAt(0)
            assertTrue("The attachment card must occupy the viewport before its frame is armed",
                row.isShown && row.getGlobalVisibleRect(bounds) && !bounds.isEmpty)
            frame.preDraw()
            frame.commits.single().run()
            frame.idle()
            frame.assertCounts(1, 1)
        } finally {
            stopKoin()
        }
    }

    @Test
    fun api28FollowupWaitsForObservedDrawAndReturnsFromTraversal() {
        val frame = FrameFixture(false)
        frame.bind("software traversal")
        frame.fence()
        frame.preDraw()
        frame.idle()
        frame.assertCounts(0, 0)
        frame.draw()
        frame.assertCounts(0, 0)
        frame.idle()
        frame.assertCounts(1, 1)
        frame.draw()
        frame.idle()
        frame.assertCounts(1, 1)
    }

    @Test
    @Config(sdk = [29])
    fun releasedContainerCannotPublishIntoSameRendererHeldByNewContainer() {
        val first = FrameFixture(true)
        first.bind("old document")
        first.fence()
        first.preDraw()
        val stale = first.commits.single()
        val pool = mock<ReaderBodyPool>()
        ReflectionHelpers.setField(container, "bodyPool", pool)
        container.release()
        verify(pool).release(first.renderer)
        container = bodyContainer()
        host = LinearLayout(activity)
        container.addView(host)
        ReflectionHelpers.setField(container, "attachmentsContainer", host)
        ReflectionHelpers.setField(container, "nativeBody", first.renderer)
        activity.setContentView(container)
        val second = FrameFixture(true)
        assertSame(first.renderer, second.renderer)
        second.bind("new document")
        second.fence()
        // The replacement parent has just been installed; lay it out before the synthetic pre-draw.
        second.idle()
        assertTrue(container.isLaidOut)
        assertTrue("The replacement body must occupy the real viewport", second.hasVisibleBody())
        second.preDraw()
        stale.run()
        second.idle()
        second.assertCounts(0, 0)
        second.commits.single().run()
        second.idle()
        second.assertCounts(1, 1)
    }

    @Test
    @Config(sdk = [29])
    fun emptyMessagePresentsItsLocalizedStatusDocumentWithoutAttachments() {
        startKoin { modules(module { single { readerDisplayHtml } }) }
        try {
            val frame = FrameFixture(true)
            frame.bind(null, emptyList())
            val html = argumentCaptor<String>()
            verify(frame.renderer).displayExtended(html.capture(), any(), anyOrNull(), any(), any(), any(), any(), anyOrNull(), any(), any())
            assertTrue(html.firstValue.contains(activity.getString(R.string.webview_empty_message)))
            var notifications = 0
            container.onBodyDrawn = { notifications++ }
            frame.fence()
            frame.preDraw()
            assertEquals(0, notifications)
            frame.commits.single().run()
            frame.idle()
            assertEquals(1, notifications)
            assertEquals(0, host.childCount)
        } finally {
            stopKoin()
        }
    }

    @Test
    @Config(sdk = [29])
    fun coveredTraversalRetiresPreviouslyArmedFrameTicket() {
        val frame = FrameFixture(true)
        var uncovered = true
        container.exposedForPresentation = { uncovered }
        frame.bind("body")
        frame.fence()
        frame.preDraw()
        val stale = frame.commits.single()
        uncovered = false
        frame.preDraw()
        uncovered = true
        frame.preDraw()
        val current = frame.commits.last()
        assertNotSame(stale, current)
        stale.run()
        frame.idle()
        frame.assertCounts(0, 0)
        current.run()
        frame.idle()
        frame.assertCounts(1, 1)
    }

    @Test
    @Config(sdk = [29])
    fun zeroHeightProseCannotUseItsAttachmentFrameAsTheBodyFrame() {
        val frame = FrameFixture(true)
        container.selectedWindowVisible = { true }
        var emptyWindows = 0
        container.onEmptyWindowFrame = { emptyWindows++ }
        frame.bind("<p>Readable prose</p>")
        frame.placeBody(0, 0)
        whenever(frame.renderer.isLaidOut).thenReturn(true)
        whenever(frame.renderer.width).thenReturn(200)
        whenever(frame.renderer.height).thenReturn(0)
        frame.fence()
        frame.preDraw()
        frame.idle()
        frame.assertCounts(1, 0)
        assertEquals(1, cards().childCount)
        repeat(2) { frame.preDraw(); frame.idle() }
        assertTrue("A visible card cannot arm a body ticket", frame.commits.isEmpty())
        assertEquals(0, emptyWindows)
        // Force an unrelated window commit while only the native card occupies the screen.
        var submitted = false
        frame.renderer.viewTreeObserver.registerFrameCommitCallback { submitted = true }
        frame.commits.single().run()
        assertTrue(submitted)
        frame.assertCounts(1, 0)
        frame.placeBody(0, 80)
        whenever(frame.renderer.height).thenReturn(80)
        frame.preDraw()
        assertEquals(2, frame.commits.size)
        frame.commits.last().run()
        frame.idle()
        frame.assertCounts(1, 1)
    }

    @Test
    @Config(sdk = [29])
    fun blankPlainTextAndPdfCanPresentTheWindowWithoutClaimingBodyPixels() =
        assertCardWindowThenBody("<pre>   </pre>", ReaderEmptyBody.classify("   ", true))

    @Test
    @Config(sdk = [29])
    fun blockedRemoteOnlyAndPdfCanPresentTheWindowWithoutClaimingBodyPixels() {
        val image = "<div><img src='https://fixture.invalid/picture' alt=''></div>"
        assertCardWindowThenBody(image, ReaderEmptyBody.classify(image, false))
    }

    @Test
    @Config(sdk = [29])
    fun perMessagePlainPresentationAdmitsDirectBlankTextWithPdf() =
        assertPlainCardWindow("<pre>   </pre>", ReaderEmptyBody.classify("   ", true), true)

    @Test
    @Config(sdk = [29])
    fun perMessagePlainPresentationHoldsNonblankPlainTextWithPdf() =
        assertPlainCardWindow("<pre>Readable prose</pre>", ReaderEmptyBody.classify("Readable prose", true), false)

    @Test
    @Config(sdk = [29])
    fun perMessagePlainPresentationRejectsEmptyHtmlEvidenceWithPdf() =
        assertPlainCardWindow("<pre>Converted text</pre>", ReaderEmptyBody.classify("<p></p>", false), false)

    @Test
    @Config(sdk = [29])
    fun perMessagePlainPresentationRejectsRemoteImageEvidenceWithPdf() =
        assertPlainCardWindow("<pre>Converted text</pre>", ReaderEmptyBody.classify("<img src='https://fixture.invalid/i'>", false), false)

    private fun assertPlainCardWindow(formatted: String, evidence: ReaderEmptyBody, expected: Boolean) {
        startKoin { modules(module { single { readerDisplayHtml } }) }
        try {
            assertCardWindowThenBody(formatted, evidence, plainPresentation = true, expectWindow = expected)
        } finally {
            stopKoin()
        }
    }

    @Test
    @Config(sdk = [29])
    fun grantingImageConsentInvalidatesAnArmedEmptyCardWindow() {
        val image = "<img src='https://fixture.invalid/image'>"
        assertCardWindowThenBody(image, ReaderEmptyBody.classify(image, false), grantBeforeCommit = true)
    }

    private fun assertCardWindowThenBody(html: String, evidence: ReaderEmptyBody, grantBeforeCommit: Boolean = false,
        plainPresentation: Boolean = false, expectWindow: Boolean = true) {
        val frame = FrameFixture(true)
        var windows = 0
        container.selectedWindowVisible = { true }
        container.onEmptyWindowFrame = { windows++ }
        frame.bind(html, evidence = evidence, plainPresentation = plainPresentation)
        frame.placeBody(0, 0)
        whenever(frame.renderer.isLaidOut).thenReturn(true)
        whenever(frame.renderer.width).thenReturn(200)
        whenever(frame.renderer.height).thenReturn(0)
        frame.fence()
        frame.preDraw()
        frame.idle()
        frame.assertCounts(1, 0)
        host.visibility = View.INVISIBLE
        frame.preDraw()
        assertTrue(frame.commits.isEmpty())
        host.visibility = View.VISIBLE
        frame.preDraw()
        if (expectWindow) {
            val ticket = frame.commits.single()
            if (grantBeforeCommit) {
                container.showPictures()
                frame.fence()
                frame.preDraw()
                assertEquals("An allowed remote image can still acquire body geometry", 1, frame.commits.size)
            }
            ticket.run()
        } else {
            frame.preDraw()
            assertTrue("The card cannot release this plain-text presentation", frame.commits.isEmpty())
        }
        frame.idle()
        frame.assertCounts(1, 0)
        assertEquals(if (expectWindow && !grantBeforeCommit) 1 else 0, windows)
        frame.placeBody(0, 80)
        whenever(frame.renderer.height).thenReturn(80)
        frame.preDraw()
        frame.commits.last().run()
        frame.idle()
        frame.assertCounts(1, 1)
    }

    @Test
    @Config(sdk = [29])
    fun wrappedEmptyDocumentReportsOnlyAWindowFrame() =
        assertEmptyWindowThenBody("<html><body></body></html>")

    @Test
    @Config(sdk = [29])
    fun blockedRemoteOnlyDocumentReportsOnlyAWindowFrame() =
        assertEmptyWindowThenBody("<img src='https://fixture.invalid/blocked'>")

    private fun assertEmptyWindowThenBody(html: String) {
        val frame = FrameFixture(true)
        var windowVisible = false
        var windowFrames = 0
        var bodyFrames = 0
        container.selectedWindowVisible = { windowVisible }
        container.onEmptyWindowFrame = { windowFrames++ }
        container.onBodyDrawn = { bodyFrames++ }
        frame.bind(html, emptyList())
        frame.placeBody(0, 0)
        whenever(frame.renderer.isLaidOut).thenReturn(true)
        whenever(frame.renderer.width).thenReturn(200)
        whenever(frame.renderer.height).thenReturn(0)
        frame.fence()
        frame.preDraw()
        assertTrue(frame.commits.isEmpty())
        windowVisible = true
        frame.preDraw()
        frame.commits.single().run()
        frame.idle()
        frame.preDraw()
        assertEquals(1, frame.commits.size)
        assertEquals(1, windowFrames)
        assertEquals(0, bodyFrames)
        val update = model.events.single() as MessageReaderViewContract.Event.UpdateAttachments<Part>
        assertTrue(update.nonInlineAttachments.isEmpty() && update.extraNonInlineAttachments.isEmpty())
        assertEquals(0, host.childCount)
        verify(frame.renderer, never()).showPictures()
        frame.placeBody(0, 80)
        whenever(frame.renderer.height).thenReturn(80)
        frame.preDraw()
        frame.commits.last().run()
        frame.idle()
        assertEquals(1, windowFrames)
        assertEquals(1, bodyFrames)
        assertEquals(1, model.events.size)
        assertEquals(0, host.childCount)
    }

    @Test
    @Config(sdk = [29])
    fun emptyWindowClearsPreviouslyPublishedAttachmentsBeforeNavigationExactlyOnce() =
        assertEmptyReplacementClearsModel(nullableMetadata = false)

    @Test
    @Config(sdk = [29])
    fun emptyWindowWithNullJavaAttachmentListsClearsPreviouslyPublishedAttachments() =
        assertEmptyReplacementClearsModel(nullableMetadata = true)

    private fun assertEmptyReplacementClearsModel(nullableMetadata: Boolean) {
        val frame = FrameFixture(true)
        val retained = app.smallthings.email.feature.mail.message.reader.impl.ui.MessageReaderViewModel(mapper)
        retained.event(MessageReaderViewContract.Event.UpdateAttachments(listOf(attachment()), emptyList()))
        val oldItem = retained.state.value.attachments.single()
        var replacements = 0
        val observed = object : MessageReaderViewContract.ViewModel<Part>(MessageReaderViewContract.State()) {
            override fun event(event: MessageReaderViewContract.Event<Part>) {
                if (event is MessageReaderViewContract.Event.UpdateAttachments<*>) replacements++
                retained.event(event)
            }
        }
        // FrameFixture.bind() seeds a recording model; here the existing state must survive until the fence.
        val html = "<img src='https://fixture.invalid/blocked'>"
        val files: List<AttachmentViewInfo>? = if (nullableMetadata) null else emptyList()
        val info = MessageViewInfo(mock(), false, null, null, false, html, null, files, null, null, null, files, null)
        var windows = 0
        var bodyFrames = 0
        container.selectedWindowVisible = { true }
        container.onEmptyWindowFrame = {
            windows++
            assertTrue("Clear the previous attachment state before allowing neighbor preparation",
                retained.state.value.attachments.isEmpty())
        }
        container.onBodyDrawn = { bodyFrames++ }
        container.displayMessageViewContainer(info, false, { false }, false, callback, observed)
        frame.placeBody(0, 0)
        whenever(frame.renderer.isLaidOut).thenReturn(true)
        whenever(frame.renderer.width).thenReturn(200)
        whenever(frame.renderer.height).thenReturn(0)
        frame.fence()
        frame.preDraw()
        assertSame(oldItem, retained.state.value.attachments.single())
        assertEquals(0, replacements)
        val ticket = frame.commits.single()
        ticket.run()
        frame.idle()
        assertEquals(1, windows)
        assertEquals(0, bodyFrames)
        assertEquals(1, replacements)
        assertEquals(0, host.childCount)
        ticket.run()
        frame.idle()
        frame.placeBody(0, 80)
        whenever(frame.renderer.height).thenReturn(80)
        frame.preDraw()
        frame.commits.last().run()
        frame.idle()
        assertEquals(1, bodyFrames)
        assertEquals(1, windows)
        assertEquals(1, replacements)
        assertTrue(retained.state.value.attachments.isEmpty())
        assertEquals(0, host.childCount)
    }

    @Test
    fun releasedBodyRejectsLateNativeCompletion() {
        val renderer = ReflectionHelpers.getField<NativeMessageBodyView>(container, "nativeBody")
        var ready = 0
        container.onDocumentReadyForDraw = { ready++ }
        val info = MessageViewInfo(mock(), false, null, null, false, "Current selected text", null, emptyList(),
            null, null, null, emptyList(), null)
        val completion = argumentCaptor<NativeMessageBodyView.RenderListener>()
        container.displayMessageViewContainer(info, false, { false }, false, callback, model)
        verify(renderer).displayExtended(eq("Current selected text"), any(), anyOrNull(), any(), eq(false), any(), any(), anyOrNull(), any(), completion.capture())
        container.release()
        completion.firstValue.onFinished(null)
        assertEquals(0, ready)
    }

    @Test
    fun switchingToPlainTextPassesTheGeneratedDocumentToTheReader() {
        startKoin { modules(module { single { readerDisplayHtml } }) }
        try {
            val formatted = "<pre>Plain &amp; escaped</pre>"
            val info = MessageViewInfo(mock(), false, null, null, false, "<p>HTML alternative</p>", formatted,
                emptyList(), null, null, null, emptyList(), null)
            container.displayMessageViewContainer(info, renderPlainFormat = true, allowRemotePictures = { false },
                hideUnsignedTextDivider = false, attachmentCallback = callback, messageReaderViewModel = model)

            val web = ReflectionHelpers.getField<NativeMessageBodyView>(container, "nativeBody")
            val document = argumentCaptor<String>()
            verify(web).displayExtended(document.capture(), any(), anyOrNull(), any(), any(), any(), any(), anyOrNull(), any(), any())
            val projected = MessageHtmlThemeSlot.projectReader(document.firstValue, "canvas") { "generated-text-style" }
            assertTrue(projected.contains("<style>generated-text-style</style>"))
            assertTrue(projected.contains(formatted))
            assertFalse(projected.contains("HTML alternative"))
        } finally {
            stopKoin()
        }
    }

    @Test
    fun decodeErrorInPlainTextModeShowsLocalizedEmptyMessage() {
        startKoin { modules(module { single { readerDisplayHtml } }) }
        try {
            val info = MessageViewInfo.createWithErrorState(mock(), false)
            container.displayMessageViewContainer(
                info, renderPlainFormat = true, allowRemotePictures = { false },
                hideUnsignedTextDivider = false, attachmentCallback = callback, messageReaderViewModel = model,
            )

            val web = ReflectionHelpers.getField<NativeMessageBodyView>(container, "nativeBody")
            val expected = readerDisplayHtml.wrapStatusMessage(activity.getString(R.string.webview_empty_message))
            verify(web).displayExtended(eq(expected), any(), anyOrNull(), any(), any(), any(), any(), anyOrNull(), any(), any())
        } finally {
            stopKoin()
        }
    }

    @Test
    fun `reader loads only the selected document and releases the WebView once`() {
        val top = MessageTopView(activity, null)
        val frame = LinearLayout(activity)
        val animator = ToolableViewAnimator(activity).apply { repeat(3) { addView(View(activity)) } }
        val inflater = mock<LayoutInflater>()
        activity.setContentView(frame)
        whenever(inflater.inflate(R.layout.message_container, frame, false)).thenReturn(container)
        ReflectionHelpers.setField(top, "layoutInflater", inflater)
        ReflectionHelpers.setField(top, "containerView", frame)
        ReflectionHelpers.setField(top, "viewAnimator", animator)
        ReflectionHelpers.setField(top, "downloadRemainderButton", View(activity))
        attachHeaderActions(top)
        top.messageHeaderView = mock()
        top.setMessageReaderViewModel(model)
        top.setAttachmentCallback(callback)
        val account = mock<LegacyAccount>()
        val resolver = mock<AttachmentResolver>()
        val info = MessageViewInfo(mock(), false, null, null, false, "body", null, emptyList(),
            null, resolver, null, emptyList(), null)
        val web = ReflectionHelpers.getField<NativeMessageBodyView>(container, "nativeBody")

        top.showMessage(account, info)
        assertSame(info, ReflectionHelpers.getField<MessageViewInfo>(top, "attachmentSummaryInfo"))
        verify(web).displayExtended(eq("body"), any(), same(resolver), any(), any(), any(), any(), anyOrNull(), any(), any())
        verify(account, never()).showPictures
        assertSame(frame, container.parent)
        assertEquals(2, animator.displayedChild)

        animator.displayedChild = 0
        top.releaseMessageContent()
        // onDestroyView calls this release while the fragment can still retain the top view.
        assertNull(ReflectionHelpers.getField<MessageViewInfo?>(top, "attachmentSummaryInfo"))
        top.releaseMessageContent()
        assertNull(ReflectionHelpers.getField<MessageViewInfo?>(top, "attachmentSummaryInfo"))
        container.release()
        assertNull(container.parent)
        assertEquals(0, frame.childCount)
        assertEquals(0, host.childCount)
        assertEquals(0, animator.displayedChild)
        container.showPictures()
        verify(web, never()).showPictures()
        verify(web, org.mockito.kotlin.atLeastOnce()).retire()

        // Rebinding the same top view must publish only the next body and its resolver.
        val next = bodyContainer()
        val nextAttachments = LinearLayout(activity)
        next.addView(nextAttachments)
        val nextWeb = mock<NativeMessageBodyView>()
        ReflectionHelpers.setField(next, "attachmentsContainer", nextAttachments)
        ReflectionHelpers.setField(next, "nativeBody", nextWeb)
        whenever(inflater.inflate(R.layout.message_container, frame, false)).thenReturn(next)
        val nextResolver = mock<AttachmentResolver>()
        val nextInfo = MessageViewInfo(mock(), false, null, null, false, "next body", null, emptyList(),
            null, nextResolver, null, emptyList(), null)
        try {
            top.showMessage(account, nextInfo)
            assertSame(nextInfo, ReflectionHelpers.getField<MessageViewInfo>(top, "attachmentSummaryInfo"))
            assertSame(frame, next.parent)
            assertEquals(2, animator.displayedChild)
            verify(nextWeb).displayExtended(eq("next body"), any(), same(nextResolver), any(), any(), any(), any(), anyOrNull(), any(), any())
            verify(web).displayExtended(eq("body"), any(), same(resolver), any(), any(), any(), any(), anyOrNull(), any(), any())
        } finally {
            top.releaseMessageContent()
        }
        assertNull(ReflectionHelpers.getField<MessageViewInfo?>(top, "attachmentSummaryInfo"))
        verify(nextWeb, org.mockito.kotlin.atLeastOnce()).retire()
    }

    @Test
    fun `native open and save callbacks retain the original attachment metadata`() {
        val original = attachment()
        bind(listOf(original))
        val card = cardAt(0)
        assertTrue(descendants(card).filterIsInstance<SettingsActionRow>().single().performClick())
        verify(callback).onViewAttachment(same(original))
        val download = descendants(card).filterIsInstance<RaisedIconAction>().single()
        assertTrue(download.performClick())
        verify(callback).onSaveAttachment(same(original))
    }

    @Test
    fun retiredControlsCannotDispatchEvenWhenTheSameOriginalIsStillBound() {
        val original = attachment()
        bind(listOf(original))
        val old = cardAt(0)
        val oldOpen = descendants(old).filterIsInstance<SettingsActionRow>().single()
        val oldSave = descendants(old).filterIsInstance<RaisedIconAction>().single()
        model.publish(with(mapper) { listOf(original.toUiItem(encrypted = true)) })
        advanceUntil("locked replacement was not mounted") { cards().childCount == 1 && cardAt(0) !== old }
        oldOpen.performClick()
        oldSave.performClick()
        verifyNoInteractions(callback)
        assertTrue(descendants(cardAt(0)).filterIsInstance<RaisedIconAction>().single().performClick())
        verify(callback).onViewAttachment(same(original))
        verify(callback, never()).onSaveAttachment(same(original))
    }

    @Test
    fun attachmentOnlyReaderShowsMultipleUnavailablePartsWithoutAnEmptyCidEntry() {
        val first = unavailableAttachment("first.pdf")
        val second = unavailableAttachment("second.pdf")
        val resolver = mock<AttachmentResolver>()
        whenever(resolver.getAttachmentUriForContentId("unavailable-part")).thenReturn(Uri.EMPTY)
        val info = MessageViewInfo(null, false, null, null, false, "", null, listOf(first),
            null, resolver, null, listOf(second), null)
        container.displayMessageViewContainer(
            messageViewInfo = info,
            renderPlainFormat = false,
            allowRemotePictures = { false },
            hideUnsignedTextDivider = false,
            attachmentCallback = callback,
            messageReaderViewModel = model,
        )
        assertNull(container.contentActionsFor(null, null, "cid:unavailable-part"))

        model.publish(with(mapper) { listOf(first.toUiItem(encrypted = false), second.toUiItem(encrypted = true)) })
        // This fixture replaces the WebView visual fence with its pending render callback.
        ReflectionHelpers.getField<() -> Unit>(container, "pendingAttachmentRender").invoke()
        advanceUntil("unavailable attachment rows were not mounted") {
            host.childCount == 1 && cards().childCount == 2
        }

        listOf(first, second).forEachIndexed { index, attachment ->
            val card = cardAt(index)
            assertUnavailableRow(descendants(card).filterIsInstance<SettingsActionRow>().single(), attachment)
            assertFalse((card as ViewGroup).getChildAt(0).isClickable)
            assertTrue(descendants(card).none { it is RaisedIconAction })
        }
        verifyNoInteractions(callback)
    }

    @Test
    fun attachmentSheetHidesSaveAllUntilThereIsAnActionablePrimaryAttachment() {
        val unavailable = unavailableAttachment("unavailable.pdf")
        val remote = attachment()
        val blockedItem = AttachmentListItemModel(unavailable, isLocked = false)
        val remoteItem = AttachmentListItemModel(remote, isLocked = false)
        fun assertSheet(vararg items: AttachmentListItemModel, actionCount: Int) {
            val sheet = AttachmentListModalBottomSheet(
                anchor = container,
                attachments = persistentListOf(*items),
                sizeFormatter = SizeFormatter(activity.resources),
                onDismissRequest = {},
                onAttachmentClick = callback::onViewAttachment,
                onSaveClick = callback::onSaveAttachment,
                onSaveAllClick = {},
            )
            try {
                val contents = requireNotNull(sheet.window).decorView
                val rows = descendants(contents).filterIsInstance<SettingsActionRow>().toList()
                assertEquals(items.size, rows.size)
                val inactive = rows.first()
                assertEquals(unavailable.displayName, inactive.titleView.text.toString())
                assertEquals(activity.getString(MessageReaderR.string.reader_attachment_unavailable), inactive.detailView.text.toString())
                assertNotEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, inactive.detailView.importantForAccessibility)
                assertEquals(View.VISIBLE, inactive.detailView.visibility)
                assertFalse(inactive.isClickable)
                assertFalse(inactive.isFocusable)
                assertEquals(actionCount, descendants(contents).count { it is RaisedIconAction || it is MaterialActionButton })
                if (items.size > 1) assertTrue(rows[1].isClickable)
            } finally {
                sheet.dismiss()
            }
        }

        assertSheet(blockedItem, actionCount = 0)
        assertSheet(blockedItem, remoteItem, actionCount = 2)
    }

    @Test
    fun `reader loading and locked content clear prior body actions`() {
        val top = MessageTopView(activity, null)
        val frame = LinearLayout(activity)
        val animator = ToolableViewAnimator(activity).apply { repeat(3) { addView(View(activity)) } }
        val downloadRemainder = View(activity)
        ReflectionHelpers.setField(top, "layoutInflater", LayoutInflater.from(activity))
        ReflectionHelpers.setField(top, "containerView", frame)
        ReflectionHelpers.setField(top, "viewAnimator", animator)
        ReflectionHelpers.setField(top, "progressSlot", FrameLayout(activity))
        ReflectionHelpers.setField(top, "downloadRemainderButton", downloadRemainder)
        val actions = attachHeaderActions(top)
        top.messageHeaderView = mock()

        fun pendingImageAction(): ImageButton {
            top.presentPendingImageConsent(hasExternalImages = true, showPictures = ShowPictures.NEVER)
            return actions.findViewById<ImageButton>(R.id.show_pictures).also {
                assertThat(it.visibility).isEqualTo(View.VISIBLE)
                assertThat(it.drawable).isNotNull()
                assertThat(it.contentDescription.toString()).isEqualTo(
                    activity.getString(R.string.message_view_show_remote_images_action),
                )
                assertThat(it.isEnabled || it.isClickable || it.isFocusable).isFalse()
            }
        }

        fun assertConsentRetired(previous: View) {
            val current = actions.findViewById<ImageButton>(R.id.show_pictures)
            assertThat(previous.parent).isNull()
            assertThat(previous.performClick()).isFalse()
            assertThat(current.visibility).isEqualTo(View.GONE)
            assertThat(current.isEnabled || current.isClickable || current.isFocusable).isFalse()
            assertThat(current.importantForAccessibility).isEqualTo(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
        }

        val beforeLoad = pendingImageAction()
        top.setToLoadingState()
        assertConsentRetired(beforeLoad)
        assertEquals(0, animator.displayedChild)
        verify(top.messageHeaderView).hideAttachmentSummary()

        val beforeLock = pendingImageAction()
        val locked = MessageViewInfo.createForMetadataOnly(mock(), true)
        top.showCryptoProviderNotConfigured(locked)
        assertConsentRetired(beforeLock)
        assertEquals(View.VISIBLE, downloadRemainder.visibility)
        assertEquals(2, animator.displayedChild)
        assertNotNull(frame.findViewById<View>(R.id.crypto_settings))
        verify(top.messageHeaderView, times(2)).hideAttachmentSummary()
    }

    private fun attachHeaderActions(top: MessageTopView): ReaderHeaderActions {
        val actions = activity.resources.getLayout(R.layout.message_view_header).use { layout ->
            while (layout.eventType != XmlPullParser.START_TAG || layout.depth != 2 ||
                layout.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", View.NO_ID) != R.id.reader_metadata
            ) {
                check(layout.next() != XmlPullParser.END_DOCUMENT) { "Missing reader subject" }
            }
            do {
                check(layout.next() != XmlPullParser.END_DOCUMENT) { "Incomplete reader subject" }
            } while (layout.eventType != XmlPullParser.END_TAG || layout.depth != 2)
            // LayoutInflater advances to the next opening tag, which must be the actual subject action row.
            LayoutInflater.from(activity).inflate(layout, top, false) as ReaderHeaderActions
        }
        assertThat(actions.id).isEqualTo(R.id.reader_header_actions)
        top.addView(actions)
        return actions
    }

    @Test
    fun subjectActionsWrapWithFullTouchTargetsAndMirrorInNarrowReaderPanes() {
        val group = attachHeaderActions(MessageTopView(activity, null))
        group.bindMessages(true, listOf(ReplyAction.REPLY, ReplyAction.REPLY_ALL)) {}
        group.bindImages(true, true) {}
        val controls = (0 until group.childCount).map(group::getChildAt).filterIsInstance<ImageButton>()
        val labels = listOf(
            R.id.reader_header_reply to R.string.reply_action,
            R.id.reader_header_forward to R.string.forward_action,
        )
        assertThat(controls.map { it.id }).isEqualTo(listOf(
            R.id.reader_header_reply, R.id.reader_header_forward, R.id.show_pictures,
        ))
        for ((id, label) in labels) {
            val button = group.findViewById<ImageButton>(id)
            assertThat(button.contentDescription.toString()).isEqualTo(activity.getString(label))
            assertNotNull(button.drawable)
        }

        val density = activity.resources.displayMetrics.density
        val minimum = (48 * density).roundToInt()
        for (widthDp in listOf(420, 140)) {
            val width = (widthDp * density).roundToInt()
            fun positions(direction: Int): List<android.graphics.Rect> {
                group.layoutDirection = direction
                group.forceLayout()
                group.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                group.layout(0, 0, width, group.measuredHeight)
                return controls.map { child -> android.graphics.Rect().also(child::getHitRect) }
            }

            val ltr = positions(View.LAYOUT_DIRECTION_LTR)
            val rtl = positions(View.LAYOUT_DIRECTION_RTL)
            assertThat(ltr.map { it.top }.distinct().size > 1).isEqualTo(widthDp == 140)
            for (i in controls.indices) {
                val rect = ltr[i]
                assertThat(rect.width() >= minimum && rect.height() >= minimum).isTrue()
                assertThat(rect.left >= 0 && rect.right <= width).isTrue()
                assertThat(rtl[i]).isEqualTo(android.graphics.Rect(width - rect.right, rect.top, width - rect.left, rect.bottom))
                for (j in 0 until i) assertThat(android.graphics.Rect.intersects(rect, ltr[j])).isFalse()
            }
        }

        val calls = mutableListOf<Int>()
        (group.parent as ViewGroup).removeView(group)
        activity.setContentView(group)
        group.bindMessages(true, ReplyAction.entries) { calls += it.id }
        for (id in listOf(R.id.reader_header_reply, R.id.reader_header_forward)) {
            val icon = group.findViewById<ImageButton>(id)
            assertFalse(icon.createAccessibilityNodeInfo().actionList.any {
                it.id == android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK && !it.label.isNullOrEmpty()
            })
            assertTrue(icon.performClick())
            assertEquals(listOf(id), calls)
            calls.clear()
        }
    }

    @Test
    fun `encrypted native download action keeps original authentication callback`() {
        val original = attachment()
        bind(emptyList(), listOf(original))
        val download = descendants(cardAt(0)).filterIsInstance<RaisedIconAction>().single()
        assertTrue(download.performClick())
        verify(callback).onViewAttachment(same(original))
        assertFalse(original.isContentAvailable)
    }

    @Test
    fun `only successful current completion is forwarded with original metadata and sibling untouched`() {
        val original = attachment()
        val sibling = attachment("content://attachment-fixture/sibling")
        bind(listOf(original, sibling))
        model.events.clear()
        container.refreshAttachmentThumbnail(original)
        assertTrue(model.events.isEmpty())
        assertFalse(original.isContentAvailable)

        original.setContentAvailable() // Same successful completion boundary used by AttachmentController.
        container.refreshAttachmentThumbnail(original)
        val event = model.events.single() as MessageReaderViewContract.Event.RefreshAttachment<Part>
        assertSame(original, event.attachment)
        assertFalse(sibling.isContentAvailable)
        assertEquals(2, cards().childCount)
    }

    @Test
    fun `same URI distinct Parts keep both original native callbacks and refresh identity`() {
        val first = attachment()
        val second = attachment()
        assertEquals(first.internalUri, second.internalUri)
        assertNotSame(first.part, second.part)
        bind(listOf(first, second))
        assertEquals(2, cards().childCount)
        assertTrue((cardAt(0) as ViewGroup).getChildAt(0).performClick())
        assertTrue((cardAt(1) as ViewGroup).getChildAt(0).performClick())
        verify(callback).onViewAttachment(same(first))
        verify(callback).onViewAttachment(same(second))
        model.events.clear()
        first.setContentAvailable()
        container.refreshAttachmentThumbnail(first)
        assertSame(first,
            (model.events.single() as MessageReaderViewContract.Event.RefreshAttachment<Part>).attachment)
        assertFalse(second.isContentAvailable)
    }

    @Test
    fun `reordered cards use the first exact current attachment and skip unmatched emissions`() {
        val selectedPart = EquivalentMimePart()
        val otherPart = EquivalentMimePart()
        val retired = attachment(part = EquivalentMimePart())
        bind(listOf(retired))
        reset()

        val first = attachment(part = selectedPart)
        val exactDuplicate = attachment(part = selectedPart)
        val differentPart = attachment(part = otherPart)
        val differentUri = attachment("content://attachment-fixture/other", selectedPart)
        val noPart = attachment(part = null)
        val noPartDuplicate = attachment(part = null)
        bind(listOf(first, exactDuplicate, differentPart, differentUri, noPart, noPartDuplicate))

        val unknownUri = attachment("content://attachment-fixture/missing", selectedPart)
        val emitted = listOf(differentUri, retired, differentPart, exactDuplicate, unknownUri, noPartDuplicate, first)
        model.publish(with(mapper) { emitted.map { it.toUiItem(encrypted = false) } })
        advanceUntil("reordered attachment cards were not mounted") { cards().childCount == 5 }

        repeat(cards().childCount) { index ->
            assertTrue((cardAt(index) as ViewGroup).getChildAt(0).performClick())
        }
        val opened = argumentCaptor<AttachmentViewInfo>()
        verify(callback, times(5)).onViewAttachment(opened.capture())
        assertEquals(listOf(differentUri, differentPart, first, noPart, first), opened.allValues)
    }

    @Test
    fun `late same URI null Part completion and retired card cannot target a new message`() {
        val old = attachment(part = null)
        bind(listOf(old))
        val oldCard = cardAt(0)
        reset()
        val current = attachment(part = null)
        bind(listOf(current))
        model.events.clear()

        old.setContentAvailable()
        container.refreshAttachmentThumbnail(old)
        assertTrue(model.events.isEmpty())
        assertFalse(current.isContentAvailable)
        (oldCard as ViewGroup).getChildAt(0).performClick()
        verifyNoInteractions(callback)

        current.setContentAvailable()
        container.refreshAttachmentThumbnail(current)
        assertSame(current,
            (model.events.single() as MessageReaderViewContract.Event.RefreshAttachment<Part>).attachment)
    }

    @Test
    fun `refreshed image state mounts a real Glide target and reset cancels it without resurrection`() {
        val original = attachment()
        bind(listOf(original))
        assertTrue(descendants(cardAt(0)).filterIsInstance<ImageView>().none {
            it.scaleType == ImageView.ScaleType.CENTER_CROP
        })
        val png = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/l1sAAAAASUVORK5CYII=",
            android.util.Base64.DEFAULT,
        )
        shadowOf(activity.contentResolver).registerInputStream(original.internalUri, ByteArrayInputStream(png))
        original.setContentAvailable()
        model.events.clear()
        container.refreshAttachmentThumbnail(original)
        assertSame(original,
            (model.events.single() as MessageReaderViewContract.Event.RefreshAttachment<Part>).attachment)

        // The implementation ViewModel's actual mapper transition is covered by its state tests.
        // Here feed that same mapper result through the real StateFlow collector/native renderer.
        val refreshed = with(mapper) { original.toUiItem(encrypted = false) }
        assertTrue(refreshed.kind == AttachmentUiItem.Kind.Image)
        model.publish(listOf(refreshed))
        advanceUntil("native image card was not mounted") {
            descendants(host).filterIsInstance<ImageView>().any {
                it.scaleType == ImageView.ScaleType.CENTER_CROP && it.isAttachedToWindow
            }
        }
        val image = descendants(host).filterIsInstance<ImageView>().single {
            it.scaleType == ImageView.ScaleType.CENTER_CROP
        }
        val target = DrawableImageViewTarget(image)
        val request = requireNotNull(target.request)
        assertTrue(image.isAttachedToWindow)
        reset()
        assertFalse(image.isAttachedToWindow)
        assertTrue(request.isCleared)
        assertNull(target.request)
        model.events.clear()
        container.refreshAttachmentThumbnail(original)
        assertTrue(model.events.isEmpty())
        assertEquals(0, host.childCount)
    }

    @Test
    fun `target refresh keeps the unchanged sibling View and Glide request attached`() {
        val original = attachment()
        val sibling = attachment("content://attachment-fixture/sibling-image")
        sibling.setContentAvailable()
        val png = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/l1sAAAAASUVORK5CYII=",
            android.util.Base64.DEFAULT,
        )
        shadowOf(activity.contentResolver).registerInputStream(original.internalUri, ByteArrayInputStream(png))
        shadowOf(activity.contentResolver).registerInputStream(sibling.internalUri, ByteArrayInputStream(png))
        bind(listOf(original, sibling))
        val siblingCard = cardAt(1)
        val siblingImage = descendants(siblingCard).filterIsInstance<ImageView>().single {
            it.scaleType == ImageView.ScaleType.CENTER_CROP
        }
        val siblingTarget = DrawableImageViewTarget(siblingImage)
        val siblingRequest = requireNotNull(siblingTarget.request)
        var siblingDetaches = 0
        siblingCard.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { siblingDetaches++ }
        })
        original.setContentAvailable()
        container.refreshAttachmentThumbnail(original)
        model.publish(with(mapper) {
            listOf(original.toUiItem(encrypted = false), sibling.toUiItem(encrypted = false))
        })
        advanceUntil("target image card was not replaced") {
            descendants(cardAt(0)).filterIsInstance<ImageView>().any {
                it.scaleType == ImageView.ScaleType.CENTER_CROP && it.isAttachedToWindow
            }
        }
        assertSame(siblingCard, cardAt(1))
        assertSame(siblingRequest, siblingTarget.request)
        assertTrue(siblingImage.isAttachedToWindow)
        assertFalse(siblingRequest.isCleared)
        assertEquals(0, siblingDetaches)
    }

    @Test
    fun `transient detach with a live bound owner still accepts current completion`() {
        val original = attachment()
        bind(listOf(original))
        activity.setContentView(View(activity))
        assertFalse(container.isAttachedToWindow)
        assertNull(container.findViewTreeLifecycleOwner())
        model.events.clear()
        original.setContentAvailable()
        container.refreshAttachmentThumbnail(original)
        assertSame(original,
            (model.events.single() as MessageReaderViewContract.Event.RefreshAttachment<Part>).attachment)
    }

    @Test
    fun `detached destroyed view lifecycle rejects a completed attachment`() {
        val original = attachment()
        bind(listOf(original))
        model.events.clear()
        activity.setContentView(View(activity))
        assertFalse(container.isAttachedToWindow)
        assertNull(container.findViewTreeLifecycleOwner())
        controller.pause().stop().destroy()
        original.setContentAvailable()
        container.refreshAttachmentThumbnail(original)
        assertTrue(model.events.isEmpty())
    }

    private class EquivalentMimePart : MimeBodyPart() {
        override fun equals(other: Any?): Boolean = other is EquivalentMimePart
        override fun hashCode(): Int = 0
    }

    private fun attachment(
        uri: String = "content://attachment-fixture/image",
        part: Part? = MimeBodyPart(),
    ) = AttachmentViewInfo("image/png", "memory.png", 1L, Uri.parse(uri), false, part, false)

    private fun unavailableAttachment(name: String) = AttachmentViewInfo(
        "application/pdf", name, 1L, Uri.EMPTY, false, MimeBodyPart(), false, isUnavailable = true,
    )

    private fun assertUnavailableRow(row: SettingsActionRow, attachment: AttachmentViewInfo) {
        val status = activity.getString(MessageReaderR.string.reader_attachment_unavailable)
        assertEquals(attachment.displayName, row.titleView.text.toString())
        assertEquals(status, row.detailView.text.toString())
        assertNotEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, row.detailView.importantForAccessibility)
        assertEquals(View.VISIBLE, row.detailView.visibility)
        assertFalse(row.isClickable)
        assertFalse(row.isFocusable)
    }

    private fun bind(regular: List<AttachmentViewInfo>, encrypted: List<AttachmentViewInfo> = emptyList()) {
        ReflectionHelpers.getField<MutableList<AttachmentViewInfo>>(container, "readerAttachments")
            .addAll(regular + encrypted)
        model.publish(with(mapper) {
            regular.map { it.toUiItem(encrypted = false) } + encrypted.map { it.toUiItem(encrypted = true) }
        })
        val viewInfo = MessageViewInfo(null, false, null, null, false, null, null, regular,
            null, null, null, encrypted, null)
        ReflectionHelpers.callInstanceMethod<Unit>(container, "renderAttachments",
            ClassParameter.from(MessageReaderViewContract.ViewModel::class.java, model),
            ClassParameter.from(MessageViewInfo::class.java, viewInfo))
        advanceUntil("native attachment rows were not mounted") {
            host.childCount == 1 && cards().childCount == regular.size + encrypted.size
        }
    }

    private fun cards() = host.getChildAt(0) as ViewGroup
    private fun cardAt(index: Int) = cards().getChildAt(index)
    private fun reset() = ReflectionHelpers.callInstanceMethod<Unit>(container, "clearMessageBindings")
    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
    private fun advanceUntil(message: String, ready: () -> Boolean) {
        val main = shadowOf(android.os.Looper.getMainLooper())
        repeat(48) {
            if (ready()) return
            main.runOneTask()
        }
        assertTrue(message, ready())
    }
}

private class RecordingAttachmentModel :
    MessageReaderViewContract.ViewModel<Part>(MessageReaderViewContract.State()) {
    val events = mutableListOf<MessageReaderViewContract.Event<Part>>()
    override fun event(event: MessageReaderViewContract.Event<Part>) {
        events += event
    }
    fun publish(items: List<AttachmentUiItem<Part>>) {
        updateState { it.copy(attachments = items.toPersistentList()) }
    }
}
