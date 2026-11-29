package app.smallthings.email.readerqa

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Display
import android.view.PixelCopy
import android.view.View
import android.view.WindowManager
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.ui.R as LegacyUiR
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.messageview.MessageTopView
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.ui.messageview.MessageViewFragment
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import java.io.File
import java.io.IOException
import java.io.PrintWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import smallthingz.ui.graphics.NoiseDrawable

internal const val CAPTURE_DIRECTORY = "reader-qa-captures"

/** Two exact diagnostic verbs, dispatched on the Activity main thread by dumpsys activity. */
internal class ReaderQaWindowDiagnostic {
    private var job: Job? = null
    val busy: Boolean get() = job?.isCompleted == false
    private var requestId: UUID? = null
    private var state = "idle"
    private var epoch = 0L
    private var cleanupFailed = false

    fun handle(owner: BaseActivity, args: Array<out String>?, writer: PrintWriter, fixtureProfile: () -> Boolean?): Boolean {
        val verb = args?.firstOrNull() ?: return false
        if (verb != "reader-qa-window" && verb != "reader-qa-window-status") return false
        if (Looper.myLooper() !== Looper.getMainLooper() || !BuildConfig.DEBUG || BuildConfig.BUILD_TYPE != "readerUiQa" ||
            owner.packageName != BuildConfig.READER_QA_PACKAGE ||
            (owner !is ReaderQaHomeActivity && owner !is ReaderQaLauncherActivity)
        ) {
            writer.println("Reader QA window unavailable")
            return true
        }
        if (verb == "reader-qa-window-status") {
            if (args.size == 2 && requestId?.toString() == args[1]) {
                val cleanup = if (cleanupFailed) " cleanup-failed" else ""
                writer.println("Reader QA window ${requestId} ${state}${cleanup}")
            } else {
                writer.println("Reader QA window unknown")
            }
            return true
        }
        if (args.size != 1 || Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            job?.isCompleted == false || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !owner.hasWindowFocus() || owner.isFinishing || owner.isDestroyed ||
            owner.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        ) {
            writer.println("Reader QA window unavailable")
            return true
        }
        val home = owner as? ReaderQaHomeActivity
        val strictPage = home?.observeWindowPalette(owner.window.decorView, includeReaderState = true)?.page?.takeIf { it.requiresExactRequest }
        if (home != null && home.fixtureArchiveId > 0 && strictPage == null) {
            writer.println("Reader QA window unavailable")
            return true
        }
        val id = UUID.randomUUID()
        val sourceIntent = owner.intent
        val failFirst = fixtureProfile()
        requestId = id
        state = "pending"
        cleanupFailed = false
        val acceptedEpoch = epoch
        job = owner.lifecycleScope.launch {
            val decor = owner.window.decorView
            val token = decor.windowToken
            if (!decor.isAttachedToWindow || token == null || !decor.hasWindowFocus()) {
                state = "failed"
                return@launch
            }
            val attachment = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) = this@ReaderQaWindowDiagnostic.cancel()
            }
            decor.addOnAttachStateChangeListener(attachment)
            try {
                val saved = owner.captureReaderWindow(
                    sourceIntent = sourceIntent,
                    failFirst = failFirst,
                    captureId = id,
                    diagnosticEpoch = acceptedEpoch,
                    requiredPage = strictPage,
                    ownerStillCurrent = {
                        epoch == acceptedEpoch && owner.window.decorView === decor &&
                            decor.windowToken === token && decor.hasWindowFocus() &&
                            (strictPage == null || home?.observeWindowPalette(decor, includeReaderState = true)?.page == strictPage)
                    },
                    onCleanupFailure = { cleanupFailed = true },
                ) {}
                state = if (saved) "ready" else "failed"
            } catch (cancelled: CancellationException) {
                state = "cancelled"
                throw cancelled
            } finally {
                decor.removeOnAttachStateChangeListener(attachment)
            }
        }
        writer.println("Reader QA window ${id} pending")
        return true
    }

    fun cancel() {
        epoch++
        if (job?.isCompleted == false) {
            state = "cancelled"
            job?.cancel()
        }
    }
}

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
    val screenX: Int,
    val screenY: Int,
    val displayId: Int,
    val rotation: Int,
    val densityDpi: Int,
    val fontScale: Float,
    val dark: Boolean,
    val multiWindow: Boolean,
)

