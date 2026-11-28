package app.smallthings.email.readerbenchmark

import android.app.Activity
import android.app.Application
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
import app.smallthings.email.legacy.ui.R
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Passive, window-local HWUI metrics. Samples are assigned by intended vsync, not binder delivery time. */
internal class PerfWindowFrames(
    private val capture: WindowCapture,
) : Application.ActivityLifecycleCallbacks, AutoCloseable {
    private val instrumentation = ReaderBenchmarkRuntime.instrumentation
    private val app = instrumentation.targetContext.applicationContext as Application
    private val worker = HandlerThread("email-test-frame-metrics").apply { start() }
    private val handler = Handler(worker.looper)
    private data class Frame(
        val window: String, val vsync: Long, val total: Long, val deadline: Long, val dropped: Int,
    )
    private data class Binding(val window: Window, val listener: Window.OnFrameMetricsAvailableListener, val draw: ViewTreeObserver.OnPreDrawListener)
    private data class Pose(val at: Long, val translated: Boolean, val translucent: Boolean, val legacyAnimation: Boolean, val x: Float)
    private val frames = mutableListOf<Frame>()
    private val poses = mutableListOf<Pose>()
    private val bindings = mutableListOf<Binding>()
    private val pending = mutableMapOf<View, View.OnAttachStateChangeListener>()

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
            if (decor in pending) return
            val observer = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    view.removeOnAttachStateChangeListener(this)
                    if (pending.remove(view) !== this) return
                    attach(window, label)
                }
                override fun onViewDetachedFromWindow(view: View) = Unit
            }
            pending[decor] = observer
            decor.addOnAttachStateChangeListener(observer)
            return
        }
        check(decor.display?.displayId?.let { it > 0 } == true)
        val listener = Window.OnFrameMetricsAvailableListener { _, metric, lost ->
            val frame = Frame(label, metric.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
                metric.getMetric(FrameMetrics.TOTAL_DURATION), metric.getMetric(FrameMetrics.DEADLINE), lost)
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
        attach(activity.window, activity.javaClass.simpleName)
    }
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
        val drawn = capture.onMain { poses.filter { it.at in start..end } }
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
        instrumentation.sendStatus(0, Bundle().apply { putString("emailRoutePerf", json.toString()) })
    }

    override fun close() {
        capture.onMain {
            app.unregisterActivityLifecycleCallbacks(this)
            pending.forEach { (view, observer) -> view.removeOnAttachStateChangeListener(observer) }
            pending.clear()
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
}
