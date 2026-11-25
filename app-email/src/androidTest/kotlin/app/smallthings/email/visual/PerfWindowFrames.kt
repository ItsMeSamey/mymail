package app.smallthings.email.visual

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.legacy.ui.R
import org.json.JSONArray
import org.json.JSONObject
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Passive, window-local HWUI metrics. Samples are assigned by intended vsync, not binder delivery time. */
internal class PerfWindowFrames(
    private val capture: WindowCapture,
    private val settingsTimingCohort: String? = null,
    private val accountLayoutCalls: AccountLayoutCallTrace? = null,
) : Application.ActivityLifecycleCallbacks, AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as Application
    private val worker = HandlerThread("email-test-frame-metrics").apply { start() }
    private val handler = Handler(worker.looper)
    private data class Frame(
        val window: String, val windowNumber: Int, val vsync: Long, val total: Long, val deadline: Long,
        val dropped: Int, val phases: LongArray?,
    )
    private data class ActivityMark(val windowNumber: Int, val activity: String, val phase: String, val at: Long)
    private val windowNumbers = IdentityHashMap<Window, Int>()
    private val activityMarks = mutableListOf<ActivityMark>()
    @Volatile private var recordingSettingsOpening = false

    // Called only before settings-launch and each account-open, outside the measured interval.
    fun beginSettingsOpening() {
        check(!recordingSettingsOpening)
        recordingSettingsOpening = true
    }

    // Main thread. The number distinguishes separate Window instances with the same label.
    private fun windowNumber(window: Window): Int = windowNumbers.getOrPut(window) { windowNumbers.size + 1 }
    private data class Binding(val window: Window, val listener: Window.OnFrameMetricsAvailableListener, val draw: ViewTreeObserver.OnPreDrawListener)
    private data class Pose(val at: Long, val translated: Boolean, val translucent: Boolean, val legacyAnimation: Boolean, val x: Float)
    private val frames = mutableListOf<Frame>()
    private val poses = mutableListOf<Pose>()
    private val bindings = mutableListOf<Binding>()

    init {
        check(IsolatedVisualDisplay.isActive())
        capture.onMain { app.registerActivityLifecycleCallbacks(this) }
    }

    /** Main thread. Child dialog windows are registered as soon as their host Fragment starts. */
    fun attach(window: Window, label: String) {
        val decor = window.decorView
        check(decor.context.packageName == app.packageName)
        if (bindings.any { it.window === window }) return
        if (!decor.isAttachedToWindow) {
            decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    view.removeOnAttachStateChangeListener(this)
                    attach(window, label)
                }
                override fun onViewDetachedFromWindow(view: View) = Unit
            })
            return
        }
        check(decor.display?.displayId?.let { it > 0 } == true)
        val number = windowNumber(window)
        val listener = Window.OnFrameMetricsAvailableListener { _, metric, lost ->
            // FrameMetrics is reused by the framework. Copy this frame's stages before returning.
            val phases = if (recordingSettingsOpening) LongArray(framePhases.size) { index ->
                val id = framePhases[index].second
                if (id == FrameMetrics.GPU_DURATION && Build.VERSION.SDK_INT < 31) -1L else metric.getMetric(id)
            } else null
            val frame = Frame(label, number, metric.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
                metric.getMetric(FrameMetrics.TOTAL_DURATION), metric.getMetric(FrameMetrics.DEADLINE), lost, phases)
            synchronized(frames) { frames.add(frame) }
        }
        val draw = ViewTreeObserver.OnPreDrawListener {
            val candidates = listOfNotNull(decor.findViewById<View>(R.id.message_list_container),
                decor.findViewById<View>(R.id.message_view_container), decor.findViewById<View>(R.id.accountSettingsContainer),
                decor.findViewById<View>(android.R.id.content))
            val visible = candidates.flatMap { group ->
                when {
                    group !is ViewGroup -> listOf(group)
                    group.id == R.id.accountSettingsContainer -> buildList {
                        add(group)
                        // The hidden overview stays at index zero while the arriving section animates.
                        for (index in 0 until group.childCount) add(group.getChildAt(index))
                    }
                    else -> listOfNotNull(group, group.getChildAt(0))
                }
            }.filter { it.isShown }
            poses.add(Pose(System.nanoTime(), visible.any { it.translationX != 0f || it.translationY != 0f },
                visible.any { it.alpha in 0f..0.999f }, visible.any { it.animation?.hasEnded() == false },
                visible.maxOfOrNull { kotlin.math.abs(it.translationX) } ?: 0f))
            true
        }
        decor.viewTreeObserver.addOnPreDrawListener(draw)
        window.addOnFrameMetricsAvailableListener(listener, handler)
        bindings.add(Binding(window, listener, draw))
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) {
        check(activity.applicationInfo.uid == Process.myUid() && activity.display?.displayId?.let { it > 0 } == true)
        accountLayoutCalls?.onActivityCreated(activity)
        attach(activity.window, activity.javaClass.simpleName)
    }
    // API 29+ platform callbacks bracket the Activity lifecycle dispatch, including other observers.
    private fun mark(activity: Activity, phase: String) {
        if (recordingSettingsOpening) {
            val at = System.nanoTime()
            activityMarks += ActivityMark(windowNumber(activity.window), activity.javaClass.simpleName, phase, at)
        }
    }

    override fun onActivityPreCreated(activity: Activity, state: Bundle?) = mark(activity, "preCreate")
    override fun onActivityPostCreated(activity: Activity, state: Bundle?) = mark(activity, "postCreate")
    override fun onActivityPreStarted(activity: Activity) = mark(activity, "preStart")
    override fun onActivityPostStarted(activity: Activity) = mark(activity, "postStart")
    override fun onActivityPreResumed(activity: Activity) = mark(activity, "preResume")
    override fun onActivityPostResumed(activity: Activity) = mark(activity, "postResume")

    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    fun report(route: String, pass: Int, start: Long, ready: Long, end: Long, stages: Map<String, Long> = emptyMap()) {
        check(start <= ready && ready <= end)
        // Allow the render thread to deliver completed frames, without extending the measured interval.
        SystemClock.sleep(60)
        val fence = CountDownLatch(1)
        handler.post { fence.countDown() }
        check(fence.await(2, TimeUnit.SECONDS))
        val selected = synchronized(frames) { frames.filter { it.vsync in start..end && it.total > 0 }.sortedBy { it.vsync } }
        val opening = recordingSettingsOpening
        val (drawn, marks) = capture.onMain {
            val marks = if (opening) activityMarks.filter { it.at in start..end } else emptyList()
            if (opening) {
                recordingSettingsOpening = false
                activityMarks.clear()
            }
            poses.filter { it.at in start..end } to marks
        }
        fun ms(nanos: Long) = nanos / 1_000_000.0
        val json = JSONObject().put("route", route).put("pass", pass).put("pid", Process.myPid())
            .put("readyMs", ms(ready - start)).put("endMs", ms(end - start))
            .put("frames", selected.size).put("reportedDrops", selected.sumOf { it.dropped })
            .put("framesOverDeadline", selected.count { it.deadline > 0 && it.total > it.deadline })
            .put("framesWithDeadline", selected.count { it.deadline > 0 }).put("preDraws", drawn.size)
            .put("translatedDraws", drawn.count { it.translated }).put("translucentDraws", drawn.count { it.translucent })
            .put("legacyAnimationDraws", drawn.count { it.legacyAnimation }).put("maxAbsTranslationXPx", drawn.maxOfOrNull { it.x } ?: 0f)
            .put("windowFrames", JSONObject(selected.groupingBy { it.window }.eachCount()))
        val duration = selected.map { it.total }.sorted()
        if (duration.isNotEmpty()) {
            fun percentile(p: Double) = ms(duration[(kotlin.math.ceil(duration.size * p).toInt() - 1).coerceAtLeast(0)])
            json.put("totalMsP50", percentile(.50)).put("totalMsP95", percentile(.95)).put("totalMsMax", ms(duration.last()))
            json.put("firstCompletedFrameMs", ms(selected.minOf { it.vsync + it.total } - start))
        }
        stages.forEach { (name, time) -> if (time >= start) json.put(name, ms(time - start)) }
        if (opening) json.put("settingsOpening", settingsOpening(selected, marks, start))
        settingsTimingCohort?.let { json.put("timingCohort", it).put("baselineComparable", false) }
        instrumentation.sendStatus(0, Bundle().apply { putString("emailRoutePerf", json.toString()) })
    }

    private fun settingsOpening(selected: List<Frame>, marks: List<ActivityMark>, start: Long): JSONObject {
        fun ms(nanos: Long) = nanos / 1_000_000.0
        fun frameDetails(frame: Frame): JSONObject {
            val result = JSONObject().put("intendedVsyncMs", ms(frame.vsync - start))
                .put("completedEstimateMs", ms(frame.vsync + frame.total - start))
                .put("totalMs", ms(frame.total))
                .put("deadlineMs", if (frame.deadline > 0) ms(frame.deadline) else JSONObject.NULL)
            framePhases.forEachIndexed { index, (name, _) ->
                val duration = frame.phases?.get(index) ?: -1L
                result.put(name, if (duration >= 0) ms(duration) else JSONObject.NULL)
            }
            return result
        }
        val windows = JSONArray()
        for ((number, frames) in selected.groupBy { it.windowNumber }) {
            windows.put(JSONObject().put("windowNumber", number).put("window", frames.first().window)
                .put("frames", frames.size).put("reportedDrops", frames.sumOf { it.dropped })
                .put("framesOverDeadline", frames.count { it.deadline > 0 && it.total > it.deadline })
                .put("framesWithDeadline", frames.count { it.deadline > 0 })
                .put("firstIntendedVsyncMs", ms(frames.minOf { it.vsync } - start))
                .put("firstCompleted", frameDetails(frames.minBy { it.vsync + it.total }))
                .put("longest", frameDetails(frames.maxBy { it.total })))
        }
        val lifecycle = JSONArray()
        for (mark in marks) {
            lifecycle.put(JSONObject().put("windowNumber", mark.windowNumber).put("activity", mark.activity)
                .put("phase", mark.phase).put("elapsedMs", ms(mark.at - start)))
        }
        return JSONObject().put("windows", windows).put("activityLifecycle", lifecycle)
            .put("lifecycleCallbacksAvailable", Build.VERSION.SDK_INT >= 29)
    }

    override fun close() {
        capture.onMain {
            app.unregisterActivityLifecycleCallbacks(this)
            bindings.forEach { b ->
                b.window.removeOnFrameMetricsAvailableListener(b.listener)
                val observer = b.window.decorView.viewTreeObserver
                if (observer.isAlive) observer.removeOnPreDrawListener(b.draw)
            }
        }
        worker.quitSafely()
        check(worker.joinAndStopped())
    }

    private fun HandlerThread.joinAndStopped(): Boolean { join(2_000); return !isAlive }

    private companion object {
        // Android's stage durations for each reported frame; GPU work can overlap other stages.
        val framePhases = listOf(
            "unknownDelayMs" to FrameMetrics.UNKNOWN_DELAY_DURATION,
            "inputMs" to FrameMetrics.INPUT_HANDLING_DURATION,
            "animationMs" to FrameMetrics.ANIMATION_DURATION,
            "layoutMeasureMs" to FrameMetrics.LAYOUT_MEASURE_DURATION,
            "drawMs" to FrameMetrics.DRAW_DURATION,
            "syncMs" to FrameMetrics.SYNC_DURATION,
            "commandIssueMs" to FrameMetrics.COMMAND_ISSUE_DURATION,
            "swapBuffersMs" to FrameMetrics.SWAP_BUFFERS_DURATION,
            "gpuMs" to FrameMetrics.GPU_DURATION,
        )
    }
}
