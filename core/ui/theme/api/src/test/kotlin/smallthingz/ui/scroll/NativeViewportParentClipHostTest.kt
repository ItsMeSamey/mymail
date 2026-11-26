package smallthingz.ui.scroll

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.widget.FrameLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import smallthingz.ui.platform.AndroidUiDispatcher
import smallthingz.ui.runtime.MonotonicFrameClock
import smallthingz.ui.unit.Density

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeViewportParentClipHostTest {
    @Test
    fun parentDrawClipsScrolledContentVerticallyAndPreservesHorizontalInflation() {
        val context: Context = RuntimeEnvironment.getApplication()
        val frames = AndroidUiDispatcher.Main
        val scope = CoroutineScope(frames)
        val state = NativeVerticalScrollState(30)
        val viewport = NativeVerticalViewport(context, state, Density(1f),
            checkNotNull(frames[MonotonicFrameClock]), scope, NoNested)
        try {
            assertNull(viewport.background)
            val payload = object : View(context) {
                private val ink = Paint().apply { color = Color.MAGENTA }
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    setMeasuredDimension(60, 100)
                }
                override fun onDraw(canvas: Canvas) {
                    canvas.drawRect(-48f, 0f, 108f, 100f, ink)
                }
            }
            viewport.setContent(payload)
            val parent = FrameLayout(context).apply {
                clipChildren = false
                clipToPadding = false
                addView(viewport, FrameLayout.LayoutParams(60, 40).apply {
                    leftMargin = 50
                    topMargin = 40
                })
            }
            parent.measure(View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY))
            parent.layout(0, 0, 160, 120)
            assertEquals(-30, payload.top)
            fun inspect(label: String, draw: (Canvas) -> Unit) {
                val bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.CYAN)
                    draw(Canvas(bitmap))
                    fun checkPixel(x: Int, y: Int, expected: Int) {
                        assertEquals("$label at ($x,$y)", expected, bitmap.getPixel(x, y))
                    }
                    checkPixel(75, 60, Color.MAGENTA)
                    checkPixel(25, 60, Color.MAGENTA)
                    checkPixel(135, 60, Color.MAGENTA)
                    checkPixel(75, 35, Color.CYAN)
                    checkPixel(75, 85, Color.CYAN)
                    checkPixel(15, 60, Color.CYAN)
                    checkPixel(145, 60, Color.CYAN)
                } finally {
                    bitmap.recycle()
                }
            }
            inspect("direct") { canvas ->
                canvas.translate(50f, 40f)
                viewport.draw(canvas)
            }
            inspect("parent") { canvas -> parent.draw(canvas) }
        } finally {
            scope.cancel()
        }
    }

    private object NoNested : NativeVerticalNestedHost {
        override fun preScroll(availableY: Float, source: NativeVerticalScrollSource) = 0f
        override fun postScroll(consumedY: Float, availableY: Float, source: NativeVerticalScrollSource) = 0f
        override suspend fun preFling(availableY: Float) = 0f
        override suspend fun postFling(consumedY: Float, availableY: Float) = 0f
    }
}
