package app.smallthings.email.core.ui.theme.api

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.provider.Settings
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotEqualTo
import assertk.assertions.isTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.animation.ColorTransition
import smallthingz.ui.animation.view.ViewColorTransition
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.unit.Density
import java.time.Duration
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeStatusButtonContrastTest {
    @get:Rule val visibleWindow = RobolectricVisibleWindowRule()

    @Test fun interruptedOpaqueDisabledStatusKeepsReadableLabelAndIcon() = exercise(0xffe0e0e0.toInt())

    @Test fun interruptedTranslucentDisabledStatusKeepsIntentionalInk() = exercise(0x33ffffff)

    private fun exercise(targetInk: Int) {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { controller ->
            controller.windowFocusChanged(true)
            val activity = controller.get()
            val resolver = activity.contentResolver
            val key = Settings.Global.ANIMATOR_DURATION_SCALE
            val previous = Settings.Global.getString(resolver, key)
            val scale = ValueAnimator.getDurationScale()
            val oldDelay = ShadowChoreographer.getFrameDelay()
            val wasPaused = ShadowChoreographer.isPaused()
            try {
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                ShadowChoreographer.setPaused(true)
                Settings.Global.putFloat(resolver, key, 1f)
                shadowOf(Looper.getMainLooper()).idle()
                assertThat(ValueAnimator.areAnimatorsEnabled()).isTrue()
                val ui = activity.reverbUiEnvironment()
                var clicks = 0
                NativeMaterialButtonView(activity, ui.appearance.buttons.filled,
                    Density(1f, 2f), ui.fontResolver) { clicks++ }.use { button ->
                    val root = FrameLayout(activity).apply {
                        isFocusableInTouchMode = true
                        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        addView(button, FrameLayout.LayoutParams(240, 64))
                    }
                    activity.setContentView(root)
                    root.requestFocus()
                    assertThat(button.isAttachedToWindow && button.isShown).isTrue()
                    assertThat(button.hasFocus()).isFalse()
                    val icon = ColorDrawable(Color.WHITE)
                    button.setLeadingIcon(icon)
                    button.bind("Idle", false, Color.BLACK, 0x33ffffff)
                    assertThat(drawInk(button, icon)).isEqualTo(0xff333333.toInt())

                    button.bind("Working", true, Color.BLACK, Color.WHITE)
                    val motion = ReflectionHelpers.getField<ViewColorTransition>(button, "colorMotion")
                    val clock = ReflectionHelpers.getField<ColorTransition>(motion, "state")
                    assertThat(clock.running, name = "The attached button must be animating").isTrue()
                    // Retarget uses max(System.nanoTime(), lastFrame). Keep raster time outside the
                    // sample, using the same retained frame callback and scale as the production view.
                    val epoch = Long.MAX_VALUE / 2
                    ReflectionHelpers.setField(clock, "lastFrame", epoch)
                    fun frame(ms: Long) {
                        Choreographer.getInstance().removeFrameCallback(motion)
                        motion.doFrame(epoch + ms * 1_000_000L)
                    }
                    frame(32)
                    val interrupted = motion.color(1)
                    assertThat(Color.alpha(interrupted) in 52..254).isTrue()
                    assertThat(ColorUtils.calculateContrast(interrupted, Color.BLACK) < 4.5).isTrue()
                    assertThat(ColorUtils.calculateContrast(drawInk(button, icon), Color.BLACK) >= 4.5).isTrue()

                    button.bind("Stopping", false, Color.BLACK, targetInk)
                    assertThat(button.isEnabled).isFalse()
                    assertThat(button.isFocusable).isFalse()
                    assertThat(motion.isInterpolating, name = "Sample the first paint before any new frame").isFalse()
                    assertThat(motion.color(1)).isEqualTo(interrupted)
                    for (ms in listOf(0L, 8L, 40L, 80L, 120L, 160L)) {
                        if (ms > 0) frame(32 + ms)
                        val ink = drawInk(button, icon)
                        if (Color.alpha(targetInk) == 255) {
                            val contrast = ColorUtils.calculateContrast(ink, Color.BLACK)
                            assertThat(contrast >= 4.5, name = "Opaque disabled label and icon at ${ms}ms have contrast $contrast").isTrue()
                        } else {
                            // Skia and ColorUtils can round a composited channel one unit apart.
                            val expected = ColorUtils.compositeColors(motion.color(1), Color.BLACK)
                            assertThat(abs(Color.red(ink) - Color.red(expected)) <= 1 &&
                                abs(Color.green(ink) - Color.green(expected)) <= 1 &&
                                abs(Color.blue(ink) - Color.blue(expected)) <= 1, name = "Expected translucent composite %08x at ${ms}ms, drew %08x".format(expected, ink)).isTrue()
                        }
                    }
                    assertThat(clock.running).isFalse()
                    assertThat(drawInk(button, icon)).isEqualTo(ColorUtils.compositeColors(targetInk, Color.BLACK))
                    assertThat(clicks).isEqualTo(0)
                }
            } finally {
                try {
                    Settings.Global.putFloat(resolver, key, scale)
                    Settings.Global.putString(resolver, key, previous)
                    shadowOf(Looper.getMainLooper()).idle()
                } finally {
                    ShadowChoreographer.setFrameDelay(oldDelay)
                    ShadowChoreographer.setPaused(wasPaused)
                }
            }
        }
    }

    /** Return the composited center of the real leading icon, witnessed in the rendered label too. */
    private fun drawInk(button: NativeMaterialButtonView, icon: ColorDrawable): Int {
        button.measure(View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY))
        button.layout(0, 0, button.measuredWidth, button.measuredHeight)
        val bitmap = Bitmap.createBitmap(button.width, button.height, Bitmap.Config.ARGB_8888)
        try {
            button.draw(Canvas(bitmap))
            assertThat(bitmap.getPixel(button.width / 2, 4), name = "Rendered backing").isEqualTo(Color.BLACK)
            val label = button.label
            val content = label.parent as View
            assertThat(icon.bounds.isEmpty).isFalse()
            val ink = bitmap.getPixel(content.left + icon.bounds.centerX(), content.top + icon.bounds.centerY())
            assertThat(ink, name = "The icon must paint over its backing").isNotEqualTo(Color.BLACK)
            val pixels = IntArray(label.width * label.height)
            bitmap.getPixels(pixels, 0, label.width, content.left + label.left,
                content.top + label.top, label.width, label.height)
            assertThat(pixels.any { it == ink }, name = "The rendered label must contain the actual icon ink").isTrue()
            return ink
        } finally {
            bitmap.recycle()
        }
    }
}
