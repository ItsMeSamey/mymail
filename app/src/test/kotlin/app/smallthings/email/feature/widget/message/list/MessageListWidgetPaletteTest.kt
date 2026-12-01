package app.smallthings.email.feature.widget.message.list

import app.smallthings.email.android.R

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ProgressBar
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import smallthingz.ui.components.NativeUiAppearance

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 30])
class MessageListWidgetPaletteTest {
    @Test
    @Config(qualifiers = "notnight")
    fun `light RemoteViews use library roles including XML-only pre31 tints`() {
        assertPalette(darkTheme = false)
    }

    @Test
    @Config(qualifiers = "night")
    fun `dark RemoteViews use library roles including XML-only pre31 tints`() {
        assertPalette(darkTheme = true)
    }

    private fun assertPalette(darkTheme: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val colors = NativeUiAppearance.Default.resolveColorScheme(context, darkTheme)
        val palette = MessageListWidgetPalette(context)
        val widget = RemoteViews(context.packageName, R.layout.native_message_widget).apply {
            palette.bindWidget(this)
        }.apply(context, null)
        val row = RemoteViews(context.packageName, R.layout.native_message_widget_item).apply {
            palette.bindItem(this)
        }.apply(context, null)
        val loading = RemoteViews(context.packageName, R.layout.native_message_widget_loading).apply {
            palette.bindLoading(this)
        }.apply(context, null)

        assertEquals(colors.surface, widget.fill(R.id.native_message_widget_surface))
        assertEquals(colors.primaryContainer, widget.fill(R.id.native_message_widget_header))
        assertEquals(colors.surface, widget.fill(R.id.native_message_widget_list))
        assertEquals(colors.surface, widget.fill(R.id.native_message_widget_empty))
        assertEquals(colors.onPrimaryContainer, widget.textColor(R.id.native_message_widget_title))
        assertEquals(null, row.background)
        assertEquals(colors.outlineVariant, row.fill(R.id.native_message_widget_separator))
        assertEquals(colors.onSurface, row.textColor(R.id.native_message_widget_subject))
        assertEquals(colors.onSurfaceVariant, row.textColor(R.id.native_message_widget_preview))
        assertEquals(colors.onSurfaceVariant, row.textColor(R.id.native_message_widget_date))
        assertEquals(colors.surface, loading.fill(R.id.native_message_widget_loading_surface))

        // These two values must come from the explicitly themed XML on SDK 28 and 30:
        // RemoteViews has no public ColorStateList setter until SDK 31.
        val count = row.findViewById<TextView>(R.id.native_message_widget_thread_count)
        assertEquals(colors.primaryContainer, (count.background as GradientDrawable).color?.defaultColor)
        assertEquals(colors.onPrimaryContainer, count.currentTextColor)
        val progress = loading.findViewById<ProgressBar>(R.id.native_message_widget_progress)
        assertEquals(colors.primary, progress.indeterminateTintList?.defaultColor)
        assertEquals(true, progress.isIndeterminate)
    }

    private fun View.fill(id: Int): Int =
        (findViewById<View>(id).background as ColorDrawable).color

    private fun View.textColor(id: Int): Int =
        findViewById<TextView>(id).currentTextColor
}
