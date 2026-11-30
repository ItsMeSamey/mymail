package app.smallthings.email.readerqa

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.Process
import android.view.PixelCopy
import android.view.View
import androidx.annotation.RequiresApi
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import java.io.PrintWriter
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal data class PaintTarget(
    val page: View,
    val body: View?,
    val reference: MessageReference?,
    val token: IBinder,
    val ownerIntent: Intent,
    val decor: View,
    val pageVisible: Rect,
    val decorVisible: Rect,
    val bodyVisible: Rect?,
    val dpi: Int,
    val rotation: Int,
    val fontScale: Float,
    val uiMode: Int,
    val color: PaletteColors,
    val localMarker: Rect,
    val windowRoi: Rect,
    val bodyCoversRoi: Boolean,
)

internal class ReaderQaPaintProbe {
    private var job: Job? = null
    private var removalPending = false
    private var copyPending = false
    private var id: UUID? = null
    private var result: String? = null
    private var removeAttachmentGuard: (() -> Unit)? = null
    private var acceptedTarget: PaintTarget? = null
    private var expiresAt = 0L
    private var completionAt: Long? = null
    val busy: Boolean get() = job?.isCompleted == false || removalPending || copyPending
    val reserved: Boolean get() = id != null || busy
    fun cancel() {
        if (id != null) result = "UNKNOWN"
        acceptedTarget = null
        removeAttachmentGuard?.invoke()
        removeAttachmentGuard = null
        job?.cancel()
    }

    fun handle(owner: ReaderQaHomeActivity, args: Array<out String>?, out: PrintWriter, canStart: () -> Boolean): Boolean {
        val verb = args?.firstOrNull() ?: return false
        if (verb != "reader-qa-paint" && verb != "reader-qa-paint-status") return false
        if (Looper.myLooper() !== Looper.getMainLooper() || !BuildConfig.DEBUG || BuildConfig.BUILD_TYPE != "readerUiQa" ||
            owner.packageName != BuildConfig.READER_QA_PACKAGE || Process.myUid() != owner.applicationInfo.uid
        ) {
            out.println("Reader QA paint unavailable")
            return true
        }
        if (verb == "reader-qa-paint-status") {
            if (args.size != 2 || args[1] != id?.toString()) out.println("Reader QA paint unknown")
            else {
                val expected = acceptedTarget
                if (expected == null || owner.readerQaPaintTarget() != expected ||
                    (busy && SystemClock.elapsedRealtime() >= expiresAt)) cancel()
                val line = if (result == "UNKNOWN" || (completionAt ?: 0L) > expiresAt) "UNKNOWN" else if (busy) "PENDING" else result ?: "UNKNOWN"
                out.println("Reader QA paint $id $line")
                if (!busy) {
                    removeAttachmentGuard?.invoke()
                    removeAttachmentGuard = null
                    id = null
                    acceptedTarget = null
                    result = null
                }
            }
            return true
        }
        if (args.size != 1 || reserved || !canStart() || Build.VERSION.SDK_INT < 29) {
            out.println("Reader QA paint unavailable")
            return true
        }
        val target = owner.readerQaPaintTarget()
        if (target == null) {
            out.println("Reader QA paint unavailable")
            return true
        }
        val accepted = UUID.randomUUID()
        id = accepted
        acceptedTarget = target
        completionAt = null
        expiresAt = SystemClock.elapsedRealtime() + 5_000L
        result = null
        val watched = listOfNotNull(target.decor, target.page, target.body).distinct()
        val attachment = object : View.OnAttachStateChangeListener {
            override fun onViewDetachedFromWindow(v: View) = cancel()
            override fun onViewAttachedToWindow(v: View) = Unit
        }
        watched.forEach { it.addOnAttachStateChangeListener(attachment) }
        removeAttachmentGuard = { watched.forEach { it.removeOnAttachStateChangeListener(attachment) } }
        val staged = owner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                result = withTimeoutOrNull(3_000) { sample(owner, target) } ?: "UNKNOWN"
            } catch (cancelled: CancellationException) {
                result = "UNKNOWN"
                throw cancelled
            } catch (_: Exception) {
                result = "UNKNOWN"
            }
        }
        job = staged
        staged.invokeOnCompletion { noteCompletion() }
        staged.start()
        out.println("Reader QA paint $accepted PENDING")
        return true
    }

    private fun noteCompletion() {
        if (!busy && id != null && completionAt == null) completionAt = SystemClock.elapsedRealtime()
    }

    @RequiresApi(29)
    private suspend fun sample(owner: ReaderQaHomeActivity, target: PaintTarget): String {
        val page = target.page
        val decor = owner.window.decorView
        fun checkCurrent() = check(owner.readerQaPaintTarget() == target)
        checkCurrent()
        committedFrame(decor)
        checkCurrent()
        val challenge = checkNotNull(id).leastSignificantBits.toInt()
        val before = pixel(owner, target.windowRoi, challenge)
        checkCurrent()
        val beforeForceDarkPath = hostToDecorForceDark(page, decor)
        val marker = PaintMarker(challenge).also { it.bounds = target.localMarker }
        val reference = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val software = try {
            val canvas = Canvas(reference)
            canvas.translate(-(target.localMarker.left + 36f), -(target.localMarker.top + 10f))
            marker.draw(canvas)
            reference.getPixel(0, 0)
        } finally { reference.recycle() }
        try {
            page.overlay.add(marker)
            committedFrame(decor)
            checkCurrent()
            val marked = pixel(owner, target.windowRoi, challenge)
            checkCurrent()
            fun argb(color: Int) = color.toUInt().toString(16).padStart(8, '0')
            if (before.matches || !marked.matches || !marker.recordedOnHardware) return "INCONCLUSIVE"
            val callbackView = marker.callback as? View
            val afterForceDarkPath = hostToDecorForceDark(page, decor)
            val forceDarkPath = if (beforeForceDarkPath == afterForceDarkPath) afterForceDarkPath else "changed"
            return "READY x=${target.windowRoi.left + 36} y=${target.windowRoi.top + 10} " +
                "bodyCovers=${target.bodyCoversRoi} before=${argb(before.swatch)} marked=${argb(marked.swatch)} " +
                "software=${argb(software)} hostToDecorForceDark=$forceDarkPath " +
                "markedLow=${argb(marked.low)} markedHigh=${argb(marked.high)} " +
                "callbackClass=${marker.callback?.javaClass?.simpleName} " +
                "callbackForceDark=${callbackView?.isForceDarkAllowed} " +
                "callbackToDecor=${callbackView?.let { hostToDecorForceDark(it, decor) }} " +
                "activityTheme=${owner.paintTheme()} windowTheme=${owner.window.context.paintTheme()} " +
                "decorTheme=${decor.context.paintTheme()} pageTheme=${page.context.paintTheme()}"
        } finally {
            removalPending = true
            page.overlay.remove(marker)
            awaitRemovalSubmission(decor)
        }
    }

    // The Drawable marker has no View flag. Report only the public flags on its owned overlay host path.
    @RequiresApi(29)
    private fun hostToDecorForceDark(host: View, decor: View): String {
        val path = CharArray(32)
        var current = host
        for (index in path.indices) {
            path[index] = if (current.isForceDarkAllowed) '1' else '0'
            if (current === decor) return path.concatToString(0, index + 1)
            current = current.parent as? View ?: return "unavailable"
        }
        return "unavailable"
    }

    @RequiresApi(29)
    private fun awaitRemovalSubmission(decor: View) {
        val listener = object : View.OnAttachStateChangeListener {
            var generation = 0
            fun request() {
                if (!decor.isAttachedToWindow || !decor.isHardwareAccelerated || !decor.viewTreeObserver.isAlive) return
                val g = ++generation
                decor.viewTreeObserver.registerFrameCommitCallback {
                    if (g == generation && decor.isAttachedToWindow) {
                        removalPending = false
                        noteCompletion()
                        decor.removeOnAttachStateChangeListener(this)
                    }
                }
                decor.invalidate()
            }
            override fun onViewAttachedToWindow(v: View) = request()
            override fun onViewDetachedFromWindow(v: View) { generation++ }
        }
        decor.addOnAttachStateChangeListener(listener)
        listener.request()
    }

    @RequiresApi(29)
    private suspend fun committedFrame(decor: View) = suspendCancellableCoroutine<Unit> { c ->
        val observer = decor.viewTreeObserver
        check(decor.isAttachedToWindow && decor.isHardwareAccelerated && observer.isAlive)
        val callback = Runnable { if (c.isActive) c.resume(Unit) }
        observer.registerFrameCommitCallback(callback)
        c.invokeOnCancellation { if (observer.isAlive) observer.unregisterFrameCommitCallback(callback) }
        decor.invalidate()
    }

    @RequiresApi(29)
    private suspend fun pixel(owner: ReaderQaHomeActivity, rect: Rect, challenge: Int): MarkerSample = suspendCancellableCoroutine { c ->
        check(!copyPending)
        val bitmap = Bitmap.createBitmap(40, 16, Bitmap.Config.ARGB_8888)
        copyPending = true
        try {
            PixelCopy.request(owner.window, Rect(rect), bitmap, { status ->
                val value = if (status == PixelCopy.SUCCESS) markerSample(bitmap, challenge) else null
                bitmap.recycle()
                copyPending = false
                noteCompletion()
                if (c.isActive) {
                    if (value != null) c.resume(value)
                    else c.resumeWithException(IllegalStateException("PixelCopy failed"))
                }
            }, Handler(Looper.getMainLooper()))
        } catch (error: Throwable) {
            bitmap.recycle()
            copyPending = false
            throw error
        }
    }
}