private fun BaseActivity.frame(): CaptureFrame {
    val decor = window.decorView
    check(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !isFinishing && !isDestroyed)
    check(decor.isAttachedToWindow && decor.isShown && decor.hasWindowFocus() && !decor.isLayoutRequested)
    check(decor.width > 0 && decor.height > 0)
    check(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
    val origin = IntArray(2).also(decor::getLocationOnScreen)
    val display = checkNotNull(decor.display)
    val config = resources.configuration
    return CaptureFrame(
        decor.width, decor.height, origin[0], origin[1], display.displayId, display.rotation, config.densityDpi, config.fontScale, nativeThemeIsDark(), isInMultiWindowMode,
    )
}

internal data class PaletteColors(
    val dark: Boolean,
    val nightMask: Int,
    val background: Int,
    val onSurface: Int,
    val viewThemeLight: Boolean?,
    val viewThemeForceDarkAllowed: Boolean?,
    val viewForceDarkAllowed: Boolean?,
) {
    fun json() = JSONObject()
        .put("dark", dark)
        .put("nightMask", nightMask)
        .put("backgroundArgb", background.argb32())
        .put("onSurfaceArgb", onSurface.argb32())
        .put("viewThemeIsLight", viewThemeLight ?: JSONObject.NULL)
        .put("viewThemeForceDarkAllowed", viewThemeForceDarkAllowed ?: JSONObject.NULL)
        .put("viewForceDarkAllowed", viewForceDarkAllowed ?: JSONObject.NULL)
}

private fun Int.argb32(): String = "#" + toUInt().toString(16).padStart(8, '0').uppercase()

private fun Context.themeBoolean(attribute: Int): Boolean? {
    val value = TypedValue()
    if (!theme.resolveAttribute(attribute, value, true) || value.type != TypedValue.TYPE_INT_BOOLEAN) return null
    return value.data != 0
}

// Use the captured decor or selected page's own themed context for framework attributes.
private fun Context.observePalette(view: View): PaletteColors {
    val colors = nativeColorScheme()
    return PaletteColors(
        nativeThemeIsDark(), resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK,
        colors.background, colors.onSurface,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) view.context.themeBoolean(android.R.attr.isLightTheme) else null,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) view.context.themeBoolean(android.R.attr.forceDarkAllowed) else null,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) view.isForceDarkAllowed else null,
    )
}

internal data class PagePalette(
    val page: View,
    val reference: MessageReference?,
    val colors: PaletteColors,
    val paintedRange: Long,
    val archive: Boolean,
    val bounds: Rect,
    val readerState: ReaderVisualState? = null,
) {
    private val messageTag: String? get() = when (val uid = reference?.uid) {
        ALPHA_UID -> if (archive) "alpha" else null
        "card-no-scheme" -> "card-no-scheme"
        "card-sender-meta" -> "card-sender-meta"
        "card-sender-meta-media" -> "card-sender-meta-media"
        "rtl-plain" -> "rtl-plain"
        "rtl-newsletter" -> "rtl-newsletter"
        else -> when {
            BuildConfig.READER_QA_PACKAGE != READER_QA_VALIDATION_PACKAGE -> null
            uid == "reader-qa-plain" -> "plain"
            uid == "reader-qa-html" -> "html"
            uid == "remote-image" || uid == "forwarded-plain" || uid == "block-spacing" -> uid
            uid != null && isReaderQaRecovery(uid) -> "recovery"
            else -> null
        }
    }
    val requiresExactRequest get() = archive || messageTag != null

    fun json() = colors.json()
        .put("kind", if (reference != null) "reader" else if (archive) "archive" else "inbox")
        .put("fixtureFolder", if (archive) "archive" else "inbox")
        .put("syntheticMessage", messageTag ?: JSONObject.NULL)
        .apply { readerState?.let { put("readerState", it.json()) } }
        .put("rootVisibleBoundsPx", JSONArray(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom)))
        .put("paintedDarkestArgb", if (paintedRange == 0L) JSONObject.NULL else (paintedRange ushr 32).toInt().argb32())
        .put("paintedLightestArgb", if (paintedRange == 0L) JSONObject.NULL else paintedRange.toInt().argb32())
}

