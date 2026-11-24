package app.smallthings.email.feature.mcp.ui

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import app.smallthings.email.feature.mcp.fixture.McpFixtureApplication
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

/** Exact synthetic Window only; never captures the display or connects UiAutomation. */
internal class McpVisualWindowCapture(
    private val instrumentation: Instrumentation,
    // Adapter asserts zero backend calls and its unchanged synthetic policy/files snapshot.
    private val assertPrivacy: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())

    fun capture(owner: ComponentActivity, window: Window, fixtureId: String, renderer: String,
        fixtureMetadata: JSONObject): File {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Capture must run off main." }
        check(Build.VERSION.SDK_INT >= 26)
        require(fixtureId.matches(Regex("[a-z0-9][a-z0-9_-]{0,95}")))
        require(renderer.isNotBlank() && renderer.length <= 120)
        val supplied = JSONObject(fixtureMetadata.toString())
        val revision = supplied.getString("sourceRevision").also { require(it.isNotBlank()) }
        val version = supplied.getInt("fixtureVersion").also { require(it > 0) }
        val kind = supplied.getString("windowKind")
        require(kind == "activity" || kind == "dialog" || kind == "sheet")
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        assertPrivacy()
        val decor = onMain(deadline) {
            assertOwner(owner)
            require((window === owner.window) == (kind == "activity"))
            check(belongsTo(window.context, owner))
            window.decorView
        }
        awaitDraw(decor, deadline)
        val baseline = snapshot(owner, window, decor, deadline)
        var previous: Bitmap? = null
        var stable: Bitmap? = null
        var samples = 0
        try {
            while (stable == null) {
                check(baseline == snapshot(owner, window, decor, deadline)) { "Window changed before sampling." }
                assertPrivacy()
                val next = copyWindow(window, baseline, deadline)
                samples++
                try {
                    check(baseline == snapshot(owner, window, decor, deadline)) { "Window changed during PixelCopy." }
                    if (previous?.sameAs(next) == true) {
                        previous?.recycle(); previous = null; stable = next
                    } else {
                        previous?.recycle(); previous = next
                    }
                } catch (failure: Throwable) { next.recycle(); throw failure }
                if (stable == null) {
                    check(remaining(deadline) > SAMPLE_GAP_MS) { "Pixels did not settle within five seconds." }
                    SystemClock.sleep(SAMPLE_GAP_MS)
                }
            }
            val image = checkNotNull(stable)
            if (kind == "activity") {
                val actual = image.getPixel(supplied.getInt("backdropSampleX"), supplied.getInt("backdropSampleY"))
                val surface = supplied.getJSONObject("palette").getInt("surface")
                // The shared background grain varies each sRGB channel by at most 17.
                check(listOf(16, 8, 0).all { shift ->
                    kotlin.math.abs(((actual ushr shift) and 255) - ((surface ushr shift) and 255)) <= 18
                }) {
                    "Rendered toolbar backdrop differs from the selected palette. " +
                        "PixelCopyARGB=" + Integer.toHexString(actual) + " paletteARGB=" + Integer.toHexString(surface) +
                        " window=" + supplied.getJSONObject("backdropDiagnostic")
                }
            }
            assertPrivacy()
            val appInfo = owner.applicationInfo
            val testInfo = instrumentation.context.applicationInfo
            val hashes = mutableMapOf<String, String>()
            fun hash(file: File): String = hashes.getOrPut(file.canonicalPath) { sha256(file, deadline) }
            val appHash = hash(File(appInfo.sourceDir))
            val testHash = hash(File(testInfo.sourceDir))
            val appSplits = apkSplits(appInfo, ::hash)
            val testSplits = apkSplits(testInfo, ::hash)
            val output = File(owner.filesDir, "visual-captures").apply { check(isDirectory || mkdirs()) }
            val stem = "$fixtureId-${UUID.randomUUID()}"
            val png = File(output, "$stem.png")
            val json = File(output, "$stem.json")
            try {
                remaining(deadline)
                png.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                val metadata = JSONObject()
                    .put("status", "captured-unreviewed").put("fixture", fixtureId)
                    .put("fixtureVersion", version).put("sourceRevision", revision)
                    .put("renderer", renderer).put("windowKind", kind)
                    .put("ownedDisplay", baseline.ownedDisplay?.let(::JSONObject) ?: JSONObject.NULL)
                    .put("captureMethod", "PixelCopy.Window").put("wholeDisplayCapture", false)
                    .put("noMailBackendCalls", true).put("applicationId", owner.packageName)
                    .put("applicationUid", appInfo.uid).put("processUid", Process.myUid())
                    .put("testApplicationId", instrumentation.context.packageName).put("testApplicationUid", testInfo.uid)
                    .put("activityClass", owner.javaClass.name).put("applicationApkSha256", appHash)
                    .put("apkSha256", appHash).put("testApkSha256", testHash)
                    .put("applicationSplitApks", appSplits).put("testSplitApks", testSplits)
                    .put("png", png.name).put("pngSha256", sha256(png, deadline))
                    .put("widthPx", image.width).put("heightPx", image.height)
                    .put("decorWidthPx", baseline.width).put("decorHeightPx", baseline.height)
                    .put("decorXOnScreenPx", baseline.x).put("decorYOnScreenPx", baseline.y)
                    .put("densityDpi", baseline.densityDpi).put("density", baseline.density.toDouble())
                    .put("fontScale", baseline.config.fontScale.toDouble())
                    .put("localeTags", baseline.config.locales.toLanguageTags()).put("layoutDirection", baseline.layoutDirection)
                    .put("nightMode", baseline.config.uiMode and Configuration.UI_MODE_NIGHT_MASK)
                    .put("screenWidthDp", baseline.config.screenWidthDp).put("screenHeightDp", baseline.config.screenHeightDp)
                    .put("orientation", baseline.config.orientation).put("timeZoneId", baseline.timeZone)
                    .put("api", Build.VERSION.SDK_INT).put("model", Build.MODEL)
                    .put("colorSpace", image.colorSpace?.name ?: "unknown")
                    .put("pixelSamples", samples).put("identicalFinalSamples", 2).put("captureDeadlineMs", TIMEOUT_MS)
                    .put("createdAtEpochMillis", System.currentTimeMillis()).put("fixtureMetadata", supplied)
                json.writeText(metadata.toString(2) + "\n")
                check(baseline == snapshot(owner, window, decor, deadline)) { "Window changed before publication." }
                assertPrivacy()
                remaining(deadline)
                instrumentation.sendStatus(0, Bundle().apply {
                    putString("visualCapturePng", png.absolutePath)
                    putString("visualCaptureMetadata", json.absolutePath)
                })
                return png
            } catch (failure: Throwable) { png.delete(); json.delete(); throw failure }
        } finally { previous?.recycle(); stable?.recycle() }
    }

    private data class WindowState(
        val token: IBinder, val width: Int, val height: Int, val x: Int, val y: Int,
        val densityDpi: Int, val density: Float, val config: Configuration, val layoutDirection: Int,
        val flags: Int, val type: Int, val timeZone: String, val ownedDisplay: String?,
    )

    private fun assertOwner(owner: ComponentActivity) {
        val expected = McpFixtureApplication.PACKAGE
        check(owner.application is McpFixtureApplication)
        check(owner.packageName == expected && owner.applicationInfo.packageName == expected)
        check(instrumentation.context.packageName == expected)
        check(owner.applicationInfo.uid == Process.myUid() && instrumentation.context.applicationInfo.uid == Process.myUid())
        check(owner.applicationInfo.flags and ApplicationInfo.FLAG_TEST_ONLY != 0)
        check(owner.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        check(!owner.isFinishing && !owner.isDestroyed)
        check(owner.lifecycle.currentState == Lifecycle.State.RESUMED) { "Fixture owner is not resumed." }
    }

    private fun snapshot(owner: ComponentActivity, window: Window, decor: View, deadline: Long): WindowState = onMain(deadline) {
        assertOwner(owner)
        check(window.decorView === decor && decor.rootView === decor)
        check(belongsTo(window.context, owner))
        // PhoneWindow.generateDecor uses an application-backed DecorContext for Activity windows.
        // Ownership comes from the retained Window and exact decor identity, not its context chain.
        check(decor.context.packageName == McpFixtureApplication.PACKAGE)
        check(decor.context.applicationInfo.uid == Process.myUid())
        check(decor.isAttachedToWindow && decor.isShown && decor.windowVisibility == View.VISIBLE)
        check(decor.hasWindowFocus()) { "Fixture window lost focus." }
        check(decor.width > 0 && decor.height > 0)
        val position = IntArray(2)
        decor.getLocationOnScreen(position)
        val resources = decor.resources
        WindowState(checkNotNull(decor.windowToken), decor.width, decor.height, position[0], position[1],
            resources.displayMetrics.densityDpi, resources.displayMetrics.density, Configuration(resources.configuration),
            decor.layoutDirection, window.attributes.flags, window.attributes.type, TimeZone.getDefault().id,
            IsolatedVisualDisplay.snapshot(owner, decor))
    }

    private fun belongsTo(context: Context, owner: ComponentActivity): Boolean {
        var current = context
        val visited = Collections.newSetFromMap(IdentityHashMap<Context, Boolean>())
        while (visited.add(current)) {
            if (current === owner) return true
            if (current !is ContextWrapper) return false
            current = current.baseContext
        }
        return false
    }

    private fun awaitDraw(view: View, deadline: Long) {
        val drawn = CountDownLatch(1)
        val retired = AtomicBoolean(false)
        val observer = AtomicReference<ViewTreeObserver?>(null)
        lateinit var listener: ViewTreeObserver.OnDrawListener
        fun remove() {
            val old = observer.getAndSet(null)
            if (old?.isAlive == true) old.removeOnDrawListener(listener)
            val current = view.viewTreeObserver
            if (current !== old && current.isAlive) current.removeOnDrawListener(listener)
        }
        listener = ViewTreeObserver.OnDrawListener {
            main.post { remove() }
            drawn.countDown()
        }
        try {
            onMain(deadline) {
                if (!retired.get()) {
                    val current = view.viewTreeObserver
                    check(current.isAlive)
                    observer.set(current)
                    current.addOnDrawListener(listener)
                    view.invalidate()
                }
            }
            check(drawn.await(remaining(deadline), TimeUnit.MILLISECONDS)) { "Fixture window did not draw." }
        } finally {
            retired.set(true)
            // Removal cannot run inside onDraw; always enqueue cleanup, including a timed-out setup.
            main.post { remove() }
        }
    }

    private fun copyWindow(window: Window, state: WindowState, deadline: Long): Bitmap {
        val bitmap = Bitmap.createBitmap(state.width, state.height, Bitmap.Config.ARGB_8888)
        val image = AtomicReference<Bitmap?>(bitmap)
        val completed = CountDownLatch(1)
        val status = AtomicInteger(PixelCopy.ERROR_UNKNOWN)
        val failure = AtomicReference<Throwable?>(null)
        val lock = Any()
        var started = false
        var abandoned = false
        fun finish() {
            completed.countDown()
            val discard = synchronized(lock) { abandoned }
            if (discard) image.getAndSet(null)?.recycle()
        }
        val request = Runnable {
            val submit = synchronized(lock) { if (abandoned) false else { started = true; true } }
            if (submit) {
                try {
                    PixelCopy.request(window, bitmap, { result -> status.set(result); finish() }, main)
                } catch (error: Throwable) { failure.set(error); finish() }
            }
        }
        try {
            check(main.post(request))
            check(completed.await(remaining(deadline), TimeUnit.MILLISECONDS)) { "PixelCopy exceeded the capture deadline." }
            failure.get()?.let { throw it }
            check(status.get() == PixelCopy.SUCCESS) { "PixelCopy failed for the retained fixture Window." }
            return checkNotNull(image.getAndSet(null))
        } catch (error: Throwable) {
            val inFlight = synchronized(lock) { abandoned = true; started }
            main.removeCallbacks(request)
            // Never recycle a destination while PixelCopy owns it. A late callback retires it.
            if (!inFlight || completed.count == 0L) image.getAndSet(null)?.recycle()
            throw error
        }
    }

    fun <T> onMain(block: () -> T): T = onMain(SystemClock.uptimeMillis() + TIMEOUT_MS, block)

    private fun <T> onMain(deadline: Long, block: () -> T): T {
        remaining(deadline)
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val complete = CountDownLatch(1)
        val result = AtomicReference<Result<T>?>(null)
        val retired = AtomicBoolean(false)
        val request = Runnable {
            if (!retired.get()) result.set(runCatching(block))
            complete.countDown()
        }
        try {
            check(main.post(request))
            check(complete.await(remaining(deadline), TimeUnit.MILLISECONDS)) { "Fixture main thread exceeded capture deadline." }
            remaining(deadline)
            return checkNotNull(result.get()).getOrThrow()
        } finally { retired.set(true); main.removeCallbacks(request) }
    }

    private fun apkSplits(info: ApplicationInfo, hash: (File) -> String): JSONArray = JSONArray().apply {
        info.splitSourceDirs.orEmpty().sorted().forEach { path ->
            val file = File(path)
            put(JSONObject().put("name", file.name).put("sha256", hash(file)))
        }
    }

    private fun sha256(file: File, deadline: Long): String {
        val size = file.length()
        val modified = file.lastModified()
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val bytes = ByteArray(64 * 1024)
            while (true) {
                remaining(deadline)
                val count = input.read(bytes)
                if (count < 0) break
                digest.update(bytes, 0, count)
            }
        }
        check(size == file.length() && modified == file.lastModified()) { "Artifact changed while hashing." }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun remaining(deadline: Long): Long = (deadline - SystemClock.uptimeMillis()).also {
        check(it > 0) { "Capture exceeded its five-second deadline; no artifact published." }
    }

    companion object {
        private const val TIMEOUT_MS = 5_000L
        private const val SAMPLE_GAP_MS = 100L
    }
}
