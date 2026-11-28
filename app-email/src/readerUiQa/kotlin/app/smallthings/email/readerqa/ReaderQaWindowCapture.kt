package app.smallthings.email.readerqa

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import androidx.annotation.RequiresApi
import androidx.lifecycle.Lifecycle
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal const val CAPTURE_DIRECTORY = "reader-qa-captures"

// One buffer per process, including late cancellation callbacks from retired Activities.
private object CaptureBuffers {
    private val allocated = AtomicBoolean(false)

    fun allocate(width: Int, height: Int): Bitmap {
        check(width.toLong() * height <= 12_000_000L && allocated.compareAndSet(false, true))
        try {
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        } catch (failure: Throwable) {
            allocated.set(false)
            throw failure
        }
    }

    fun release(bitmap: Bitmap) {
        bitmap.recycle()
        allocated.set(false)
    }
}

private data class CaptureFrame(
    val width: Int,
    val height: Int,
    val densityDpi: Int,
    val fontScale: Float,
    val dark: Boolean,
    val multiWindow: Boolean,
)

private fun ReaderQaHomeActivity.frame(): CaptureFrame {
    val decor = window.decorView
    check(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !isFinishing && !isDestroyed)
    check(decor.isAttachedToWindow && decor.isShown && decor.hasWindowFocus() && !decor.isLayoutRequested)
    check(decor.width > 0 && decor.height > 0)
    val config = resources.configuration
    return CaptureFrame(
        decor.width, decor.height, config.densityDpi, config.fontScale, nativeThemeIsDark(), isInMultiWindowMode,
    )
}

private suspend fun View.nextFrame() = suspendCancellableCoroutine<Unit> { continuation ->
    val callback = Runnable { continuation.resume(Unit) }
    postOnAnimation(callback)
    continuation.invokeOnCancellation { removeCallbacks(callback) }
}

@RequiresApi(Build.VERSION_CODES.O)
internal suspend fun ReaderQaHomeActivity.captureReaderWindow(
    sourceIntent: Intent,
    failFirst: Boolean?,
    onPublished: (String) -> Unit,
): Boolean {
    var owned: Bitmap? = null
    var staging: Path? = null
    val id = UUID.randomUUID().toString()
    try {
        val decor = window.decorView
        val captured = withTimeoutOrNull(3_000L) {
            // The native overflow closes before dispatch. Wait for focus and two frames on its owner's window.
            while (!decor.hasWindowFocus()) decor.nextFrame()
            decor.nextFrame()
            val first = frame()
            decor.nextFrame()
            check(frame() == first)
            owned = copyFrame(first)
            check(frame() == first)
            first
        } ?: error("Window copy timed out")
        val bitmap = checkNotNull(owned)
        withContext(Dispatchers.IO) {
            val metadata = JSONObject()
                .put("image", "$id.png")
                .put("source", "ReaderQaHomeActivity.window")
                .put("applicationId", BuildConfig.APPLICATION_ID)
                .put("versionName", BuildConfig.VERSION_NAME)
                .put("versionCode", BuildConfig.VERSION_CODE)
                .put("apiLevel", Build.VERSION.SDK_INT)
                .put("windowLocalBoundsPx", JSONArray(listOf(0, 0, captured.width, captured.height)))
                .put("densityDpi", captured.densityDpi)
                .put("fontScale", captured.fontScale.toDouble())
                .put("theme", if (captured.dark) "dark" else "light")
                .put("multiWindow", captured.multiWindow)
                .put("fixtureProfile", when (failFirst) {
                    true -> "fail-once"
                    false -> "delay-only"
                    null -> "unrecorded"
                })
            val directory = File(cacheDir, CAPTURE_DIRECTORY).toPath()
            Files.createDirectories(directory)
            val temp = Files.createTempDirectory(directory, ".pending-")
            staging = temp
            Files.newOutputStream(temp.resolve("$id.png")).use { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) throw IOException("PNG encoding failed")
            }
            Files.newOutputStream(temp.resolve("$id.json")).use { it.write(metadata.toString(2).toByteArray()) }
        }
        // Only the same resumed owner can publish. The rename and receipt cannot interleave with onPause.
        currentCoroutineContext().ensureActive()
        check(intent === sourceIntent && frame() == captured)
        val temp = checkNotNull(staging)
        Files.move(temp, temp.resolveSibling(id), StandardCopyOption.ATOMIC_MOVE)
        staging = null
        onPublished(id)
        return true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return false
    } catch (_: OutOfMemoryError) {
        return false
    } finally {
        owned?.let(CaptureBuffers::release)
        staging?.let { temp ->
            withContext(NonCancellable + Dispatchers.IO) {
                // Only the never-published private staging files belong to this attempt.
                temp.resolve("$id.png").toFile().delete()
                temp.resolve("$id.json").toFile().delete()
                temp.toFile().delete()
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
private suspend fun ReaderQaHomeActivity.copyFrame(frame: CaptureFrame): Bitmap =
    suspendCancellableCoroutine { continuation ->
        val bounds = Rect(0, 0, frame.width, frame.height)
        val bitmap = CaptureBuffers.allocate(frame.width, frame.height)
        try {
            PixelCopy.request(window, bounds, bitmap, { result ->
                // PixelCopy owns the buffer until this callback, even if the Activity paused.
                if (result == PixelCopy.SUCCESS) {
                    continuation.resume(bitmap) { _, unused, _ -> CaptureBuffers.release(unused) }
                } else {
                    CaptureBuffers.release(bitmap)
                    continuation.resumeWithException(IOException("PixelCopy result $result"))
                }
            }, Handler(Looper.getMainLooper()))
        } catch (failure: Throwable) {
            CaptureBuffers.release(bitmap)
            throw failure
        }
    }