private data class MarkerSample(val swatch: Int, val matches: Boolean, val low: Int, val high: Int)

private fun markerSample(bitmap: Bitmap, expected: Int): MarkerSample {
    val low = bitmap.getPixel(34, 2)
    val high = bitmap.getPixel(38, 2)
    val contrast = listOf(0, 8, 16).maxOf { kotlin.math.abs(((high ushr it) and 255) - ((low ushr it) and 255)) }
    val matches = contrast >= 32 && (0 until 32).all { bit ->
        val observed = bitmap.getPixel((bit % 8) * 4 + 2, (bit / 8) * 4 + 2)
        observed == if ((expected ushr bit) and 1 == 0) low else high
    }
    return MarkerSample(bitmap.getPixel(36, 10), matches, low, high)
}

private class PaintMarker(private val challenge: Int) : Drawable() {
    var recordedOnHardware = false
        private set
    private val fill = Paint()
    override fun draw(canvas: Canvas) {
        recordedOnHardware = recordedOnHardware || canvas.isHardwareAccelerated
        val left = bounds.left.toFloat()
        val top = bounds.top.toFloat()
        fill.color = 0xfff6f6f6.toInt()
        canvas.drawRect(bounds, fill)
        val low = 0xff101010.toInt()
        val high = 0xffeeeeee.toInt()
        for (bit in 0 until 32) {
            val x = left + (bit % 8) * 4
            val y = top + (bit / 8) * 4
            fill.color = if ((challenge ushr bit) and 1 == 0) low else high
            canvas.drawRect(x, y, x + 4, y + 4, fill)
        }
        fill.color = low
        canvas.drawRect(left + 32, top, left + 36, top + 4, fill)
        fill.color = high
        canvas.drawRect(left + 36, top, left + 40, top + 4, fill)
    }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Android")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
