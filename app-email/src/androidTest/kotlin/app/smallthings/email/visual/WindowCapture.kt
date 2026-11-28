package app.smallthings.email.visual

import android.app.Activity
import android.app.Dialog
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

private const val STABLE_SEARCH_MS = 3_000L
private const val STABLE_CONFIRMATION_MS = 150L

/**
 * Captures only a retained app Window. Never falls back to a whole-display screenshot.
 * This helper is packaged exclusively in the instrumentation APK.
 */
internal class WindowCapture(
    private val instrumentation: Instrumentation,
    private val ownedSyntheticAccountIds: () -> List<String> = { emptyList() },
    private val assertFixturePrivacy: () -> Unit,
) {
    val automation: UiAutomation = checkNotNull(
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES),
    ) { "Window capture could not connect; existing accessibility services are left enabled." }

    fun captureActivity(activity: Activity, fixtureId: String): File =
        capture(activity, activity.window, fixtureId, "activity")

    fun captureAccountDropdown(activity: Activity): File {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        check(args.getString("visualFixtureScope") == "isolated-demo-dropdowns")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixture") == "dropdown-account")
        return capture(activity, activity.window, "dropdown-account", "activity", confirmWithinBudget = true)
    }

    fun captureCompactThemeActivity(activity: Activity, fixtureId: String): File {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        check(args.getString("visualFixtureScope") == "synthetic-native-theme")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        val selector = checkNotNull(args.getString("visualFixture"))
        check(selector in setOf("native-theme-selector-light", "native-theme-selector-dark"))
        check(fixtureId == selector || fixtureId == "$selector-menu")
        return capture(activity, activity.window, fixtureId, "activity", confirmWithinBudget = true)
    }

    fun captureDialog(owner: Activity, dialog: Dialog, fixtureId: String): File {
        check(onMain { dialog.isShowing }) { "Fixture dialog is not showing." }
        return capture(owner, checkNotNull(dialog.window), fixtureId, "dialog")
    }

    /** Exact current-process popup/dialog Window surface; no display screenshot or hidden APIs. */
    fun captureViewWindow(owner: Activity, decor: View, fixtureId: String): File {
        check(Build.VERSION.SDK_INT >= 34) { "Window-from-View PixelCopy requires API 34." }
        return capture(owner, null, fixtureId, "window-from-view", decor)
    }

    /** Captures a synthetic recipient popup whose owning Activity retains focus. */
    fun captureAnchoredPopup(owner: Activity, decor: View, fixtureId: String, hasFixtureRows: (View) -> Boolean): File {
        check(Build.VERSION.SDK_INT >= 34) { "Window-from-View PixelCopy requires API 34." }
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        check(args.getString("visualFixtureScope") == "isolated-demo-recipient-popups")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(fixtureId == "compose-recipient-alternates" || fixtureId == "compose-recipient-autocomplete")
        return capture(owner, null, fixtureId, "anchored-popup", decor, hasFixtureRows)
    }

    private fun capture(
        owner: Activity,
        window: Window?,
        fixtureId: String,
        kind: String,
        decor: View = checkNotNull(window).decorView,
        hasFixtureRows: ((View) -> Boolean)? = null,
        confirmWithinBudget: Boolean = false,
    ): File {
        require(fixtureId.matches(Regex("[a-z0-9_-]+"))) { "Unsafe fixture identifier." }
        assertFixturePrivacy()
        awaitDraw(decor)
        instrumentation.waitForIdleSync()
        val readState = { snapshot(owner, decor, window == null, hasFixtureRows) }
        val before = readState()
        val confirmed = if (confirmWithinBudget) awaitConfirmedStableWindow(window, decor, before, readState) else null
        val first = confirmed?.first ?: awaitStableWindow(window, decor, before, readState)
        try {
            val second = confirmed?.second ?: captureConfirmation(window, decor, before, readState)
            try {
                check(first.width == second.width && first.height == second.height && first.sameAs(second)) {
                    if (first.width == second.width && first.height == second.height) {
                        reportChangedPixels(first, second)
                    }
                    "Fixture pixels have not settled; no screenshot was saved."
                }
                check(first.width > 0 && first.height > 0)
                val context = instrumentation.targetContext
                val output = File(context.filesDir, "visual-captures").apply { check(isDirectory || mkdirs()) }
                val stem = "${VisualFixtureAdapter.sourceKind}-$fixtureId-${SystemClock.uptimeMillis()}"
                val png = File(output, "$stem.png")
                val json = File(output, "$stem.json")
                try {
                    png.outputStream().use { check(first.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
                    val syntheticIds = ownedSyntheticAccountIds().sorted()
                    check(syntheticIds.distinct().size == syntheticIds.size)
                    val metadata = JSONObject()
                        .put("status", "captured-unreviewed")
                        .put("fixture", fixtureId)
                        .put("fixtureVersion", 3)
                        .put("fixtureScope", args.getString("visualFixtureScope", "unspecified"))
                        .put("sourceKind", VisualFixtureAdapter.sourceKind)
                        .put("sourceBaseCommit", VisualFixtureAdapter.baseCommit)
                        .put("sourceRevision", args.getString("visualSourceRevision", "unrecorded"))
                        .put("applicationId", context.packageName)
                        .put("applicationUid", context.applicationInfo.uid)
                        .put("processUid", android.os.Process.myUid())
                        .put("activityClass", owner.javaClass.name)
                        .put("windowKind", kind)
                        .put("ownedDisplay", before.ownedDisplay?.let(::JSONObject) ?: JSONObject.NULL)
                        .put("captureMethod", if (window == null) "PixelCopy.Request.Builder.ofWindow.View" else if (Build.VERSION.SDK_INT >= 34) "UiAutomation.Window" else "PixelCopy.Window")
                        .put("png", png.name)
                        .put("pngSha256", sha256(png))
                        .put("apkSha256", sha256(File(context.applicationInfo.sourceDir)))
                        .put("widthPx", first.width)
                        .put("heightPx", first.height)
                        .put("decorWidthPx", before.width)
                        .put("decorHeightPx", before.height)
                        .put("densityDpi", before.densityDpi)
                        .put("fontScale", before.fontScale.toDouble())
                        .put("localeTags", before.localeTags)
                        .put("timeZoneId", before.timeZoneId)
                        .put("nightMode", before.nightMode)
                        .put("themeManagerAppTheme", before.effectiveAppTheme)
                        .put("effectiveAppTheme", when (before.nightMode) {
                            Configuration.UI_MODE_NIGHT_YES -> "dark"
                            Configuration.UI_MODE_NIGHT_NO -> "light"
                            else -> "undefined"
                        })
                        .put("activityLocalNightMode", onMain {
                            (owner as? androidx.appcompat.app.AppCompatActivity)?.delegate?.localNightMode
                                ?: androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_UNSPECIFIED
                        })
                        .put("decorXOnScreenPx", before.x)
                        .put("decorYOnScreenPx", before.y)
                        .put("api", Build.VERSION.SDK_INT)
                        .put("model", Build.MODEL)
                        .put("colorSpace", first.colorSpace?.name ?: "unknown")
                        .put("createdAtEpochMillis", System.currentTimeMillis())
                        .put("initialExistingAccountCount", 0)
                        .put("currentSyntheticAccountCount", syntheticIds.size)
                        .put("ownedSyntheticAccountIds", org.json.JSONArray(syntheticIds))
                        .put("telemetry", "runtime-not-asserted-by-capture; see build graph audit")
                        .put("wholeDisplayCapture", false)
                    before.popupWindowType?.let { type ->
                        metadata.put("popupModality", "non-focusable-owned-subwindow")
                            .put("focusedWindow", "owner-activity")
                            .put("popupWindowType", type)
                            .put("popupParentTokenVerified", true)
                            .put("syntheticPopupRowsVerified", true)
                    }
                    json.writeText(metadata.toString(2) + "\n")
                    // Recheck after encoding as well; a changed foreground must not publish an artifact.
                    check(before == readState())
                    assertFixturePrivacy()
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("visualCapturePng", png.absolutePath)
                        putString("visualCaptureMetadata", json.absolutePath)
                    })
                    return png
                } catch (failure: Throwable) {
                    png.delete()
                    json.delete()
                    throw failure
                }
            } finally {
                second.recycle()
            }
        } finally {
            first.recycle()
        }
    }

    private fun captureConfirmation(
        window: Window?,
        decor: View,
        before: WindowState,
        readState: () -> WindowState,
        deadline: Long? = null,
    ): Bitmap {
        if (deadline != null) check(deadline - SystemClock.uptimeMillis() > STABLE_CONFIRMATION_MS) {
            "Fixture pixels have not settled; no screenshot was saved."
        }
        SystemClock.sleep(STABLE_CONFIRMATION_MS)
        val middle = readState()
        check(before == middle) { "Target window changed before stability sample." }
        if (deadline != null) {
            assertFixturePrivacy()
            check(SystemClock.uptimeMillis() < deadline) { "Fixture pixels have not settled; no screenshot was saved." }
        }
        val confirmation = copyWindow(window, decor, middle)
        try {
            check(before == readState()) { "Target window identity, focus, size or lifecycle changed." }
            assertFixturePrivacy()
            if (deadline != null) check(SystemClock.uptimeMillis() <= deadline) {
                "Fixture pixels have not settled; no screenshot was saved."
            }
            return confirmation
        } catch (failure: Throwable) {
            confirmation.recycle()
            throw failure
        }
    }

    /** Require three matching samples, including final confirmation, within one search budget. */
    private fun awaitConfirmedStableWindow(
        window: Window?,
        decor: View,
        before: WindowState,
        readState: () -> WindowState,
    ): Pair<Bitmap, Bitmap> {
        val deadline = SystemClock.uptimeMillis() + STABLE_SEARCH_MS
        while (true) {
            val first = awaitStableWindow(window, decor, before, readState, deadline)
            var confirmation: Bitmap? = null
            var retained = false
            try {
                val second = captureConfirmation(window, decor, before, readState, deadline).also { confirmation = it }
                if (first.width == second.width && first.height == second.height) {
                    if (first.sameAs(second)) {
                        check(SystemClock.uptimeMillis() <= deadline) {
                            "Fixture pixels have not settled; no screenshot was saved."
                        }
                        retained = true
                        return first to second
                    }
                    reportChangedPixels(first, second)
                }
            } finally {
                if (!retained) {
                    confirmation?.recycle()
                    first.recycle()
                }
            }
        }
    }

    /**
     * Wait for adjacent identical frames without suppressing native animations.
     * The three-second settle budget rejects late frames; each capture backend
     * retains its own existing timeout. The caller still checks one further frame.
     */
    private fun awaitStableWindow(
        window: Window?,
        decor: View,
        before: WindowState,
        readState: () -> WindowState,
        deadline: Long = SystemClock.uptimeMillis() + STABLE_SEARCH_MS,
    ): Bitmap {
        var previous: Bitmap? = null
        try {
            repeat(20) {
                check(SystemClock.uptimeMillis() < deadline) {
                    "Fixture pixels have not settled; no screenshot was saved."
                }
                check(before == readState()) {
                    "Target window changed before stability sample."
                }
                assertFixturePrivacy()
                val current = copyWindow(window, decor, before)
                var retained = false
                try {
                    check(before == readState()) {
                        "Target window identity, focus, size or lifecycle changed."
                    }
                    assertFixturePrivacy()
                    check(SystemClock.uptimeMillis() <= deadline) {
                        "Fixture pixels have not settled; no screenshot was saved."
                    }
                    val previousFrame = previous
                    if (
                        previousFrame != null &&
                        previousFrame.width == current.width && previousFrame.height == current.height &&
                        previousFrame.sameAs(current)
                    ) {
                        retained = true
                        return current
                    }
                    previousFrame?.recycle()
                    previous = current
                    retained = true
                } finally {
                    if (!retained) current.recycle()
                }
                val remaining = deadline - SystemClock.uptimeMillis()
                check(remaining > 0) { "Fixture pixels have not settled; no screenshot was saved." }
                SystemClock.sleep(minOf(150L, remaining))
            }
            error("Fixture pixels have not settled; no screenshot was saved.")
        } finally {
            previous?.recycle()
        }
    }

    /** Report only the geometry of a failed stability comparison, without retaining failed frames. */
    private fun reportChangedPixels(first: Bitmap, second: Bitmap) {
        val width = first.width
        val height = first.height
        fun pixels(bitmap: Bitmap): IntArray {
            val software = if (bitmap.config == Bitmap.Config.HARDWARE) {
                checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))
            } else bitmap
            return try {
                IntArray(width * height).also { software.getPixels(it, 0, width, 0, 0, width, height) }
            } finally {
                if (software !== bitmap) software.recycle()
            }
        }
        val a = pixels(first)
        val b = pixels(second)
        val bounds = android.graphics.Rect()
        var count = 0
        for (i in a.indices) if (a[i] != b[i]) {
            val x = i % width
            val y = i / width
            bounds.union(x, y, x + 1, y + 1)
            count++
        }
        instrumentation.sendStatus(0, Bundle().apply {
            putString("visualUnstablePixels", "count=$count bounds=${bounds.toShortString()} frame=${width}x$height")
        })
    }

    private data class WindowState(
        val token: IBinder,
        val width: Int,
        val height: Int,
        val activityClass: String,
        val x: Int,
        val y: Int,
        val densityDpi: Int,
        val fontScale: Float,
        val localeTags: String,
        val nightMode: Int,
        val effectiveAppTheme: String,
        val timeZoneId: String,
        val ownedDisplay: String?,
        val popupWindowType: Int?,
    )

    private fun snapshot(
        owner: Activity,
        decor: View,
        fromView: Boolean,
        hasFixtureRows: ((View) -> Boolean)?,
    ): WindowState = onMain {
        val target = instrumentation.targetContext.packageName
        check(owner.packageName == target && decor.context.packageName == target)
        check(!owner.isFinishing && !owner.isDestroyed)
        check(ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(owner) == Stage.RESUMED)
        if (fromView) {
            check(Build.VERSION.SDK_INT >= 34 && decor.rootView === decor)
            check(WindowInspector.getGlobalWindowViews().any { it === decor }) { "Window root is no longer owned by this process." }
            var context: Context? = decor.context
            val visited = mutableSetOf<Context>()
            while (context is ContextWrapper && context !is Activity && visited.add(context)) {
                context = context.baseContext
            }
            check(context === owner) { "Popup Window does not belong to the retained fixture Activity." }
        }
        check(decor.isAttachedToWindow && decor.isShown && decor.windowVisibility == View.VISIBLE)
        check(decor.width > 0 && decor.height > 0)
        val location = IntArray(2)
        decor.getLocationOnScreen(location)
        val ownedDisplay: String?
        val popupWindowType: Int?
        if (hasFixtureRows == null) {
            check(decor.hasWindowFocus()) { "Target window is not focused; capture aborted." }
            ownedDisplay = IsolatedVisualDisplay.snapshot(owner, decor)
            popupWindowType = null
        } else {
            VisualFixtureAdapter.assertIsolatedPackage(owner)
            check(owner.applicationInfo.uid == android.os.Process.myUid())
            check(fromView && !decor.hasWindowFocus())
            val parent = owner.window.decorView
            val display = checkNotNull(parent.display)
            check(parent !== decor && decor.display?.displayId == display.displayId)
            check(WindowInspector.getGlobalWindowViews().filter {
                it.isAttachedToWindow && it.windowVisibility == View.VISIBLE && it.display?.displayId == display.displayId
            }.all { it === parent || it === decor }) { "An unexpected window is present on the popup display." }
            val params = decor.layoutParams as? WindowManager.LayoutParams
                ?: error("Popup window has no WindowManager.LayoutParams.")
            popupWindowType = params.type
            check(popupWindowType == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL ||
                popupWindowType == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL)
            check((params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
            val parentToken = checkNotNull(parent.applicationWindowToken)
            check(parentToken == parent.windowToken && params.token == parentToken) {
                "Popup WindowManager parent token differs from the retained Activity token."
            }
            ownedDisplay = checkNotNull(IsolatedVisualDisplay.snapshot(owner, parent))
            val bounds = JSONObject(ownedDisplay)
            check(location[0] >= 0 && location[1] >= 0 &&
                location[0] + decor.width <= bounds.getInt("widthPx") &&
                location[1] + decor.height <= bounds.getInt("heightPx"))
            check(hasFixtureRows(decor)) { "Popup no longer contains exactly the synthetic recipient rows." }
        }
        val config = owner.resources.configuration
        WindowState(
            checkNotNull(decor.windowToken), decor.width, decor.height, owner.javaClass.name,
            location[0], location[1], owner.resources.displayMetrics.densityDpi, config.fontScale,
            config.locales.toLanguageTags(), config.uiMode and Configuration.UI_MODE_NIGHT_MASK,
            VisualFixtureAdapter.effectiveAppTheme(),
            java.util.TimeZone.getDefault().id,
            ownedDisplay,
            popupWindowType,
        )
    }

    private fun awaitDraw(view: View) {
        val drawn = CountDownLatch(1)
        lateinit var listener: ViewTreeObserver.OnDrawListener
        onMain {
            listener = ViewTreeObserver.OnDrawListener {
                view.post {
                    if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnDrawListener(listener)
                    drawn.countDown()
                }
            }
            view.viewTreeObserver.addOnDrawListener(listener)
            view.invalidate()
        }
        if (!drawn.await(5, TimeUnit.SECONDS)) {
            onMain {
                val observer = view.viewTreeObserver
                if (observer.isAlive) observer.removeOnDrawListener(listener)
            }
            error("Fixture window did not draw; no screenshot was taken.")
        }
    }

    private fun copyWindow(window: Window?, decor: View, state: WindowState): Bitmap {
        if (window == null) return copyViewWindow(decor, state)
        if (Build.VERSION.SDK_INT >= 34) {
            return checkNotNull(automation.takeScreenshot(window)) { "Target Window screenshot returned null." }
        }
        val bitmap = Bitmap.createBitmap(state.width, state.height, Bitmap.Config.ARGB_8888)
        val copied = CountDownLatch(1)
        var status = PixelCopy.ERROR_UNKNOWN
        try {
            onMain {
                PixelCopy.request(window, bitmap, { result ->
                    status = result
                    copied.countDown()
                }, Handler(Looper.getMainLooper()))
            }
            check(copied.await(5, TimeUnit.SECONDS) && status == PixelCopy.SUCCESS) {
                "PixelCopy did not produce a valid target-window frame."
            }
            return bitmap
        } catch (failure: Throwable) {
            // A timed-out PixelCopy may still hold this bitmap; never recycle it in flight.
            if (copied.count == 0L) bitmap.recycle()
            throw failure
        }
    }

    private fun copyViewWindow(decor: View, state: WindowState): Bitmap {
        check(Build.VERSION.SDK_INT >= 34)
        val copied = CountDownLatch(1)
        val abandoned = AtomicBoolean(false)
        val status = AtomicInteger(PixelCopy.ERROR_UNKNOWN)
        val image = AtomicReference<Bitmap?>(null)
        try {
            onMain {
                check(decor.rootView === decor && decor.isAttachedToWindow &&
                    decor.width == state.width && decor.height == state.height)
                // PixelCopy translates window-local coordinates by the surface insets.
                val request = PixelCopy.Request.Builder.ofWindow(decor)
                    .setSourceRect(android.graphics.Rect(0, 0, state.width, state.height))
                    .build()
                PixelCopy.request(request, decor.context.mainExecutor) { result ->
                    status.set(result.status)
                    if (result.status == PixelCopy.SUCCESS) {
                        val bitmap = result.bitmap
                        if (abandoned.get()) bitmap.recycle() else {
                            image.set(bitmap)
                            if (abandoned.get()) image.getAndSet(null)?.recycle()
                        }
                    }
                    copied.countDown()
                }
            }
            check(copied.await(5, TimeUnit.SECONDS) && status.get() == PixelCopy.SUCCESS) {
                "PixelCopy did not produce the retained popup Window."
            }
            val bitmap = checkNotNull(image.get())
            check(bitmap.width == state.width && bitmap.height == state.height) {
                "Popup copy ${bitmap.width}x${bitmap.height} differs from decor ${state.width}x${state.height}."
            }
            return checkNotNull(image.getAndSet(null))
        } catch (failure: Throwable) {
            abandoned.set(true)
            image.getAndSet(null)?.recycle()
            throw failure
        }
    }

    fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
