package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import smallthingz.ui.components.NativeToolbarStyle
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ReverbStartTopBarLayoutTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private class Content(context: Context, private val preferredWidth: Int) : View(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(resolveSize(preferredWidth, widthMeasureSpec), resolveSize(48, heightMeasureSpec))
        }
    }

    private fun layout(bar: View, width: Int = 480) {
        bar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST))
        bar.layout(0, 0, bar.measuredWidth, bar.measuredHeight)
    }

    @Test
    fun titleFollowsNavigationInsteadOfCenteringAndMirrorsAtRuntime() {
        val nav = Content(context, 48)
        val title = Content(context, 80)
        val actions = Content(context, 144)
        val style = NativeToolbarStyle.Default
        val gap = style.centeredPaddingDp.roundToInt()
        val bar = ReverbStartTopBarLayout(context, 1f, nav, title, actions, style)
        layout(bar)
        assertEquals(maxOf(style.centeredTitleStartDp.roundToInt(), nav.right + gap), title.left)
        assertTrue(title.right <= actions.left - gap)
        bar.layoutDirection = View.LAYOUT_DIRECTION_RTL
        layout(bar)
        assertEquals(nav.left - gap, title.right)
        assertTrue(title.left >= actions.right + gap)
    }

    @Test
    fun absentSlotsUseContentInsetAndRebindingChangesLogicalMetrics() {
        val nav = Content(context, 48).apply { visibility = View.GONE }
        val title = Content(context, 80)
        val actions = Content(context, 144).apply { visibility = View.GONE }
        val bar = ReverbStartTopBarLayout(context, 1f, nav, title, actions)
        layout(bar)
        assertEquals(NativeToolbarStyle.Default.centeredTitleStartDp.roundToInt(), title.left)
        val style = NativeToolbarStyle.Default.copy(centeredTitleStartDp = 20f, centeredPaddingDp = 12f)
        bar.bindStartStyle(2f, style)
        bar.layoutDirection = View.LAYOUT_DIRECTION_RTL
        layout(bar)
        assertEquals(bar.width - 40, title.right)
        nav.visibility = View.VISIBLE
        actions.visibility = View.VISIBLE
        layout(bar)
        assertEquals(nav.left - 24, title.right)
        assertTrue(title.left >= actions.right + 24)
    }

    @Test
    fun largeHeadingIsConstrainedBeforeItCanCollideWithActions() {
        val nav = Content(context, 48)
        val title = Content(context, 2000)
        val actions = Content(context, 144)
        val bar = ReverbStartTopBarLayout(context, 1f, nav, title, actions)
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            bar.layoutDirection = direction
            layout(bar, 280)
            assertTrue(title.width < 2000)
            if (direction == View.LAYOUT_DIRECTION_LTR) {
                assertTrue(title.left >= nav.right)
                assertTrue(title.right <= actions.left)
            } else {
                assertTrue(title.right <= nav.left)
                assertTrue(title.left >= actions.right)
            }
            layout(bar, 100)
            assertEquals(0, title.width)
            assertTrue(title.left >= 0 && title.right <= bar.width)
        }
    }
}
