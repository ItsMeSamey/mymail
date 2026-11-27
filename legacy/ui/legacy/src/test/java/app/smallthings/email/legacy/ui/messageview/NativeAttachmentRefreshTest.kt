package app.smallthings.email.legacy.ui.messageview

import android.content.res.Configuration
import android.net.Uri
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.compat.core.ui.legacy.theme2.common.R as ThemeR
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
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
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.legacy.view.WebViewConfigProvider
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.legacy.view.ReaderHeaderFooter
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
import org.koin.core.qualifier.named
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.graphics.NoiseDrawable
import org.robolectric.util.ReflectionHelpers.ClassParameter
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSettingsRow
import app.smallthings.email.feature.mail.message.reader.api.R as MessageReaderR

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
    private val mapper = DefaultAttachmentViewInfoMapper { "$it bytes" }
    private val readerDisplayHtml = DisplayHtml(
        HtmlSettings(useDarkMode = false, useFixedWidthFont = false),
        object : CssClassNameProvider {
            override val defaultNamespaceClassName = "app"
            override val rootClassName = "app-root"
            override val mainContentClassName = "app-main"
            override val plainTextMessagePreClassName = "app-plain"
            override val signatureClassName = "app-signature"
        },
        emptyList(),
    )

    @Before
    fun setUp() {
        Log.logger = TestLogger()
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        activity = controller.get()
        activity.setTheme(R.style.Theme_Legacy_Test)
        controller.create().start().resume()
        container = MessageContainerView(activity, null)
        host = LinearLayout(activity)
        container.addView(host)
        ReflectionHelpers.setField(container, "attachmentsContainer", host)
        ReflectionHelpers.setField(container, "messageContentView", mock<MessageWebView>())
        callback = mock()
        ReflectionHelpers.setField(container, "attachmentCallback", callback)
        model = RecordingAttachmentModel()
        activity.setContentView(container)
        controller.visible().windowFocusChanged(true)
    }

    @After
    fun tearDown() {
        reset()
        if (!activity.isDestroyed) controller.pause().stop().destroy()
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
        whenever(config.createForMessageView()).thenReturn(WebViewConfig(useDarkMode = false, autoFitWidth = true, textZoom = 100))
        startKoin { modules(module { single { config } }) }
        try {
            val themed = ContextThemeWrapper(activity, ThemeR.style.Theme2_Main_Light)
            val page = LayoutInflater.from(activity).cloneInContext(themed)
                .inflate(R.layout.message_container, null) as MessageContainerView
            page.mountRenderer()
            assertFalse(page.context.nativeThemeIsDark())
            val originalWeb = page.findViewById<MessageWebView>(R.id.message_content)
            val renderer = mock<MessageWebView>()
            try {
                activity.setContentView(page)
                ReflectionHelpers.setField(page, "messageContentView", renderer)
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
                        val colors = page.context.nativeColorScheme()
                        val expected = NativeForeground.foregroundBackground(colors.pageControls, colors.error)
                        for (id in listOf(R.id.unsigned_divider_start, R.id.unsigned_divider_end)) {
                            val stripe = divider.findViewById<View>(id)
                            assertEquals(expected.paintedTextSurface, (stripe.background as NoiseDrawable).paintedTextSurface)
                        }
                    }
                }
                // Check both the initial publication and the configuration rebind inside renderer dispatch.
                doAnswer {
                    assertDisclosure()
                    null
                }.whenever(renderer).displayReaderDocument(eq("Body"), anyOrNull(), any())
                page.displayMessageViewContainer(info, false, { false }, hideDivider, callback, model)
                verify(renderer).displayReaderDocument(eq("Body"), anyOrNull(), any())
                val section = page.findViewById<View>(R.id.message_unsigned_container)
                themed.setTheme(ThemeR.style.Theme2_Main_Dark)
                assertTrue(page.context.nativeThemeIsDark())
                if (extra != null && !hideDivider) {
                    val wrongInk = page.context.nativeColorScheme().error xor 0x00ffffff
                    for (id in listOf(R.id.unsigned_divider_start, R.id.unsigned_divider_end)) {
                        val background = section.findViewById<View>(id).background as NoiseDrawable
                        background.setBackgroundColor(wrongInk)
                    }
                }
                val night = Configuration(page.resources.configuration).apply {
                    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
                }
                page.dispatchConfigurationChanged(night)
                assertSame(section, page.findViewById<View>(R.id.message_unsigned_container))
                assertDisclosure()
                verify(renderer, times(2)).displayReaderDocument(eq("Body"), anyOrNull(), any())
            } finally {
                ReflectionHelpers.setField(page, "messageContentView", originalWeb)
                page.release()
            }
        } finally {
            stopKoin()
        }
    }

    @Test
    fun adoptedRendererIsExposedOnlyByTheCurrentAuthoritativeVisualFence() {
        val renderer = ReflectionHelpers.getField<MessageWebView>(container, "messageContentView")
        ReflectionHelpers.setField(container, "waitingForSelectedFrame", true)
        val info = MessageViewInfo(mock(), false, null, null, false, "Checked body", null, emptyList(),
            null, null, null, emptyList(), null)
        val commit = argumentCaptor<() -> Unit>()
        val fence = argumentCaptor<WebView.VisualStateCallback>()
        val generation = argumentCaptor<Long>()
        container.displayMessageViewContainer(info, false, { false }, false, callback, model)
        verify(renderer).displayReaderDocument(eq("Checked body"), anyOrNull(), commit.capture())
        whenever(renderer.committedReaderDocumentUrl).thenReturn("about:blank?email-reader=1")
        commit.firstValue()
        verify(renderer).postVisualStateCallback(generation.capture(), fence.capture())
        container.showPictures()
        fence.firstValue.onComplete(generation.firstValue)
        verify(renderer, never()).visibility = View.VISIBLE

        verify(renderer, times(2)).displayReaderDocument(eq("Checked body"), anyOrNull(), commit.capture())
        whenever(renderer.committedReaderDocumentUrl).thenReturn("about:blank?email-reader=2")
        commit.lastValue()
        verify(renderer, times(2)).postVisualStateCallback(generation.capture(), fence.capture())
        fence.lastValue.onComplete(generation.lastValue)
        verify(renderer).visibility = View.VISIBLE
    }

    @Test
    fun switchingToPlainTextPassesTheGeneratedDocumentToTheReader() {
        startKoin { modules(module { single(named("MessageView")) { readerDisplayHtml } }) }
        try {
            val formatted = "<pre>Plain &amp; escaped</pre>"
            val info = MessageViewInfo(mock(), false, null, null, false, "<p>HTML alternative</p>", formatted,
                emptyList(), null, null, null, emptyList(), null)
            container.displayMessageViewContainer(info, renderPlainFormat = true, allowRemotePictures = { false },
                hideUnsignedTextDivider = false, attachmentCallback = callback, messageReaderViewModel = model)

            val web = ReflectionHelpers.getField<MessageWebView>(container, "messageContentView")
            val document = argumentCaptor<String>()
            verify(web).displayReaderDocument(document.capture(), anyOrNull(), any())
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
        startKoin { modules(module { single(named("MessageView")) { readerDisplayHtml } }) }
        try {
            val info = MessageViewInfo.createWithErrorState(mock(), false)
            container.displayMessageViewContainer(
                info, renderPlainFormat = true, allowRemotePictures = { false },
                hideUnsignedTextDivider = false, attachmentCallback = callback, messageReaderViewModel = model,
            )

            val web = ReflectionHelpers.getField<MessageWebView>(container, "messageContentView")
            val expected = readerDisplayHtml.wrapStatusMessage(activity.getString(R.string.webview_empty_message))
            verify(web).displayReaderDocument(eq(expected), anyOrNull(), any())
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
        attachImageConsentFooter(top, View(activity))
        top.messageHeaderView = mock()
        top.setMessageReaderViewModel(model)
        top.setAttachmentCallback(callback)
        val account = mock<LegacyAccount>()
        val resolver = mock<AttachmentResolver>()
        val info = MessageViewInfo(mock(), false, null, null, false, "body", null, emptyList(),
            null, resolver, null, emptyList(), null)
        val web = ReflectionHelpers.getField<MessageWebView>(container, "messageContentView")

        top.showMessage(account, info)
        verify(web).displayReaderDocument(eq("body"), same(resolver), any())
        verify(account, never()).showPictures
        assertSame(frame, container.parent)
        assertEquals(2, animator.displayedChild)

        animator.displayedChild = 0
        top.releaseMessageContent()
        top.releaseMessageContent()
        container.release()
        assertNull(container.parent)
        assertEquals(0, frame.childCount)
        assertEquals(0, host.childCount)
        assertEquals(0, animator.displayedChild)
        container.showPictures()
        verify(web, never()).setReaderNetworkAllowed(true)
        verify(web).retireReaderDocument()
        verify(web).destroy()
    }

    @Test
    fun `native open and save callbacks retain the original attachment metadata`() {
        val original = attachment()
        bind(listOf(original))
        val card = cardAt(0)
        assertTrue((card as ViewGroup).getChildAt(0).performClick())
        verify(callback).onViewAttachment(same(original))
        val download = descendants(card).filterIsInstance<NativeMaterialButtonView>().single()
        assertTrue(download.performClick())
        verify(callback).onSaveAttachment(same(original))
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
        val hitResult = mock<WebView.HitTestResult>()
        whenever(hitResult.type).thenReturn(WebView.HitTestResult.IMAGE_TYPE)
        whenever(hitResult.extra).thenReturn("cid:unavailable-part")
        val webView = mock<WebView>()
        whenever(webView.hitTestResult).thenReturn(hitResult)
        assertFalse(container.contentActionsFor(webView) { error("An empty URI cannot offer attachment actions") })

        model.publish(with(mapper) { listOf(first.toUiItem(encrypted = false), second.toUiItem(encrypted = true)) })
        // This fixture replaces the WebView visual fence with its pending render callback.
        ReflectionHelpers.getField<() -> Unit>(container, "pendingAttachmentRender").invoke()
        advanceUntil("unavailable attachment rows were not mounted") {
            host.childCount == 1 && cards().childCount == 2
        }

        listOf(first, second).forEachIndexed { index, attachment ->
            val card = cardAt(index)
            assertUnavailableRow(descendants(card).filterIsInstance<NativeSettingsRow>().single(), attachment)
            assertFalse((card as ViewGroup).getChildAt(0).isClickable)
            assertTrue(descendants(card).none { it is NativeMaterialButtonView })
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
                val rows = descendants(contents).filterIsInstance<NativeSettingsRow>().toList()
                assertEquals(items.size, rows.size)
                assertUnavailableRow(rows.first(), unavailable)
                assertEquals(actionCount, descendants(contents).count { it is NativeMaterialButtonView })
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
        val showPictures = View(activity)
        val downloadRemainder = View(activity)
        ReflectionHelpers.setField(top, "layoutInflater", LayoutInflater.from(activity))
        ReflectionHelpers.setField(top, "containerView", frame)
        ReflectionHelpers.setField(top, "viewAnimator", animator)
        ReflectionHelpers.setField(top, "progressSlot", FrameLayout(activity))
        ReflectionHelpers.setField(top, "downloadRemainderButton", downloadRemainder)
        attachImageConsentFooter(top, showPictures)
        top.messageHeaderView = mock()

        showPictures.visibility = View.VISIBLE
        top.setToLoadingState()
        assertEquals(View.GONE, showPictures.visibility)
        assertEquals(0, animator.displayedChild)
        verify(top.messageHeaderView).hideAttachmentSummary()

        showPictures.visibility = View.VISIBLE
        val locked = MessageViewInfo.createForMetadataOnly(mock(), true)
        top.showCryptoProviderNotConfigured(locked)
        assertEquals(View.GONE, showPictures.visibility)
        assertEquals(View.VISIBLE, downloadRemainder.visibility)
        assertEquals(2, animator.displayedChild)
        assertNotNull(frame.findViewById<View>(R.id.crypto_settings))
        verify(top.messageHeaderView, times(2)).hideAttachmentSummary()
    }

    private fun attachImageConsentFooter(top: MessageTopView, consentRow: View) {
        consentRow.id = R.id.extra_header_container
        val footer = ReaderHeaderFooter(activity, Robolectric.buildAttributeSet().build())
        footer.addView(consentRow)
        ReflectionHelpers.setField(top, "headerFooter", footer)
        ReflectionHelpers.setField(top, "extraHeaderContainer", consentRow)
    }

    @Test
    fun `encrypted native download action keeps original authentication callback`() {
        val original = attachment()
        bind(emptyList(), listOf(original))
        val download = descendants(cardAt(0)).filterIsInstance<NativeMaterialButtonView>().single()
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
        assertTrue(refreshed is AttachmentUiItem.RemoteImage)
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

    private fun assertUnavailableRow(row: NativeSettingsRow, attachment: AttachmentViewInfo) {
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
