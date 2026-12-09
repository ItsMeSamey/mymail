package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.content.ClipboardManager as AndroidClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.Message
import android.view.Menu
import android.view.MenuItem
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.legacy.helper.ClipboardManager
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.mailstore.AttachmentViewInfo
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.android.R
import app.smallthings.email.legacy.view.NativeMessageBodyView
import java.util.zip.GZIPInputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.GlobalContext.stopKoin
import org.koin.core.context.startKoin
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.same
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.util.ReflectionHelpers

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class MessageContainerViewContextMenuTest : RobolectricTest() {
    private lateinit var activityController: ActivityController<Activity>
    private lateinit var activity: Activity
    private lateinit var container: MessageContainerView

    @Before
    fun setUp() {
        activityController = Robolectric.buildActivity(Activity::class.java).setup()
        activity = activityController.get()
        startKoin {
            modules(module {
                single { ClipboardManager(activity) }
                single { mock<app.smallthings.email.legacy.view.WebViewConfigProvider>().also {
                    whenever(it.current()).thenReturn(app.smallthings.email.core.android.webkit.WebViewConfig(false, true, 100))
                } }
            })
        }
        container = MessageContainerView(activity, null)
        ReflectionHelpers.setField(container, "attachmentCallback", mock<AttachmentViewCallback>())
    }

    @After
    fun tearDown() {
        stopKoin()
        activityController.pause().stop().destroy()
    }

    @Test
    fun reportedLargeDataImageUsesImageTitleAndPreservesViewAndCopyTargets() {
        val imageUrl = reportedImageUrl()
        assertTrue("Regression must use the large upstream payload", imageUrl.length > 100_000)
        val menu = openMenu(imageUrl)

        assertEquals(listOf(activity.getString(R.string.webview_contextmenu_image_title)), menu.headings())
        assertFalse(menu.hasAction(R.string.webview_contextmenu_image_download_action))
        menu.click(R.string.webview_contextmenu_image_copy_action)
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as AndroidClipboardManager
        assertEquals(imageUrl, clipboard.primaryClip!!.getItemAt(0).text.toString())
        menu.click(R.string.webview_contextmenu_image_view_action)
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(imageUrl, intent.data.toString())
    }

    @Test
    fun dataSchemeIsCaseInsensitive() {
        val menu = openMenu("DATA:image/png;base64,aGVsbG8=")

        assertEquals(listOf(activity.getString(R.string.webview_contextmenu_image_title)), menu.headings())
    }

    @Test
    fun ordinaryRemoteImageRetainsAddressTitleAndDownloadAction() {
        val imageUrl = "https://example.org/image.jpg"
        val menu = openMenu(imageUrl)

        assertEquals(listOf(imageUrl), menu.headings())
        assertTrue(menu.hasAction(R.string.webview_contextmenu_image_view_action))
        assertTrue(menu.hasAction(R.string.webview_contextmenu_image_download_action))
    }

    @Test
    fun unresolvedInlineImageHasNoExternalViewOrSaveMenu() {
        ReflectionHelpers.setField(container, "currentAttachmentResolver", mock<AttachmentResolver>())
        assertEquals(null, container.contentActionsFor(null, null, "cid:unavailable-image"))
    }

    @Test
    fun unresolvedCidImageKeepsOnlyItsIndependentLinkActions() {
        val linkUrl = "https://example.org/article"
        val menu = openMenu("CID:unavailable-image", linkUrl)

        assertEquals(listOf(linkUrl), menu.headings())
        assertFalse(menu.hasAction(R.string.webview_contextmenu_image_view_action))
        assertFalse(menu.hasAction(R.string.webview_contextmenu_image_save_action))
        assertFalse(menu.hasAction(R.string.webview_contextmenu_image_download_action))
        menu.click(R.string.webview_contextmenu_link_view_action)
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(linkUrl, intent.data.toString())
    }

    @Test
    fun resolvedInlineImageUsesAttachmentActions() {
        val attachmentUri = Uri.parse("content://test/inline-image")
        val resolver = mock<AttachmentResolver>()
        whenever(resolver.getAttachmentUriForContentId("available-image")).thenReturn(attachmentUri)
        val attachment = AttachmentViewInfo("image/png", "img.png", 3, attachmentUri, true, null, true)
        val callback = mock<AttachmentViewCallback>()
        bindInlineMessage(resolver, callback, listOf(attachment))
        val menu = openMenu("cid:available-image")

        menu.click(R.string.webview_contextmenu_image_view_action)
        menu.click(R.string.webview_contextmenu_image_save_action)

        verify(callback).onViewAttachment(attachment)
        verify(callback).onSaveAttachment(attachment)
    }

    @Test
    fun bodyDispatchDoesNotIndexCidActionsAndMenuUsesLastAddressableRecord() {
        val attachmentUri = Uri.parse("content://test/duplicate-inline-image")
        val resolver = mock<AttachmentResolver>()
        whenever(resolver.getAttachmentUriForContentId("available-image")).thenReturn(attachmentUri)
        val primary = spy(AttachmentViewInfo("image/png", "primary.png", 3, attachmentUri, true, null, true))
        val chosen = spy(AttachmentViewInfo("image/png", "chosen.png", 3, attachmentUri, true, null, true))
        val unavailable = spy(
            AttachmentViewInfo("image/png", "unavailable.png", 3, attachmentUri, true, null, false, isUnavailable = true),
        )
        val callback = mock<AttachmentViewCallback>()

        bindInlineMessage(resolver, callback, listOf(primary), listOf(chosen, unavailable))

        verify(primary, never()).isUnavailable
        verify(chosen, never()).isUnavailable
        verify(unavailable, never()).isUnavailable
        val menu = openMenu("cid:available-image")
        menu.click(R.string.webview_contextmenu_image_view_action)
        menu.click(R.string.webview_contextmenu_image_save_action)

        verify(callback).onViewAttachment(same(chosen))
        verify(callback).onSaveAttachment(same(chosen))
    }

    @Test
    fun emptyUriCannotOfferCidActionsEvenForAvailableContent() {
        val resolver = mock<AttachmentResolver>()
        whenever(resolver.getAttachmentUriForContentId("available-image")).thenReturn(Uri.EMPTY)
        val attachment = AttachmentViewInfo("image/png", "img.png", 3, Uri.EMPTY, true, null, true)
        val callback = mock<AttachmentViewCallback>()
        bindInlineMessage(resolver, callback, listOf(attachment))
        assertEquals(null, container.contentActionsFor(null, null, "cid:available-image"))
    }

    @Test
    fun linkedDataImageKeepsLinkTitleWithoutUsingImagePayloadAsIntermediateTitle() {
        val imageUrl = reportedImageUrl()
        val linkUrl = "https://example.org/article"
        val menu = openMenu(imageUrl, linkUrl)

        assertEquals(listOf(linkUrl), menu.headings())
        assertTrue(menu.hasAction(R.string.webview_contextmenu_image_copy_action))
        menu.click(R.string.webview_contextmenu_link_copy_action)
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as AndroidClipboardManager
        assertEquals(linkUrl, clipboard.primaryClip!!.getItemAt(0).text.toString())
        menu.click(R.string.webview_contextmenu_image_copy_action)
        assertEquals(imageUrl, clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun emailMenuPreservesLiteralDelimitersWithoutRetargetingTheAddress() {
        val address = "team?tag#one+two@example.invalid"
        val link = "mailto:team%3Ftag%23one%2Btwo@example.invalid?bcc=hidden@example.invalid"
        val menu = checkNotNull(container.contentActionsFor(link, null, null))
        assertEquals(listOf(address), menu.headings())
        menu.click(R.string.webview_contextmenu_email_copy_action)
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as AndroidClipboardManager
        assertEquals(address, clipboard.primaryClip!!.getItemAt(0).text.toString())
        menu.click(R.string.webview_contextmenu_email_send_action)
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(android.net.Uri.fromParts("mailto", address, null), intent.data)
    }

    @Test
    fun plainDocumentContentLeavesNativeTextSelectionAvailable() {
        assertEquals(null, container.contentActionsFor(null, null, null))
    }

    private fun bindInlineMessage(
        resolver: AttachmentResolver,
        callback: AttachmentViewCallback,
        attachments: List<AttachmentViewInfo>,
        extraAttachments: List<AttachmentViewInfo> = emptyList(),
    ) {
        val html = """<html><head></head><body><img src="cid:available-image"></body></html>"""
        val info = MessageViewInfo(
            mock(), false, null, null, false, html, null, attachments, null, resolver, null, extraAttachments, null,
        )
        val webView = mock<NativeMessageBodyView>()
        ReflectionHelpers.setField(container, "nativeBody", webView)
        container.displayMessageViewContainer(
            messageViewInfo = info,
            renderPlainFormat = false,
            allowRemotePictures = { error("A CID reference does not need remote images") },
            hideUnsignedTextDivider = false,
            attachmentCallback = callback,
            messageReaderViewModel = mock(),
        )
        verify(webView).display(eq(html), same(resolver), any(), eq(false), any())
    }

    private fun openMenu(imageUrl: String, linkUrl: String? = null): Menu =
        checkNotNull(container.contentActionsFor(linkUrl, null, imageUrl))

    private fun reportedImageUrl(): String {
        val resource = checkNotNull(javaClass.getResourceAsStream("/issue8532/crashme.eml.gz"))
        val message = GZIPInputStream(resource).bufferedReader(Charsets.UTF_8).use { it.readText() }
        return checkNotNull(Regex("<img\\s+[^>]*src=\"([^\"]+)\"").find(message)).groupValues[1]
    }

    private fun Menu.headings(): List<String> =
        (0 until size()).map(::getItem).filterNot(MenuItem::isEnabled).map { it.title.toString() }

    private fun Menu.hasAction(title: Int): Boolean = action(title) != null

    private fun Menu.click(title: Int) {
        assertTrue(performIdentifierAction(checkNotNull(action(title)).itemId, Menu.FLAG_PERFORM_NO_CLOSE))
    }

    private fun Menu.action(title: Int): MenuItem? {
        val label = activity.getString(title)
        return (0 until size()).map(::getItem).find { it.isEnabled && it.title == label }
    }
}
