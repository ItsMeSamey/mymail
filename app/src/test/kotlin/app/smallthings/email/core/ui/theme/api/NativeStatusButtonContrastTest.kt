package app.smallthings.email.core.ui.theme.api

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.advancePausedFrames
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.smallthingz.ui.MaterialActionButton
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeStatusButtonContrastTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun interruptedOpaqueDisabledStatusKeepsReadableLabelAndIcon() = exercise(0xffe0e0e0.toInt())
    @Test fun interruptedTranslucentDisabledStatusKeepsIntentionalInk() = exercise(0x33ffffff)

    private fun exercise(targetInk: Int) {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            val activity = controller.get()
            controller.windowFocusChanged(true)
            val root = FrameLayout(activity).apply {
                isFocusableInTouchMode = true
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                setBackgroundColor(Color.BLACK)
            }
            activity.setContentView(root)
            root.requestFocus()
            var clicks = 0
            MaterialActionButton(activity, MaterialActionButton.Role.STATUS_TEXT) { clicks++ }.use { button ->
                val icon = ColorDrawable(Color.WHITE)
                button.setLeadingIcon(icon)
                button.bindStatus("Idle", true, 0x33ffffff)
                button.isEnabled = false
                root.addView(button, FrameLayout.LayoutParams(240, 64))
                advancePausedFrames(240)
                assertEquals(0xff333333.toInt(), rasterInk(button, icon))

                button.bindStatus("Working", true, Color.WHITE)
                advancePausedFrames(32)
                assertTrue(ColorUtils.calculateContrast(rasterInk(button, icon), Color.BLACK) >= 4.5)
                button.bindStatus("Stopping", true, targetInk)
                button.isEnabled = false
                assertFalse(button.isFocusable)
                assertFalse(button.createAccessibilityNodeInfo().isEnabled)
                assertFalse(button.performClick())
                val samples = listOf(0L, 8L, 32L, 40L, 40L, 40L).map { interval ->
                    advancePausedFrames(interval)
                    rasterInk(button, icon)
                }
                if (Color.alpha(targetInk) == 255) {
                    assertTrue(samples.all { ColorUtils.calculateContrast(it, Color.BLACK) >= 4.5 })
                } else {
                    assertTrue(samples.all { Color.red(it) in 50..255 })
                    // A translucent target fades toward its own composite without flashing brighter.
                    assertTrue(samples.zipWithNext().all { (before, after) ->
                        Color.red(after) <= Color.red(before) + 1
                    })
                }
                // Remounting also retires the old animation and must paint the supplied endpoint.
                root.removeView(button)
                root.addView(button, FrameLayout.LayoutParams(240, 64))
                assertEquals(ColorUtils.compositeColors(targetInk, Color.BLACK), rasterInk(button, icon))
                assertEquals(0, clicks)
            }
        }
    }

    private fun rasterInk(button: MaterialActionButton, icon: ColorDrawable): Int {
        button.measure(View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY))
        button.layout(0, 0, button.measuredWidth, button.measuredHeight)
        val image = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.BLACK)
            button.draw(Canvas(image))
            val caption = button.getChildAt(0)
            val ink = image.getPixel(caption.left + icon.bounds.width() / 2, caption.top + caption.height / 2)
            assertNotEquals(Color.BLACK, ink)
            val textStart = caption.left + icon.bounds.width()
            assertTrue("The rendered label and leading icon must use the same ink",
                (textStart until caption.right).any { x -> (caption.top until caption.bottom).any { y ->
                    val pixel = image.getPixel(x, y)
                    abs(Color.red(pixel) - Color.red(ink)) <= 1 && abs(Color.green(pixel) - Color.green(ink)) <= 1 &&
                        abs(Color.blue(pixel) - Color.blue(ink)) <= 1
                } })
            return ink
        } finally {
            image.recycle()
        }
    }
}
