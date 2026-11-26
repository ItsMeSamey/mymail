package smallthingz.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeRoundedParentDrawHostTest {
    @Test
    fun detachedParentDrawingBackgroundlessSurfacePreservesCircle() {
        val context = RuntimeEnvironment.getApplication()

        fun render(surface: FrameLayout, throughParent: Boolean, rounded: Boolean) {
            assertNull(surface.background)
            val payload = View(context).apply { setBackgroundColor(Color.MAGENTA) }
            surface.addView(payload, FrameLayout.LayoutParams(64, 64))
            val root = if (throughParent) FrameLayout(context).apply {
                addView(surface, FrameLayout.LayoutParams(64, 64))
            } else surface
            val exact = View.MeasureSpec.makeMeasureSpec(64, View.MeasureSpec.EXACTLY)
            root.measure(exact, exact)
            root.layout(0, 0, 64, 64)
            assertFalse(surface.isAttachedToWindow)

            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.CYAN)
                root.draw(Canvas(bitmap))
                for ((x, y) in listOf(32 to 32, 3 to 32, 60 to 32, 32 to 3, 32 to 60)) {
                    assertEquals("Payload at ($x,$y)", Color.MAGENTA, bitmap.getPixel(x, y))
                }
                val corner = if (rounded) Color.CYAN else Color.MAGENTA
                for ((x, y) in listOf(3 to 3, 60 to 3, 3 to 60, 60 to 60)) {
                    assertEquals("Corner at ($x,$y), throughParent=$throughParent rounded=$rounded",
                        corner, bitmap.getPixel(x, y))
                }
            } finally {
                bitmap.recycle()
            }
        }

        render(FrameLayout(context), throughParent = true, rounded = false)
        render(NativeRoundedClipLayout(context), throughParent = false, rounded = true)
        render(NativeRoundedClipLayout(context), throughParent = true, rounded = true)
    }
}
