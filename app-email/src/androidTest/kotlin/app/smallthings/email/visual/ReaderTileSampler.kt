package app.smallthings.email.visual

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.view.MessageWebView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.json.JSONObject

/** Diagnostic only. No image is logged, persisted or returned to the caller. */
internal class ReaderTileSampler(
    private val home: MessageHomeActivity,
    private val scroll: ScrollView,
    private val web: MessageWebView,
    private val capture: WindowCapture,
    private val session: HomeOverviewVisualFixtures.Session,
) {
    private val decor = home.window.decorView
    private val identity = capture.onMain { checkNotNull(IsolatedVisualDisplay.snapshot(home, decor)) }
    private val document = capture.onMain { checkNotNull(web.committedReaderDocumentUrl) }
    private val region = capture.onMain {
        val rect = visibleBody()
        check(rect.width() in 100..1024 && rect.height() >= 280)
        Rect(rect.left, rect.centerY() - 128, rect.right, rect.centerY() + 128)
    }
    private lateinit var calibration: ReaderTilePixels.Calibration
    private var stopped = false

    private fun visibleBody(): Rect {
        val visible = Rect()
        check(web.getGlobalVisibleRect(visible))
        // A global visible rect is in root coordinates. PixelCopy's Window rect is window-relative.
        val origin = IntArray(2).also(decor::getLocationInWindow)
        visible.offset(origin[0], origin[1])
        return visible
    }

    private fun verify() {
        session.assertOwnedAccountsOnly()
        check(IsolatedVisualDisplay.snapshot(home, decor) == identity && web.rootView === decor)
        check(web.isShown && web.isAttachedToWindow && web.committedReaderDocumentUrl == document)
        check(generateSequence(web.parent as? View) { it.parent as? View }.any { it === scroll })
        val page = generateSequence(web.parent as? View) { it.parent as? View }.first { it.id == R.id.message_view }
        check(page.findViewById<TextView>(R.id.subject).text.toString() == ReaderTileFixture.subject)
        val visible = visibleBody()
        check(visible.left == region.left && visible.right == region.right && visible.contains(region))
    }

    private fun copy(receive: (Bitmap) -> Unit, complete: (Throwable?) -> Unit) {
        verify()
        val bitmap = Bitmap.createBitmap(region.width(), region.height(), Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(home.window, Rect(region), bitmap, { status ->
                val failure = runCatching {
                    check(!stopped && status == PixelCopy.SUCCESS)
                    verify()
                    receive(bitmap)
                }.exceptionOrNull()
                bitmap.recycle()
                complete(failure)
            }, Handler(Looper.getMainLooper()))
        } catch (error: Throwable) {
            bitmap.recycle()
            throw error
        }
    }

    private fun settled(read: (Bitmap, Int) -> Unit) {
        val done = CountDownLatch(1)
        var failure: Throwable? = null
        capture.onMain {
            val offset = scroll.scrollY
            verify()
            val observer = decor.viewTreeObserver
            check(observer.isAlive && decor.isHardwareAccelerated)
            observer.registerFrameCommitCallback {
                decor.post {
                    try {
                        check(!stopped && scroll.scrollY == offset)
                        copy({ check(scroll.scrollY == offset); read(it, offset) }) { failure = it; done.countDown() }
                    } catch (e: Throwable) { failure = e; done.countDown() }
                }
            }
            decor.invalidate()
        }
        check(done.await(2, TimeUnit.SECONDS)) { "Owned stationary pixel sample timed out" }
        failure?.let { throw it }
    }

    fun calibrate() = settled { image, offset ->
        calibration = ReaderTilePixels.calibrate(image, offset)
        check(ReaderTilePixels.classify(image, calibration, offset, offset).code == 0)
        val stale = offset + (calibration.pitch * 5).toInt()
        check(ReaderTilePixels.classify(image, calibration, stale, stale).code == 2)
        image.eraseColor(Color.WHITE)
        check(ReaderTilePixels.classify(image, calibration, offset, offset).code == 1)
    }

    fun measure(direction: Int, gesture: () -> Unit) {
        val progress = ReaderTileProgress(direction)
        val counts = progress.counts
        var ambiguous = 0
        var attempts = 0
        var pending = false
        var active = true
        var failure: Throwable? = null
        var last = capture.onMain { scroll.scrollY }
        val initial = last
        var lastRequest = last
        var reversals = 0
        val draw = ViewTreeObserver.OnPreDrawListener {
            val offset = scroll.scrollY
            val before = last
            last = offset
            if ((offset - before) * direction < 0) reversals++
            if (active && failure == null && !pending && attempts < 6 &&
                (offset - lastRequest) * direction >= calibration.pitch && (offset - before) * direction > 0) {
                pending = true
                attempts++
                lastRequest = offset
                val directionEpoch = reversals
                val started = SystemClock.uptimeMillis()
                decor.viewTreeObserver.registerFrameCommitCallback {
                    decor.post {
                        if (!active) { pending = false; return@post }
                        try {
                            copy({ image ->
                                val end = scroll.scrollY
                                if (!active || directionEpoch != reversals || (end - offset) * direction < 0 ||
                                    abs(end - before) > 3 * calibration.pitch || SystemClock.uptimeMillis() - started > 100) {
                                    ambiguous++
                                    progress.record(null)
                                } else {
                                    val result = ReaderTilePixels.classify(image, calibration, before, end)
                                    progress.record(result)
                                }
                            }) { error -> failure = error; pending = false }
                        } catch (e: Throwable) { failure = e; pending = false }
                    }
                }
            }
            true
        }
        capture.onMain { verify(); decor.viewTreeObserver.addOnPreDrawListener(draw) }
        try { gesture() } finally {
            capture.onMain { active = false; decor.viewTreeObserver.removeOnPreDrawListener(draw) }
        }
        val deadline = SystemClock.uptimeMillis() + 1500
        while (capture.onMain { pending }) {
            check(SystemClock.uptimeMillis() < deadline) { "Outstanding owned pixel sample timed out" }
            SystemClock.sleep(8)
        }
        failure?.let { throw it }
        settled { image, offset ->
            check((offset - initial) * direction > calibration.pitch * 3)
            val endpoint = ReaderTilePixels.classify(image, calibration, offset, offset).code
            val result = JSONObject().put("direction", direction).put("attempts", attempts)
                .put("matching", counts[0]).put("unreadable", counts[1]).put("outsideBracket", counts[2])
                .put("ambiguous", ambiguous).put("consecutiveAnomalies", progress.repeatedAnomalies).put("endpoint", endpoint)
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("emailReaderTilePixels", result.toString())
            })
            check(progress.passes(endpoint)) { "Owned reader pixel diagnostic detected inconsistent samples" }
        }
    }

    fun close() = capture.onMain { stopped = true }
}
