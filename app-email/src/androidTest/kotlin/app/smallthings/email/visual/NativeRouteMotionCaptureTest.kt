package app.smallthings.email.visual

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.autofill.AutofillManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import app.smallthings.email.core.ui.navigation.NativeNavigationHost
import app.smallthings.email.core.ui.navigation.NativeRouteRegistry
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Capture hardware frames from the retained route host at the device's existing animation scales. */
@RunWith(AndroidJUnit4::class)
class NativeRouteMotionCaptureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private enum class Passage(val fixture: String, val forward: Boolean) {
        FORWARD("motion-navigation-forward", true),
        BACK("motion-navigation-back", false),
        RAPID_BACK("motion-navigation-rapid-back", false);

        val destination get() = if (forward) OUTGOING else INCOMING
        val depth get() = if (forward) 2 else 1
    }

    @Test fun captureForwardRouteMotion() = captureRoute(Passage.FORWARD)
    @Test fun captureBackRouteMotion() = captureRoute(Passage.BACK)
    @Test fun captureInterruptedRouteMotion() = captureRoute(Passage.RAPID_BACK)

    private fun captureRoute(passage: Passage): Unit = IsolatedVisualDisplay.runIfRequested {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualFixtureScope") == "synthetic-native-motion")
        check(args.getString("visualFixture") == passage.fixture)
        check(args.getString("visualSourceRevision")?.matches(Regex("[0-9a-f]{40}")) == true)
        check(Build.VERSION.SDK_INT >= 29) { "Frame-commit capture requires API29+; no fallback." }
        assertIsolated()
        check(liveActivities().isEmpty()) { "Isolated visual Activity already live." }
        val scales = readScales()
        val expectedScales = when (args.getString("visualMotionSystemScales")) {
            null -> listOf(0.5f, 0.5f, 0.5f)
            "1/1/1" -> listOf(1f, 1f, 1f)
            "0/0/0.5" -> listOf(0f, 0f, 0.5f)
            else -> error("Unsupported existing system animation scales")
        }
        check(scales == expectedScales) { "Expected existing $expectedScales scales, found $scales." }
        if (passage != Passage.FORWARD || scales == listOf(1f, 1f, 1f)) {
            check(args.getString("visualDisplayIsolation") == "private-own-focus")
        }
        var owner: FragmentActivity? = null
        var navigation: NativeNavigationHost? = null
        var sampler: Sampler? = null
        val artifacts = mutableListOf<File>()
        var completed = false
        var expectedWindow: MotionWindowConfiguration? = null
        try {
            val activity = IsolatedVisualDisplay.startActivity(Intent().apply {
                component = ComponentName(VisualFixtureAdapter.expectedPackage,
                    "app.smallthings.email.visual.VisualFixtureActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }) as FragmentActivity
            owner = activity
            lateinit var capture: WindowCapture
            capture = WindowCapture(instrumentation) {
                assertIsolated()
                check(readScales() == scales) { "Animation scales changed during fixture." }
                capture.onMain {
                    assertOwnWindow(activity)
                    expectedWindow?.let { check(windowConfiguration(activity) == it) { "Motion Window configuration changed." } }
                    assertSyntheticEditors(activity)
                }
            }
            var finishes = 0
            val finishRoute: () -> Unit = { finishes++ }
            var outgoingCreations = 0
            var backDispatches = 0
            var backDispatchNanos = 0L
            var formBackEvents = 0
            var formBackEffects = 0
            lateinit var handleFormBack: () -> Unit
            val host = capture.onMain {
                activity.window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                activity.getSystemService(AutofillManager::class.java)?.cancel()
                val registry = NativeRouteRegistry().apply {
                    register(INCOMING) { scope ->
                        ServerVisualFixtures.create(activity, "server-incoming", scope.lifecycleOwner)
                    }
                    register(OUTGOING) { scope ->
                        outgoingCreations++
                        ServerVisualFixtures.create(
                            activity, "server-outgoing", scope.lifecycleOwner,
                            onOutgoingBackEvent = { formBackEvents++ },
                            onOutgoingBack = { handleFormBack() },
                        ).also {
                            check(it.alpha == 1f && it.translationX == 0f) { "Outgoing fixture baseline changed." }
                        }
                    }
                }
                NativeNavigationHost(activity, registry, activity, INCOMING, onFinish = finishRoute).also {
                    navigation = it
                    it.isFocusableInTouchMode = true
                    activity.setContentView(it)
                    it.requestFocus()
                }
            }
            await("Initial actual route did not attach.") {
                capture.onMain {
                    host.isAttachedToWindow && host.hasWindowFocus() && host.width > 0 &&
                        host.height > 0 && host.childCount == 1 && host.getChildAt(0).isLaidOut &&
                        ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(activity) == Stage.RESUMED
                }
            }
            val incoming = capture.onMain { host.getChildAt(0) }
            val server = capture.onMain {
                views(incoming).filterIsInstance<EditText>().single { it.text.toString() == "imap.example.invalid" }.also {
                    if (!passage.forward) it.setSelection(2, 5)
                }
            }
            lateinit var outgoing: View
            fun forward() {
                check(host.currentRoute == INCOMING && host.backStackSize == 1 && host.getChildAt(0) === incoming)
                host.navigate(OUTGOING)
                outgoing = host.getChildAt(0)
                check(!incoming.isAttachedToWindow && host.childCount == 1)
                host.requestFocus()
                activity.getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
            }
            fun back() {
                IsolatedVisualDisplay.beforeLocalInput(activity, activity.window.decorView)
                backDispatches++
                backDispatchNanos = SystemClock.elapsedRealtimeNanos()
                activity.onBackPressedDispatcher.onBackPressed()
            }
            if (passage == Passage.BACK) {
                capture.onMain { forward() }
                await("Forward route did not settle before Back.") {
                    capture.onMain {
                        val route = outgoing
                        route.isLaidOut && route.alpha == 1f && route.translationX == 0f
                    }
                }
            }
            val observation = capture.onMain {
                assertOwnWindow(activity)
                assertSyntheticEditors(activity)
                expectedWindow = windowConfiguration(activity)
                Sampler(activity, host, checkNotNull(expectedWindow), passage).also { observer ->
                    sampler = observer
                    handleFormBack = {
                        observer.onFormBack(outgoing) {
                            formBackEffects++
                            check(formBackEvents == 1 && formBackEffects == 1 && backDispatches == 1)
                            // AccountSetupNavHost routes the form effect through this same callback.
                            if (!host.popBackStack()) finishRoute()
                            check(host.getChildAt(0) === incoming && !outgoing.isAttachedToWindow)
                            check(outgoing.alpha == 1f && outgoing.translationX == 0f)
                            host.requestFocus()
                        }
                    }
                    when (passage) {
                        Passage.FORWARD -> observer.start(::forward)
                        Passage.BACK -> observer.start(::back)
                        Passage.RAPID_BACK -> {
                            forward()
                            observer.interruptCommittedEntrance(::back)
                        }
                    }
                }
            }
            check(observation.done.await(4, TimeUnit.SECONDS)) {
                "Motion observation timed out: dispatches=$backDispatches, form Back events=$formBackEvents, effects=$formBackEffects."
            }
            observation.failure.get()?.let { throw it }
            assertIsolated()
            check(readScales() == scales)
            val transient = checkNotNull(observation.bitmap)
            val trace = capture.onMain {
                assertOwnWindow(activity)
                assertSyntheticEditors(activity)
                val expected = if (passage.forward) outgoing else incoming
                check(host.currentRoute == passage.destination && host.backStackSize == passage.depth)
                check(host.childCount == 1 && host.getChildAt(0) === expected && host.hasWindowFocus())
                check(expected.alpha == 1f && expected.translationX == 0f)
                check(server.isAttachedToWindow == !passage.forward && server.text.toString() == "imap.example.invalid")
                if (!passage.forward) {
                    check(server.selectionStart == 2 && server.selectionEnd == 5) { "Retained editor selection changed after Back." }
                    check(!outgoing.isAttachedToWindow && outgoing.alpha == 1f && outgoing.translationX == 0f)
                }
                val expectedBackDispatches = if (passage.forward) 0 else 1
                check(finishes == 0 && outgoingCreations == 1 && backDispatches == expectedBackDispatches)
                check(formBackEvents == expectedBackDispatches && formBackEffects == expectedBackDispatches)
                observation.metadata(backDispatchNanos).put("backDispatches", backDispatches).put("finishCallbacks", finishes)
                    .put("formBackEvents", formBackEvents).put("formBackEffects", formBackEffects)
                    .put("outgoingCreations", outgoingCreations).put("retainedIncomingRestored", !passage.forward)
            }
            val prefix = if (passage.forward) "motion-navigation" else passage.fixture
            val settled = capture.captureActivity(activity, "$prefix-settled")
            artifacts += settled
            artifacts += File(settled.parentFile, settled.nameWithoutExtension + ".json")
            val png = File(settled.parentFile, "fork-$prefix-transient-${SystemClock.uptimeMillis()}.png")
            artifacts += png
            png.outputStream().use { check(transient.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val settledMetadata = JSONObject(artifacts[1].readText())
            val metadata = JSONObject(settledMetadata.toString())
                .put("fixture", passage.fixture)
                .put("status", "captured-unreviewed")
                .put("captureMethod", "PixelCopy.Window.transient+" + settledMetadata.getString("captureMethod") + ".settled")
                .put("png", png.name).put("pngSha256", sha256(png))
                .put("colorSpace", transient.colorSpace?.name ?: "unknown")
                .put("wholeDisplayCapture", false)
                .put("animationScalesBefore", JSONArray(scales))
                .put("animationScalesAfter", JSONArray(readScales()))
                .put("frameworkAnimatorScale", if (Build.VERSION.SDK_INT >= 33) ValueAnimator.getDurationScale().toDouble() else JSONObject.NULL)
                .put("motion", trace)
                .put("transientPng", png.name)
                .put("transientPngSha256", sha256(png))
                .put("settledPng", settled.name)
                .put("settledPngSha256", sha256(settled))
                .put("settledMetadata", artifacts[1].name)
                .put("coverage", when (passage) {
                    Passage.FORWARD -> "Forward retained-host route entrance."
                    Passage.BACK -> "Back from a settled route to the retained form."
                    Passage.RAPID_BACK -> "Back during a committed, active forward entrance to the retained form."
                })
            val json = File(settled.parentFile, png.nameWithoutExtension + ".json")
            artifacts += json
            json.writeText(metadata.toString(2) + "\n")
            assertIsolated()
            check(readScales() == scales)
            capture.onMain {
                    assertOwnWindow(activity)
                    expectedWindow?.let { check(windowConfiguration(activity) == it) { "Motion Window configuration changed." } }
                    assertSyntheticEditors(activity)
                }
            completed = true
            instrumentation.sendStatus(0, Bundle().apply {
                putString("visualMotionPng", png.absolutePath)
                putString("visualMotionMetadata", json.absolutePath)
            })
        } finally {
            try {
                onMain {
                    sampler?.close()
                    navigation?.close()
                    owner?.let { it.setContentView(FrameLayout(it)); it.finish() }
                }
                owner?.let { activity ->
                    await("Motion Activity did not finish.") { onMain { activity.isDestroyed } }
                }
                check(liveActivities().isEmpty()) { "Unexpected visual Activity remains live." }
                assertIsolated()
                check(readScales() == scales) { "Animation scales changed; fixture never writes them." }
            } catch (failure: Throwable) {
                completed = false
                throw failure
            } finally {
                if (!completed) artifacts.forEach { it.delete() }
            }
        }
    }

    private inner class Sampler(
        private val owner: FragmentActivity,
        private val host: NativeNavigationHost,
        private val initialWindow: MotionWindowConfiguration,
        private val passage: Passage,
    ) : AutoCloseable {
        val done = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        var bitmap: Bitmap? = null
            private set
        private val frames = JSONArray()
        private var interruption: JSONObject? = null
        private var interruptedStartX = Float.NaN
        private var formBackNanos = 0L
        private var interruptObserver: ViewTreeObserver? = null
        private var interruptDraw: ViewTreeObserver.OnPreDrawListener? = null
        private var interruptCommit: Runnable? = null
        private var requested = false
        private var commitScheduled = false
        private var commitObserver: android.view.ViewTreeObserver? = null
        private var commitCallback: Runnable? = null
        private var eligibleFrameNanos = 0L
        private var eligibleElapsedMs = 0.0
        private var initialX = Float.NaN
        private var eligibleX = Float.NaN
        private var requestX = Float.NaN
        private var callbackX = Float.NaN
        private var eligibleAlpha = Float.NaN
        private var commitElapsedMs = 0.0
        private var requestElapsedMs = 0.0
        private var copyFinished = false
        private var settledFrames = 0
        private var stopped = false
        private var started = 0L
        private var requestAlpha = Float.NaN
        private var callbackAlpha = Float.NaN
        private var routeView: View? = null
        private var token: android.os.IBinder? = null
        private val callback = Choreographer.FrameCallback { frame -> sample(frame) }

        // Dispatch Back only after an actual intermediate forward frame commits, while its
        // view is still moving. The destination sampler starts synchronously with Back.
        fun interruptCommittedEntrance(back: () -> Unit) {
            assertBoundWindow()
            val decor = owner.window.decorView
            val outgoing = host.getChildAt(0)
            val forwardSign = if (host.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1 else 1
            val observer = decor.viewTreeObserver
            check(observer.isAlive && decor.isHardwareAccelerated && host.currentRoute == OUTGOING)
            val startX = outgoing.translationX
            interruptedStartX = startX
            check(outgoing.alpha == 1f && startX * forwardSign > 0f)
            interruptObserver = observer
            val draw = object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (stopped) return true
                    val alpha = outgoing.alpha
                    val x = outgoing.translationX
                    if (outgoing.isLaidOut && alpha == 1f && isIntermediate(x, startX, minimumRemaining = .15f)) {
                        observer.removeOnPreDrawListener(this)
                        interruptDraw = null
                        val commit = Runnable {
                            val committedAt = SystemClock.elapsedRealtimeNanos()
                            decor.post {
                                if (!stopped) {
                                    try {
                                        assertBoundWindow()
                                        check(outgoing === host.getChildAt(0) && outgoing.isAttachedToWindow &&
                                            host.currentRoute == OUTGOING && host.backStackSize == 2)
                                        check(outgoing.alpha == 1f && isIntermediate(outgoing.translationX, startX)) {
                                            "Forward route settled before the interruption."
                                        }
                                        interruption = JSONObject().put("initialTranslationXPx", startX.toDouble())
                                            .put("committedAlpha", alpha.toDouble())
                                            .put("committedTranslationXPx", x.toDouble())
                                            .put("commitNanos", committedAt)
                                            .put("alphaAtBack", outgoing.alpha.toDouble())
                                            .put("translationXAtBackPx", outgoing.translationX.toDouble())
                                        start(back)
                                    } catch (error: Throwable) { fail(error) }
                                }
                            }
                        }
                        interruptCommit = commit
                        observer.registerFrameCommitCallback(commit)
                    }
                    return true
                }
            }
            interruptDraw = draw
            observer.addOnPreDrawListener(draw)
            decor.invalidate()
        }

        fun start(navigate: () -> Unit) {
            assertBoundWindow()
            check(owner.window.decorView.isHardwareAccelerated) { "Frame-commit capture needs hardware rendering." }
            token = owner.window.decorView.windowToken
            started = SystemClock.elapsedRealtimeNanos()
            navigate()
            if (passage.forward) observeDestination()
        }

        // Activity Back reaches the form first. Start sampling when its effect actually switches
        // the route. The overall trace keeps its original start, including pre-input checks.
        fun onFormBack(outgoing: View, pop: () -> Unit) {
            val effectNanos = SystemClock.elapsedRealtimeNanos()
            if (stopped) return
            try {
                assertBoundWindow()
                check(!passage.forward && started != 0L && formBackNanos == 0L)
                check(host.currentRoute == OUTGOING && host.backStackSize == 2 && host.getChildAt(0) === outgoing)
                if (passage == Passage.RAPID_BACK) {
                    check(outgoing.alpha == 1f && isIntermediate(outgoing.translationX, interruptedStartX)) {
                        "Forward route settled before the Back effect reached the navigation host."
                    }
                    checkNotNull(interruption).put("translationXAtEffectPx", outgoing.translationX.toDouble())
                }
                formBackNanos = effectNanos
                pop()
                observeDestination()
            } catch (error: Throwable) { fail(error) }
        }

        private fun observeDestination() {
            routeView = host.getChildAt(0)
            val route = checkNotNull(routeView)
            val forwardSign = if (host.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1 else 1
            val sign = if (passage.forward) forwardSign else -forwardSign
            initialX = route.translationX
            check(route.alpha == 1f && initialX * sign > 0f) { "Route must start visible and displaced in its expected direction." }
            Choreographer.getInstance().postFrameCallback(callback)
        }

        private fun sample(frame: Long) {
            if (stopped) return
            try {
                assertBoundWindow()
                check(owner.window.decorView.windowToken == token)
                val route = checkNotNull(routeView)
                assertDestination(route)
                check(!commitScheduled || commitObserver?.isAlive == true) { "Frame-commit observer died." }
                val elapsed = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                check(elapsed < 2500 && frames.length() < 240) { "Motion did not settle within bounded observation." }
                frames.put(JSONObject().put("frameNanos", frame).put("elapsedMs", elapsed)
                    .put("alpha", route.alpha.toDouble()).put("translationXPx", route.translationX.toDouble()))
                check(route.alpha == 1f) { "Route opacity changed while sliding." }
                if (!commitScheduled && route.isLaidOut && isIntermediate(route.translationX, initialX, minimumRemaining = .15f)) {
                    scheduleCommittedTransient(route, frame)
                }
                if (abs(route.alpha - 1f) < 0.001f && abs(route.translationX) < 0.001f) settledFrames++ else settledFrames = 0
                if (settledFrames >= 3 && copyFinished) {
                    check(requested && bitmap != null) { "No proven transient Window frame." }
                    stopped = true
                    done.countDown()
                } else Choreographer.getInstance().postFrameCallback(callback)
            } catch (error: Throwable) { fail(error) }
        }

        private fun scheduleCommittedTransient(route: View, frameNanos: Long) {
            val decor = owner.window.decorView
            check(decor.isHardwareAccelerated)
            commitScheduled = true
            eligibleFrameNanos = frameNanos
            eligibleElapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
            eligibleAlpha = route.alpha
            eligibleX = route.translationX
            val observer = decor.viewTreeObserver
            check(observer.isAlive)
            commitObserver = observer
            val committed = Runnable {
                val committedAt = SystemClock.elapsedRealtimeNanos()
                decor.post {
                    if (!stopped) {
                        try {
                            assertBoundWindow()
                            check(observer.isAlive && decor.windowToken == token)
                            assertDestination(route)
                            check(route.alpha == 1f && isIntermediate(route.translationX, initialX, minimumRemaining = .15f)) {
                                "Committed frame arrived too late for a proven transient copy."
                            }
                            commitElapsedMs = (committedAt - started) / 1_000_000.0
                            requestTransient(route)
                        } catch (error: Throwable) { fail(error) }
                    }
                }
            }
            commitCallback = committed
            observer.registerFrameCommitCallback(committed)
            decor.invalidate() // Request a real draw/commit; never alter motion or its duration.
        }

        private fun requestTransient(route: View) {
            assertSyntheticEditors(owner)
            requested = true
            requestAlpha = route.alpha
            requestX = route.translationX
            requestElapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
            val decor = owner.window.decorView
            val image = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
            try {
                PixelCopy.request(owner.window, image, { status ->
                if (stopped) { image.recycle(); return@request }
                try {
                    check(status == PixelCopy.SUCCESS) { "Exact transient Window copy failed." }
                    assertBoundWindow()
                    check(owner.window.decorView.windowToken == token)
                    assertDestination(route)
                    assertSyntheticEditors(owner)
                    callbackAlpha = route.alpha
                    callbackX = route.translationX
                    check(callbackAlpha == 1f && isIntermediate(callbackX, initialX)) {
                        "Window copy completed after settling; transient evidence rejected."
                    }
                    bitmap = image
                    copyFinished = true
                } catch (error: Throwable) { image.recycle(); fail(error) }
                }, Handler(Looper.getMainLooper()))
            } catch (error: Throwable) {
                image.recycle()
                throw error
            }
        }

        fun metadata(backDispatchNanos: Long): JSONObject = JSONObject()
            .put("renderer", "NativeNavigationHost")
            .put("windowConfiguration", JSONObject().put("widthPx", initialWindow.width)
                .put("heightPx", initialWindow.height).put("xPx", initialWindow.x).put("yPx", initialWindow.y)
                .put("densityDpi", initialWindow.densityDpi).put("fontScale", initialWindow.fontScale.toDouble())
                .put("localeTags", initialWindow.localeTags).put("uiMode", initialWindow.uiMode)
                .put("orientation", initialWindow.orientation).put("rotation", initialWindow.rotation)
                .put("timeZoneId", initialWindow.timeZoneId).put("themeManagerAppTheme", initialWindow.themeManagerAppTheme))
            .put("fromRoute", if (passage.forward) INCOMING else OUTGOING).put("toRoute", passage.destination)
            .put("interruptedForward", interruption ?: JSONObject.NULL)
            .put("dispatchToBackEffectMs", if (formBackNanos == 0L) JSONObject.NULL else (formBackNanos - backDispatchNanos) / 1_000_000.0)
            .put("baselineAlpha", 1.0).put("baselineTranslationXPx", 0.0)
            .put("bufferGate", "hardware-decor-frame-commit-before-PixelCopy")
            .put("initialTranslationXPx", initialX.toDouble()).put("eligibleTranslationXPx", eligibleX.toDouble())
            .put("transientRequestTranslationXPx", requestX.toDouble()).put("transientCallbackTranslationXPx", callbackX.toDouble())
            .put("eligibleFrameNanos", eligibleFrameNanos)
            .put("eligibleElapsedMs", eligibleElapsedMs).put("eligibleAlpha", eligibleAlpha.toDouble())
            .put("frameCommitElapsedMs", commitElapsedMs).put("requestElapsedMs", requestElapsedMs)
            .put("transientRequestAlpha", requestAlpha.toDouble())
            .put("transientCallbackAlpha", callbackAlpha.toDouble())
            .put("settledFrameCount", settledFrames)
            .put("frames", frames)

        // Signed ratio covers forward, Back and RTL. Exclude both endpoints from the capture.
        private fun isIntermediate(x: Float, startX: Float, minimumRemaining: Float = 0f): Boolean {
            val remaining = x / startX
            return remaining > minimumRemaining && remaining < 1f
        }

        private fun assertDestination(route: View) {
            check(host.isAttachedToWindow && host.childCount == 1 && route.isAttachedToWindow &&
                host.currentRoute == passage.destination && host.backStackSize == passage.depth && host.getChildAt(0) === route)
        }

        private fun assertBoundWindow() {
            assertOwnWindow(owner)
            check(windowConfiguration(owner) == initialWindow) { "Motion Window configuration changed." }
        }

        private fun fail(error: Throwable) {
            failure.compareAndSet(null, error)
            stopped = true
            Choreographer.getInstance().removeFrameCallback(callback)
            done.countDown()
        }

        override fun close() {
            stopped = true
            interruptObserver?.takeIf { it.isAlive }?.let { observer ->
                interruptDraw?.let { observer.removeOnPreDrawListener(it) }
                interruptCommit?.let { observer.unregisterFrameCommitCallback(it) }
            }
            commitObserver?.takeIf { it.isAlive }?.let { observer ->
                commitCallback?.let { observer.unregisterFrameCommitCallback(it) }
            }
            Choreographer.getInstance().removeFrameCallback(callback)
            bitmap?.recycle()
            bitmap = null
            // A queued PixelCopy owns its bitmap; its callback recycles it when stopped.
        }
    }

    private data class MotionWindowConfiguration(
        val width: Int, val height: Int, val x: Int, val y: Int,
        val densityDpi: Int, val fontScale: Float, val localeTags: String,
        val uiMode: Int, val orientation: Int, val rotation: Int?,
        val timeZoneId: String, val themeManagerAppTheme: String, val ownedDisplay: String?,
    )

    private fun windowConfiguration(owner: Activity): MotionWindowConfiguration {
        check(Looper.myLooper() == Looper.getMainLooper())
        val decor = owner.window.decorView
        val position = IntArray(2)
        decor.getLocationOnScreen(position)
        val config = owner.resources.configuration
        return MotionWindowConfiguration(
            decor.width, decor.height, position[0], position[1], config.densityDpi, config.fontScale,
            config.locales.toLanguageTags(), config.uiMode, config.orientation, decor.display?.rotation,
            java.util.TimeZone.getDefault().id, VisualFixtureAdapter.effectiveAppTheme(),
            IsolatedVisualDisplay.snapshot(owner, decor),
        )
    }

    private fun assertIsolated() {
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertEmptyFixture(context)
        for (permission in listOf(Manifest.permission.INTERNET, Manifest.permission.READ_CONTACTS)) {
            check(context.checkSelfPermission(permission) == PackageManager.PERMISSION_DENIED)
        }
    }

    private fun assertOwnWindow(owner: Activity) {
        IsolatedVisualDisplay.snapshot(owner, owner.window.decorView)
        check(owner.packageName == VisualFixtureAdapter.expectedPackage)
        check(owner.applicationInfo.uid == android.os.Process.myUid() && !owner.isFinishing && !owner.isDestroyed)
        check(ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(owner) == Stage.RESUMED)
        val decor = owner.window.decorView
        check(decor.context.packageName == owner.packageName && decor.isAttachedToWindow && decor.isShown &&
            decor.hasWindowFocus() && decor.windowVisibility == View.VISIBLE && decor.width > 0 && decor.height > 0 &&
            decor.windowToken != null)
    }

    private fun assertSyntheticEditors(owner: Activity) {
        val noCertificate = owner.getString(
            app.smallthings.email.compat.feature.account.server.settings.R.string.account_server_settings_client_certificate_none_selected,
        )
        check(views(owner.window.decorView).filterIsInstance<EditText>().all {
            // Both inert server fixtures have a null certificate alias. Their read-only native
            // certificate field renders this localized placeholder, not an account/editor value.
            val certificatePlaceholder = it.javaClass == smallthingz.ui.components.NativeTextField::class.java &&
                it.keyListener == null && it.text.toString() == noCertificate
            it.text.isNullOrEmpty() || it.text.toString() in ServerVisualFixtures.permittedEditableValues ||
                certificatePlaceholder
        }) { "Unexpected own-window editor content; no artifact may be retained." }
    }

    private fun readScales() = readMotionScales(instrumentation.targetContext)

    private fun liveActivities(): List<Activity> = onMain {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        Stage.values().filter { it != Stage.DESTROYED }.flatMap { monitor.getActivitiesInStage(it) }
            .distinct().filter { it.packageName == VisualFixtureAdapter.expectedPackage }
    }

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(views(root.getChildAt(index)))
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }

    private fun await(message: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (!ready()) {
            assertIsolated()
            check(SystemClock.uptimeMillis() < deadline) { message }
            SystemClock.sleep(50)
        }
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private companion object {
        const val INCOMING = "visual/motion/incoming"
        const val OUTGOING = "visual/motion/outgoing"
    }
}

internal fun readMotionScales(context: Context): List<Float> = listOf(
    Settings.Global.WINDOW_ANIMATION_SCALE, Settings.Global.TRANSITION_ANIMATION_SCALE,
    Settings.Global.ANIMATOR_DURATION_SCALE,
).map { key ->
    val stored = Settings.Global.getString(context.contentResolver, key)
    if (stored == null) 1f else checkNotNull(stored.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }) {
        "Invalid stored animation scale for $key"
    }
}.also { scales ->
    check(ValueAnimator.areAnimatorsEnabled()) { "Framework animators are disabled." }
    if (Build.VERSION.SDK_INT >= 33) {
        check(ValueAnimator.getDurationScale() == scales.last()) { "Framework animator scale differs from system setting." }
    }
}