internal data class ReaderVisualState(
    val header: Rect?,
    val bodySlot: Rect?,
    val cover: Rect?,
    val coverTextEmpty: Boolean?,
    val coverDecorative: Boolean?,
    val indicator: Rect?,
    val retry: Rect?,
    val retryEnabled: Boolean,
    val retryFocused: Boolean,
    val retryFocusable: Boolean,
    val renderer: Rect?,
    val rendererCommitted: Boolean,
) {
    private fun Rect?.jsonBounds(): Any =
        if (this == null) JSONObject.NULL else JSONArray(listOf(left, top, right, bottom))

    fun json() = JSONObject()
        .put("headerBoundsPx", header.jsonBounds())
        .put("bodySlotBoundsPx", bodySlot.jsonBounds())
        .put("coverBoundsPx", cover.jsonBounds())
        .put("coverTextEmpty", coverTextEmpty ?: JSONObject.NULL)
        .put("coverDecorative", coverDecorative ?: JSONObject.NULL)
        .put("indicatorBoundsPx", indicator.jsonBounds())
        .put("retryBoundsPx", retry.jsonBounds())
        .put("retryEnabled", retryEnabled)
        .put("retryFocused", retryFocused)
        .put("retryFocusable", retryFocusable)
        .put("rendererBoundsPx", renderer.jsonBounds())
        .put("rendererCommitted", rendererCommitted)

    companion object {
        fun observe(page: View): ReaderVisualState {
            val cover = page.findViewById<TextView>(LegacyUiR.id.reader_pending_body_cover)
            val retry = page.findViewById<View>(LegacyUiR.id.reader_load_failure_retry)
            val renderer = page.findViewById<MessageWebView>(LegacyUiR.id.message_content)
            val animator = page.findViewById<ViewGroup>(LegacyUiR.id.message_layout_animator)
            val loading = animator?.getChildAt(0) as? ViewGroup
            val indicator = loading?.let { slot ->
                (0 until slot.childCount).firstNotNullOfOrNull { index ->
                    (slot.getChildAt(index) as? NativeIndeterminateProgressView)?.visibleBounds()
                }
            }
            val coverBounds = cover?.visibleBounds()
            val retryBounds = retry?.visibleBounds()
            val rendererBounds = if (coverBounds == null && indicator == null && retryBounds == null) {
                renderer?.visibleBounds()
            } else null
            return ReaderVisualState(
                page.findViewById<View>(LegacyUiR.id.header_container)?.visibleBounds(),
                page.findViewById<View>(LegacyUiR.id.reader_body_slot)?.visibleBounds(),
                coverBounds, cover?.text?.isEmpty(), cover?.let {
                    !it.isFocusable && it.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
                indicator, retryBounds, retryBounds != null && retry?.isEnabled == true,
                retryBounds != null && retry?.isFocused == true, retryBounds != null && retry?.isFocusable == true,
                rendererBounds, rendererBounds != null && renderer?.committedReaderDocumentUrl != null,
            )
        }

        private fun View.visibleBounds(): Rect? {
            if (!isAttachedToWindow || !isShown || !isLaidOut || isLayoutRequested) return null
            return Rect().takeIf { getGlobalVisibleRect(it) && !it.isEmpty }
        }
    }
}

private data class WindowPalette(val activity: PaletteColors?, val page: PagePalette?) {
    fun stableWith(current: WindowPalette) =
        WindowPalette(activity.takeIf { it == current.activity }, page.takeIf { it == current.page })

    fun json() = JSONObject()
        .put("activity", activity?.json() ?: JSONObject.NULL)
        .put("page", page?.json() ?: JSONObject.NULL)
}

/** Fixed app-owned roots only. No view contents or resolver identities enter the receipt. */
private fun ReaderQaHomeActivity.observeWindowPalette(decor: View, includeReaderState: Boolean = false): WindowPalette {
    val activityPalette = runCatching { observePalette(decor) }.getOrNull()
    val pagePalette = runCatching {
        val token = decor.windowToken ?: return@runCatching null
        val route = supportFragmentManager.findFragmentById(LegacyUiR.id.message_view_container)
            as? MessageViewContainerFragment
        val archive = fixtureArchiveId > 0
        val folderId = if (archive) fixtureArchiveId else fixtureInboxId
        if (folderId <= 0 || (archive && fixtureInboxId > 0)) return@runCatching null
        val (page, reference) = if (route?.isActive == true) {
            val selected = route.messageReference
            if (!route.isResumed || selected.accountId != readerQaAccountId || selected.folderId != folderId ||
                (archive && selected != MessageReference(readerQaAccountId, folderId, ALPHA_UID))
            ) {
                return@runCatching null
            }
            val body = route.childFragmentManager.fragments.filterIsInstance<MessageViewFragment>()
                .singleOrNull { it.isResumed && it.messageReference == selected }
                ?.view as? MessageTopView ?: return@runCatching null
            body to selected
        } else {
            val folder = ownedFixtureFolderPage(decor, token, folderId) ?: return@runCatching null
            folder to null
        }
        if ((reference != null && page.id != LegacyUiR.id.message_view) || !page.isAttachedToWindow ||
            !page.isShown || !page.isLaidOut || page.isLayoutRequested || page.rootView !== decor ||
            page.windowToken !== token || !page.getGlobalVisibleRect(Rect())
        ) return@runCatching null
        val bounds = Rect()
        if (!page.getGlobalVisibleRect(bounds) || bounds.isEmpty) return@runCatching null
        PagePalette(page, reference, page.context.observePalette(page),
            (page.background as? NoiseDrawable)?.paintedTextSurface ?: 0L, archive, bounds,
            if (includeReaderState && reference != null && packageName == READER_QA_VALIDATION_PACKAGE) {
                ReaderVisualState.observe(page)
            } else null)
    }.getOrNull()
    return WindowPalette(activityPalette, pagePalette)
}

internal fun ReaderQaHomeActivity.readerQaPaintTarget(): PaintTarget? {
    if (Looper.myLooper() !== Looper.getMainLooper() || fixtureArchiveId > 0 || fixtureInboxId <= 0 ||
        !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !hasWindowFocus() || isDestroyed || isFinishing ||
        isInMultiWindowMode || window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    ) return null
    val decor = window.decorView
    val display = decor.display ?: return null
    if (!decor.isHardwareAccelerated || !decor.isShown || display.displayId != Display.DEFAULT_DISPLAY) return null
    val token = decor.windowToken ?: return null
    val observed = observeWindowPalette(decor).page ?: return null
    if (observed.reference != null && observed.reference.uid != "reader-qa-plain" &&
        observed.reference.uid != "reader-qa-html") return null
    val page = observed.page
    val visible = Rect()
    if (!page.getLocalVisibleRect(visible) || visible.width() < 24 || visible.height() < 24) return null
    val x = visible.centerX()
    val y = visible.top + visible.height() * 2 / 3
    val marker = Rect(x - 36, y - 10, x + 4, y + 6)
    if (!visible.contains(marker)) return null
    val offset = IntArray(2)
    page.getLocationInWindow(offset)
    val wx = offset[0] + x
    val wy = offset[1] + y
    val body = if (observed.reference == null) null else
        page.findViewById<View>(LegacyUiR.id.message_content) ?: return null
    fun untransformed(start: View): Boolean {
        var node = start
        repeat(48) {
            if (!node.matrix.isIdentity || node.alpha != 1f) return false
            if (node === decor) return true
            node = node.parent as? View ?: return false
        }
        return false
    }
    if (!untransformed(page) || body != null && !untransformed(body)) return null
    val bodyVisible = body?.let {
        if (!it.isAttachedToWindow || !it.isShown || !it.isLaidOut || it.isLayoutRequested ||
            it.rootView !== decor || it.windowToken !== token) return null
        val region = Rect()
        it.getLocationInWindow(offset)
        if (!it.getLocalVisibleRect(region)) return null
        region.offset(offset[0], offset[1])
        region
    }
    val decorVisible = Rect()
    if (!decor.getGlobalVisibleRect(decorVisible)) return null
    val config = resources.configuration
    val roi = Rect(wx - 36, wy - 10, wx + 4, wy + 6)
    return PaintTarget(page, body, observed.reference, token, intent, decor, observed.bounds, decorVisible, bodyVisible,
        config.densityDpi, display.rotation, config.fontScale, config.uiMode, observed.colors, marker, roi,
        bodyVisible?.contains(wx, wy) == true)
}

private suspend fun View.nextFrame() = suspendCancellableCoroutine<Unit> { continuation ->
    val callback = Runnable { continuation.resume(Unit) }
    postOnAnimation(callback)
    continuation.invokeOnCancellation { removeCallbacks(callback) }
}

@RequiresApi(Build.VERSION_CODES.O)
internal suspend fun BaseActivity.captureReaderWindow(
    sourceIntent: Intent,
    failFirst: Boolean?,
    captureId: UUID = UUID.randomUUID(),
    diagnosticEpoch: Long? = null,
    requiredPage: PagePalette? = null,
    ownerStillCurrent: () -> Boolean = { true },
    onCleanupFailure: () -> Unit = {},
    onPublished: (String) -> Unit,
): Boolean {
    var owned: Bitmap? = null
    var staging: Path? = null
    val id = captureId.toString()
    try {
        val decor = window.decorView
        val paletteOwner = (this as? ReaderQaHomeActivity)?.takeIf { diagnosticEpoch != null }
        val (captured, capturedPalette) = withTimeoutOrNull(3_000L) {
            // The native overflow closes before dispatch. Wait for focus and two frames on its owner's window.
            while (!decor.hasWindowFocus()) decor.nextFrame()
            decor.nextFrame()
            val first = frame()
            decor.nextFrame()
            check(frame() == first)
            check(ownerStillCurrent() && intent === sourceIntent)
            val paletteBefore = paletteOwner?.observeWindowPalette(decor, includeReaderState = true)
            owned = copyFrame(first)
            check(ownerStillCurrent() && intent === sourceIntent && frame() == first)
            val paletteAfter = paletteOwner?.observeWindowPalette(decor, includeReaderState = true)
            if (requiredPage != null || paletteBefore?.page?.requiresExactRequest == true ||
                paletteAfter?.page?.requiresExactRequest == true) {
                check(requiredPage != null && paletteBefore?.page == requiredPage && paletteAfter?.page == requiredPage)
            }
            first to paletteBefore?.let { it.stableWith(checkNotNull(paletteAfter)) }
        } ?: error("Window copy timed out")
        val copyCompletedElapsedNanos = SystemClock.elapsedRealtimeNanos()
        val bitmap = checkNotNull(owned)
        val metadata = withContext(Dispatchers.IO) {
            val metadata = JSONObject()
                .put("image", "$id.png")
                .put("source", "${this@captureReaderWindow.javaClass.simpleName}.window")
                .put("windowScreenOriginPx", JSONArray(listOf(captured.screenX, captured.screenY)))
                .put("displayId", captured.displayId)
                .put("rotation", captured.rotation)
                .put("ownerEpoch", diagnosticEpoch)
                .put("copyCompletedElapsedRealtimeNanos", copyCompletedElapsedNanos)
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
            capturedPalette?.let { metadata.put("paletteDiagnostic", it.json()) }
            val directory = File(cacheDir, CAPTURE_DIRECTORY).toPath()
            Files.createDirectories(directory)
            val temp = Files.createTempDirectory(directory, ".pending-")
            staging = temp
            Files.newOutputStream(temp.resolve("$id.png")).use { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) throw IOException("PNG encoding failed")
            }
            Files.newOutputStream(temp.resolve("$id.json")).use { it.write(metadata.toString(2).toByteArray()) }
            metadata
        }
        // Only the same resumed owner can publish. Downgrade unstable palette fields inside staging.
        currentCoroutineContext().ensureActive()
        check(ownerStillCurrent() && intent === sourceIntent && frame() == captured)
        val temp = checkNotNull(staging)
        if (requiredPage != null) {
            check(capturedPalette?.page == requiredPage && paletteOwner?.observeWindowPalette(decor, includeReaderState = true)?.page == requiredPage)
        } else if (capturedPalette?.page != null && paletteOwner != null &&
            paletteOwner.observeWindowPalette(decor, includeReaderState = true).page != capturedPalette.page
        ) {
            // The activity values describe the copy. The page identity must also hold at publish.
            withContext(Dispatchers.IO) {
                metadata.put("paletteDiagnostic", capturedPalette.copy(page = null).json())
                Files.newOutputStream(temp.resolve("$id.json")).use { it.write(metadata.toString(2).toByteArray()) }
            }
            currentCoroutineContext().ensureActive()
            check(ownerStillCurrent() && intent === sourceIntent && frame() == captured)
        }
        check(ownerStillCurrent() && intent === sourceIntent && frame() == captured)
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
            withContext(NonCancellable) {
                val clean = try {
                    withContext(Dispatchers.IO) {
                        val pngRemoved = removeStagedPath(temp.resolve("$id.png"))
                        val jsonRemoved = removeStagedPath(temp.resolve("$id.json"))
                        val directoryRemoved = removeStagedPath(temp)
                        pngRemoved && jsonRemoved && directoryRemoved
                    }
                } catch (_: Exception) {
                    false
                }
                if (!clean) onCleanupFailure()
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
private fun removeStagedPath(path: Path): Boolean = try {
    Files.deleteIfExists(path)
    true
} catch (_: IOException) {
    false
} catch (_: SecurityException) {
    false
}

@RequiresApi(Build.VERSION_CODES.O)
private suspend fun BaseActivity.copyFrame(frame: CaptureFrame): Bitmap =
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
