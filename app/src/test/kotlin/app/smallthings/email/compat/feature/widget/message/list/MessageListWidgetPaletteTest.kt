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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 30])
class MessageListWidgetPaletteTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `real RemoteViews keeps account data and selector transparency while using native roles`() {
        val colors = context.messageListWidgetPalette()
        val accountColor = 0xff13579b.toInt()
        val views = RemoteViews(context.packageName, R.layout.message_list_widget_list_item).apply {
            setInt(R.id.chip, "setBackgroundColor", accountColor)
            setTextViewText(R.id.thread_count, "3")
            bindMessageListWidgetRow(colors, isRead = false)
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
    fun `read text remains distinct and loading has canonical support and surface roles`() {
        val colors = context.messageListWidgetPalette()
        val row = RemoteViews(context.packageName, R.layout.message_list_widget_list_item).apply {
            bindMessageListWidgetRow(colors, isRead = true)
        }.apply(context, FrameLayout(context))
        assertEquals(colors.onSurfaceVariant, row.findViewById<TextView>(R.id.sender).currentTextColor)
        val loading = MessageListRemoteViewFactory(context).getLoadingView()
            .apply(context, FrameLayout(context)) as TextView
        assertEquals(colors.onSurfaceVariant, loading.currentTextColor)
        assertEquals(colors.surface, (loading.background as ColorDrawable).color)
    }
}
