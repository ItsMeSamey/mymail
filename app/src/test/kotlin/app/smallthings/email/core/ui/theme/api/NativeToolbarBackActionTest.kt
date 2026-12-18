package app.smallthings.email.core.ui.theme.api

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import app.smallthings.email.core.android.testing.advancePausedFrames
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.graphics.Paint

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [28], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeToolbarBackActionTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun backArrowMatchesTheSourceVectorInBothWindowThemesAndDirections() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            controller.windowFocusChanged(true)
            val activity = controller.get()
            val root = FrameLayout(activity).apply { isFocusableInTouchMode = true }
            activity.setContentView(root)
            root.requestFocus()
            val focusDifferences = mutableListOf<String>()
            for (dark in listOf(false, true)) {
                val window = ContextThemeWrapper(activity, if (dark) AppCompatR.style.Theme_AppCompat
                    else AppCompatR.style.Theme_AppCompat_Light)
                // API 28 uses the fallback on-surface roles. Compare an independently drawn
                // resource at the mdpi reference bounds, including the centered odd-size rounding.
                val ink = if (dark) 0xffe6e0e9.toInt() else 0xff1d1b20.toInt()
                val background = if (dark) Color.BLACK else Color.WHITE
                var ltr: IntArray? = null
                for (rtl in listOf(false, true)) {
                    val direction = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    root.layoutDirection = direction
                    fun expected(focus: Boolean): IntArray {
                        val image = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
                        return try {
                            val canvas = Canvas(image)
                            canvas.drawColor(background)
                            requireNotNull(window.getDrawable(R.drawable.ic_arrow_back)).mutate().apply {
                                setTint(ink)
                                layoutDirection = direction
                                setBounds(13, 13, 36, 36)
                                draw(canvas)
                            }
                            if (focus) {
                                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG or Paint.FILTER_BITMAP_FLAG)
                                paint.color = (ink and 0x00ffffff) or 0x1a000000
                                canvas.drawCircle(24f, 24f, 44f, paint)
                            }
                            IntArray(48 * 48).also { image.getPixels(it, 0, 48, 0, 0, 48, 48) }
                        } finally { image.recycle() }
                    }
                    val referencePixels = expected(false)
                    val referenceFocus = expected(true)
                    assertNotEquals("reference focus must be visible", referencePixels[0], referenceFocus[0])
                    val action = NativeToolbarBackAction(window, "Back")
                    action.bind {}
                    val pixels = rest(root, action, background)
                    assertTrue("painted solid ink", pixels.count { it == ink } > 20)
                    assertEquals(background, pixels[0])
                    assertArrayEquals("dark=$dark rtl=$rtl", referencePixels, pixels)
                    val currentFocus = focused(action, action, background)
                    val differences = referenceFocus.indices.filter { referenceFocus[it] != currentFocus[it] }
                    if (differences.isNotEmpty()) {
                        val first = differences.first()
                        focusDifferences += "dark=$dark rtl=$rtl, pixels=${differences.size}, " +
                            "source=${referenceFocus[first].toUInt().toString(16)}, mounted=${currentFocus[first].toUInt().toString(16)}"
                    }
                    if (rtl) assertFalse("arrow paint must turn", requireNotNull(ltr).contentEquals(pixels))
                    else ltr = pixels
                }
            }
            assertTrue(focusDifferences.joinToString(), focusDifferences.isEmpty())
        }
    }

    @Test fun fullButtonReceivesOneClickAndRetiresPendingInput() {
        withReducedMotion {
            Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
                controller.windowFocusChanged(true)
                val activity = controller.get()
                val window = ContextThemeWrapper(activity, AppCompatR.style.Theme_AppCompat_Light)
                val root = FrameLayout(activity).apply { isFocusableInTouchMode = true }
                activity.setContentView(root)
                root.requestFocus()
                val action = NativeToolbarBackAction(window, "Return to settings")
                var calls = 0
                fun bind(enabled: Boolean) = action.bind(enabled) { calls++ }
                bind(true)
                val base = rest(root, action, Color.WHITE)
                val node = action.createAccessibilityNodeInfo()
                assertEquals("android.widget.ImageButton", node.className)
                assertEquals("Return to settings", node.contentDescription)
                assertTrue(node.isClickable && node.isFocusable)
                assertEquals(0, node.childCount)
                assertTrue(node.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK))
                assertEquals(48, action.width)
                // A corner far outside the arrow still belongs to the single action.
                fun touch(phase: Int, x: Float = 1f) {
                    val now = SystemClock.uptimeMillis()
                    val event = MotionEvent.obtain(now, now, phase, x, 1f, 0)
                    try { action.dispatchTouchEvent(event) } finally { event.recycle() }
                    shadowOf(Looper.getMainLooper()).idle()
                }
                touch(MotionEvent.ACTION_DOWN)
                assertTrue(action.isPressed)
                assertNotEquals("stationary pressed highlight", base[0], snapshot(action, Color.WHITE)[0])
                touch(MotionEvent.ACTION_UP)
                assertEquals(1, calls)
                touch(MotionEvent.ACTION_DOWN)
                bind(false)
                bind(true)
                touch(MotionEvent.ACTION_UP)
                touch(MotionEvent.ACTION_DOWN)
                touch(MotionEvent.ACTION_MOVE, action.width + 1f)
                touch(MotionEvent.ACTION_UP)
                assertEquals(1, calls)
                action.isFocusableInTouchMode = true
                assertTrue(action.requestFocus())
                assertNotEquals("keyboard focus highlight", base[0], snapshot(action, Color.WHITE)[0])
                for (code in listOf(KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER)) {
                    assertTrue(action.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
                    assertTrue(action.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)))
                }
                assertEquals(4, calls)
                assertTrue(action.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
                assertEquals(5, calls)
                bind(false)
                assertFalse(action.performClick())
                assertFalse(action.isFocusable)
                assertEquals(5, calls)
            }
        }
    }

    @Test @Config(qualifiers = "hdpi")
    fun compactAndReassignedSlotsUseTheActualVectorInPhysicalPixels() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            val context = ContextThemeWrapper(controller.get(), AppCompatR.style.Theme_AppCompat_Light)
            assertEquals(1.5f, context.resources.displayMetrics.density, 0f)
            val action = NativeToolbarBackAction(context, "Back")
            controller.get().setContentView(action)
            action.bind {}
            fun checkBounds(widthSpec: Int, heightSpec: Int, expected: List<Int>) {
                action.measure(widthSpec, heightSpec)
                action.layout(0, 0, action.measuredWidth, action.measuredHeight)
                assertEquals(expected, listOf(action.width, action.height, action.paddingLeft, action.paddingTop,
                    action.width - action.paddingRight, action.height - action.paddingBottom))
            }
            checkBounds(0, 0, listOf(72, 72, 19, 19, 54, 54))
            checkBounds(View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(13, View.MeasureSpec.AT_MOST), listOf(80, 13, 23, 0, 58, 13))
            checkBounds(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.EXACTLY), listOf(0, 0, 0, 0, 0, 0))
        }
    }

    private fun focused(target: View, painted: View, background: Int): IntArray {
        target.isFocusableInTouchMode = true
        assertTrue(target.requestFocus())
        advancePausedFrames(160)
        return snapshot(painted, background)
    }

    private fun rest(parent: FrameLayout, view: View, color: Int): IntArray {
        parent.removeAllViews()
        parent.addView(view, FrameLayout.LayoutParams(-2, -2))
        parent.requestFocus()
        val space = View.MeasureSpec.makeMeasureSpec(128, View.MeasureSpec.EXACTLY)
        parent.measure(space, space)
        parent.layout(0, 0, 128, 128)
        assertTrue(view.isShown && view.isAttachedToWindow)
        val target = (48 * view.resources.displayMetrics.density).roundToInt()
        assertEquals(target, view.width)
        assertEquals(target, view.height)
        return snapshot(view, color)
    }

    private fun snapshot(view: View, background: Int): IntArray {
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(image)
            canvas.drawColor(background)
            view.draw(canvas)
            IntArray(view.width * view.height).also {
                image.getPixels(it, 0, view.width, 0, 0, view.width, view.height)
            }
        } finally {
            image.recycle()
        }
    }

    private fun withReducedMotion(work: () -> Unit) {
        val setter = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
        val previous = ValueAnimator.getDurationScale()
        try {
            setter.invoke(null, 0f)
            assertFalse(ValueAnimator.areAnimatorsEnabled())
            work()
        } finally {
            setter.invoke(null, previous)
        }
    }
}
