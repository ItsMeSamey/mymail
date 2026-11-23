package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.content.ClipboardManager as AndroidClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Message
import android.view.ContextMenu
import android.view.MenuItem
import android.webkit.WebView
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.legacy.helper.ClipboardManager
import app.smallthings.email.legacy.ui.R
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
import org.mockito.kotlin.mock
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
            modules(module { single { ClipboardManager(activity) } })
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

        assertEquals(listOf(R.string.webview_contextmenu_image_title), menu.headers)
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

        assertEquals(listOf(R.string.webview_contextmenu_image_title), menu.headers)
    }

    @Test
    fun ordinaryRemoteImageRetainsAddressTitleAndDownloadAction() {
        val imageUrl = "https://example.org/image.jpg"
        val menu = openMenu(imageUrl)

        assertEquals(listOf(imageUrl), menu.headers)
        assertTrue(menu.hasAction(R.string.webview_contextmenu_image_download_action))
    }

    @Test
    fun linkedDataImageKeepsLinkTitleWithoutUsingImagePayloadAsIntermediateTitle() {
        val imageUrl = reportedImageUrl()
        val linkUrl = "https://example.org/article"
        val menu = openMenu(imageUrl, linkUrl)

        assertEquals(listOf(R.string.webview_contextmenu_image_title, linkUrl), menu.headers)
        menu.click(R.string.webview_contextmenu_link_copy_action)
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as AndroidClipboardManager
        assertEquals(linkUrl, clipboard.primaryClip!!.getItemAt(0).text.toString())
        menu.click(R.string.webview_contextmenu_image_copy_action)
        assertEquals(imageUrl, clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    private fun openMenu(imageUrl: String, linkUrl: String? = null): RecordedMenu {
        val hitResult = mock<WebView.HitTestResult>()
        whenever(hitResult.type).thenReturn(
            if (linkUrl == null) WebView.HitTestResult.IMAGE_TYPE else WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
        )
        whenever(hitResult.extra).thenReturn(imageUrl)
        val webView = mock<WebView>()
        whenever(webView.hitTestResult).thenReturn(hitResult)
        doAnswer {
            it.getArgument<Message>(0).data.putString("url", linkUrl)
            null
        }.whenever(webView).requestFocusNodeHref(any())
        val menu = RecordedMenu()
        container.onCreateContextMenu(menu.value, webView, null)
        return menu
    }

    private fun reportedImageUrl(): String {
        val resource = checkNotNull(javaClass.getResourceAsStream("/issue8532/crashme.eml.gz"))
        val message = GZIPInputStream(resource).bufferedReader(Charsets.UTF_8).use { it.readText() }
        return checkNotNull(Regex("<img\\s+[^>]*src=\"([^\"]+)\"").find(message)).groupValues[1]
    }

    private inner class RecordedMenu {
        val value: ContextMenu = mock()
        val headers = mutableListOf<Any>()
        private val items = mutableMapOf<String, MenuItem>()
        private val listeners = mutableMapOf<String, MenuItem.OnMenuItemClickListener>()

        init {
            doAnswer {
                headers.add(it.getArgument<Int>(0))
                value
            }.whenever(value).setHeaderTitle(any<Int>())
            doAnswer {
                headers.add(it.getArgument<CharSequence>(0).toString())
                value
            }.whenever(value).setHeaderTitle(any<CharSequence>())
            doAnswer { call ->
                val item: MenuItem = mock()
                val itemId = call.getArgument<Int>(1)
                val title = call.getArgument<CharSequence>(3).toString()
                whenever(item.itemId).thenReturn(itemId)
                doAnswer {
                    listeners[title] = it.getArgument(0)
                    item
                }.whenever(item).setOnMenuItemClickListener(any())
                items[title] = item
                item
            }.whenever(value).add(any(), any(), any(), any<CharSequence>())
        }

        fun hasAction(title: Int): Boolean = items.containsKey(activity.getString(title))

        fun click(title: Int) {
            val label = activity.getString(title)
            assertTrue(listeners.getValue(label).onMenuItemClick(items.getValue(label)))
        }
    }
}
