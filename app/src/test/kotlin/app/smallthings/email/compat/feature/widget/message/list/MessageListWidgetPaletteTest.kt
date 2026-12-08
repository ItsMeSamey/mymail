package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.android.R

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 30])
class MessageListWidgetPaletteTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun presentation(isRead: Boolean) = WidgetRowPresentation.project(
        senderAboveSubject = false, isRead = isRead, hasAttachments = false, threadCount = 1, hasSubject = true,
    )

    @Test
    @Config(qualifiers = "notnight")
    fun `light widget uses shared colors and pre31 badge tint`() = assertWidgetPalette(darkTheme = false)

    @Test
    @Config(qualifiers = "night")
    fun `dark widget uses shared colors and pre31 badge tint`() = assertWidgetPalette(darkTheme = true)

    private fun assertWidgetPalette(darkTheme: Boolean) {
        val expected = context.nativeSemanticPalette(darkTheme)
        val colors = context.messageListWidgetPalette()
        val widget = RemoteViews(context.packageName, R.layout.message_list_widget_layout).apply {
            bindMessageListWidgetHeader(colors)
        }.apply(context, FrameLayout(context))
        fun fill(id: Int) = (widget.findViewById<View>(id).background as ColorDrawable).color
        assertEquals(expected.surface, fill(R.id.message_list_widget_root))
        assertEquals(expected.surfaceContainerHighest, fill(R.id.top_controls))
        assertEquals(expected.surface, fill(R.id.message_list_widget_empty))
        assertEquals(expected.onSurface, widget.findViewById<TextView>(R.id.folder).currentTextColor)

        val row = RemoteViews(context.packageName, R.layout.message_list_widget_list_item).apply {
            bindMessageListWidgetRow(colors, presentation(isRead = false))
        }.apply(context, FrameLayout(context))
        val badge = row.findViewById<TextView>(R.id.thread_count)
        assertEquals(expected.primaryContainer, badge.backgroundTintList!!.defaultColor)
        assertEquals(expected.onPrimaryContainer, badge.currentTextColor)
    }

    @Test
    fun `real RemoteViews keeps account data and selector transparency while using native roles`() {
        val colors = context.messageListWidgetPalette()
        val accountColor = 0xff13579b.toInt()
        val views = RemoteViews(context.packageName, R.layout.message_list_widget_list_item).apply {
            setInt(R.id.chip, "setBackgroundColor", accountColor)
            setTextViewText(R.id.thread_count, "3")
            bindMessageListWidgetRow(colors, presentation(isRead = false))
        }
        val root = views.apply(context, FrameLayout(context))
        assertNull(root.background)
        assertEquals(accountColor, (root.findViewById<View>(R.id.chip).background as ColorDrawable).color)
        assertEquals(colors.onSurface, root.findViewById<TextView>(R.id.sender).currentTextColor)
        assertEquals(colors.onPrimaryContainer, root.findViewById<TextView>(R.id.thread_count).currentTextColor)
        assertEquals(colors.primaryContainer, root.findViewById<TextView>(R.id.thread_count).backgroundTintList!!.defaultColor)
        assertEquals(colors.outlineVariant, (root.findViewById<View>(R.id.message_list_widget_separator).background as ColorDrawable).color)
    }

    @Test
    fun `launcher reapply and fresh inflation display the same updated read row`() {
        val colors = context.messageListWidgetPalette()
        val parent = FrameLayout(context)
        fun row(isRead: Boolean) = RemoteViews(context.packageName, R.layout.message_list_widget_list_item).apply {
            setTextViewText(R.id.sender, "Sender")
            setInt(R.id.chip, "setBackgroundColor", 0xff864213.toInt())
            bindMessageListWidgetRow(colors, presentation(isRead))
        }
        val original = row(isRead = false).apply(context, parent)
        val update = row(isRead = true)
        update.reapply(context, original)
        val cold = update.apply(context, parent)
        for (actual in listOf(original, cold)) {
            val sender = actual.findViewById<TextView>(R.id.sender)
            assertEquals("Sender", sender.text.toString())
            assertEquals(colors.onSurfaceVariant, sender.currentTextColor)
            assertEquals(0xff864213.toInt(), (actual.findViewById<View>(R.id.chip).background as ColorDrawable).color)
        }
    }

    @Test
    fun `read text remains distinct and loading has canonical support and surface roles`() {
        val colors = context.messageListWidgetPalette()
        val row = RemoteViews(context.packageName, R.layout.message_list_widget_list_item).apply {
            bindMessageListWidgetRow(colors, presentation(isRead = true))
        }.apply(context, FrameLayout(context))
        assertEquals(colors.onSurfaceVariant, row.findViewById<TextView>(R.id.sender).currentTextColor)
        val loading = MessageListRemoteViewFactory(context).getLoadingView()
            .apply(context, FrameLayout(context)) as TextView
        assertEquals(colors.onSurfaceVariant, loading.currentTextColor)
        assertEquals(colors.surface, (loading.background as ColorDrawable).color)
    }
}
