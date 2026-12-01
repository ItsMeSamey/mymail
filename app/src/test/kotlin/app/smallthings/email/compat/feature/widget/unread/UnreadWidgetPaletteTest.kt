package app.smallthings.email.compat.feature.widget.unread

import app.smallthings.email.android.R

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import smallthingz.ui.components.NativeUiAppearance

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 30])
class UnreadWidgetPaletteTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `real RemoteViews retains count visibility and uses canonical dark caption and badge roles`() {
        val colors = NativeUiAppearance.Default.resolveColorScheme(context, darkTheme = true)
        val views = RemoteViews(context.packageName, R.layout.unread_widget_layout).apply {
            setViewVisibility(R.id.unread_count, View.GONE)
            bindUnreadWidgetPalette(context)
        }
        val root = views.apply(context, FrameLayout(context))
        val count = root.findViewById<TextView>(R.id.unread_count)
        assertEquals(View.GONE, count.visibility)
        assertEquals(colors.onError, count.currentTextColor)
        assertEquals(colors.error, count.backgroundTintList!!.defaultColor)
        assertEquals(colors.onSurface, root.findViewById<TextView>(R.id.title).currentTextColor)
    }
}
