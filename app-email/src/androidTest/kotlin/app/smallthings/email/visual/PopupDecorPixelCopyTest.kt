package app.smallthings.email.visual

import android.content.ComponentName
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.PopupWindow
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PopupDecorPixelCopyTest {
    @Test
    fun popupCopyMatchesAllFourDecorCornersWithAndWithoutElevation() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualFixture") == "popup-decor-pixelcopy")
        check(args.getString("visualCapture") == "true" && args.getString("visualDisplayIsolation") == "private-own-focus")
        val ins = InstrumentationRegistry.getInstrumentation()
        VisualFixtureAdapter.assertEmptyFixture(ins.targetContext)
        IsolatedVisualDisplay.runIfRequested {
            val owner = IsolatedVisualDisplay.startActivity(Intent().apply {
                component = ComponentName(VisualFixtureAdapter.expectedPackage, "app.smallthings.email.visual.VisualFixtureActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            val capture = WindowCapture(ins) { VisualFixtureAdapter.assertEmptyFixture(ins.targetContext) }
            for (lift in listOf(0f, 16f)) {
                val colors = intArrayOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
                val pattern = capture.onMain {
                    object : View(owner) {
                        private val paint = Paint()
                        override fun onDraw(canvas: Canvas) {
                            canvas.drawColor(Color.BLACK)
                            for (i in colors.indices) {
                                val x = if ((i and 1) == 0) 0f else width - 8f
                                val y = if (i < 2) 0f else height - 8f
                                paint.color = colors[i]
                                canvas.drawRect(x, y, x + 8f, y + 8f, paint)
                            }
                        }
                    }
                }
                val popup = capture.onMain {
                    PopupWindow(pattern, 160, 128, true).apply {
                        setBackgroundDrawable(ColorDrawable(Color.BLACK))
                        elevation = lift
                        animationStyle = 0
                        showAtLocation(owner.window.decorView, Gravity.CENTER, 0, 0)
                    }
                }
                try {
                    val deadline = SystemClock.uptimeMillis() + 5000
                    while (!capture.onMain { pattern.isLaidOut && pattern.hasWindowFocus() }) {
                        check(SystemClock.uptimeMillis() < deadline) { "Owned popup never gained focus" }
                        SystemClock.sleep(20)
                    }
                    val decor = capture.onMain {
                        val root = pattern.rootView
                        val attributes = root.layoutParams as WindowManager.LayoutParams
                        check(root !== owner.window.decorView && attributes.token == owner.window.decorView.applicationWindowToken)
                        check(checkNotNull(root.display).displayId == checkNotNull(owner.window.decorView.display).displayId)
                        assertEquals(160, root.width)
                        assertEquals(128, root.height)
                        val position = IntArray(2).also(pattern::getLocationInWindow)
                        check(position.contentEquals(intArrayOf(0, 0)) && pattern.width == root.width && pattern.height == root.height)
                        root
                    }
                    // Compare against the public default request on this same window.
                    val status = AtomicInteger(PixelCopy.ERROR_UNKNOWN)
                    val uncroppedSize = AtomicReference<Pair<Int, Int>?>(null)
                    val done = CountDownLatch(1)
                    capture.onMain {
                        val request = PixelCopy.Request.Builder.ofWindow(decor).build()
                        PixelCopy.request(request, owner.mainExecutor) { result ->
                            try {
                                status.set(result.status)
                                if (result.status == PixelCopy.SUCCESS) {
                                    val raw = result.bitmap
                                    try {
                                        uncroppedSize.set(raw.width to raw.height)
                                    } finally {
                                        raw.recycle()
                                    }
                                }
                            } finally {
                                done.countDown()
                            }
                        }
                    }
                    check(done.await(5, TimeUnit.SECONDS)) { "Uncropped popup control timed out" }
                    assertEquals(PixelCopy.SUCCESS, status.get())
                    val (rawWidth, rawHeight) = checkNotNull(uncroppedSize.get())
                    if (lift == 0f) {
                        assertEquals(160, rawWidth)
                        assertEquals(128, rawHeight)
                    } else {
                        check(rawWidth > 160 && rawHeight > 128) {
                            "Elevated popup control lacks excess surface pixels: ${rawWidth}x${rawHeight}"
                        }
                    }
                    val file = capture.captureViewWindow(owner, decor, "popup-decor-pixelcopy-${lift.toInt()}")
                    val image = checkNotNull(BitmapFactory.decodeFile(file.absolutePath))
                    try {
                        assertEquals(160, image.width)
                        assertEquals(128, image.height)
                        for (i in colors.indices) {
                            val x = if ((i and 1) == 0) 3 else image.width - 4
                            val y = if (i < 2) 3 else image.height - 4
                            assertEquals(colors[i], image.getPixel(x, y))
                        }
                        assertEquals(Color.BLACK, image.getPixel(image.width / 2, image.height / 2))
                    } finally {
                        image.recycle()
                    }
                } finally {
                    capture.onMain { popup.dismiss() }
                }
            }
        }
    }
}
