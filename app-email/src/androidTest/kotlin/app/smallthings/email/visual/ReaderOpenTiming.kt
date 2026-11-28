package app.smallthings.email.visual

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.legacy.ui.messageview.ReaderRouteQaProbe
import java.lang.ref.WeakReference
import org.json.JSONArray
import org.json.JSONObject

/** Owns an observer for the isolated test, with a separate identity for each synthetic click. */
internal class ReaderOpenTiming(private val mode: String, private val capture: WindowCapture) : AutoCloseable {
    private val preHome = mode == PRE_HOME_COHORT
    val backDifferent = if (mode == BackDifferentTiming.COHORT) BackDifferentTiming() else null
    val usesRowTouch get() = preHome || mode == "touch-down-open" || backDifferent != null

    private data class Phase(val name: String, val nanos: Long, val web: WeakReference<WebView>? = null,
        val observerTid: Int? = null)
    private data class Fence(val web: WebView, val documentIsCurrent: () -> Boolean)
    private class Attempt(val decor: View, val matchingWeb: () -> WebView?) {
        val selection = Any()
        val observer: ViewTreeObserver = decor.viewTreeObserver
        val phases = mutableListOf<Phase>()
        val fences = mutableListOf<Fence>()
        var preDraw: ViewTreeObserver.OnPreDrawListener? = null
        var armed: Pair<Fence, Runnable>? = null
        var submitted: Fence? = null
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val phaseLock = Any()
    private val contextPhases = mutableListOf<Phase>()
    private var active: Attempt? = null
    private var complete = emptyList<Phase>()
    private var submittedRenderer: WebView? = null
    private var precedingContextEnd = Long.MIN_VALUE
    private var closed = false

    init {
        capture.onMain { ReaderRouteQaProbe.observe(::recordPhase) }
    }

    fun awaitRequestedReadiness() {
        if (mode != "ready-idle") return
        val deadline = SystemClock.uptimeMillis() + 12_000
        while (true) {
            val warm = synchronized(phaseLock) {
                check(contextPhases.none { it.name == "provider-error" }) { "WebView prewarming reported provider error" }
                contextPhases.any { it.name == "spare-warm-dispatched" }
            }
            if (warm) return
            check(SystemClock.uptimeMillis() < deadline) { "Provider and pristine spare did not warm at inbox idle" }
            SystemClock.sleep(8)
        }
    }

    /** Main thread. Only the synchronous dispatch can claim the selection for this attempt. */
    fun begin(decor: View, matchingWeb: () -> WebView?) {
        val attempt = Attempt(decor, matchingWeb)
        synchronized(phaseLock) {
            check(!closed && active == null)
            active = attempt
        }
        check(decor.isAttachedToWindow && decor.hasWindowFocus() && attempt.observer.isAlive)
        val preDraw = ViewTreeObserver.OnPreDrawListener {
            armOwnedDraw(attempt)
            true
        }
        attempt.preDraw = preDraw
        attempt.observer.addOnPreDrawListener(preDraw)
        if (!usesRowTouch) armSelectionDispatch()
    }

    fun armSelectionDispatch() {
        ReaderRouteQaProbe.select(checkNotNull(active).selection)
    }

    fun endSelectionDispatch() = ReaderRouteQaProbe.select(null)

    fun mark(name: String, at: Long = System.nanoTime(), web: WebView? = null) {
        synchronized(phaseLock) {
            if (!closed) active?.phases?.add(Phase(name, at, web?.takeIf { preHome }?.let(::WeakReference)))
        }
    }

    /** Opaque identity for keeping the independent exact-body check on the same document. */
    fun submittedDocument(web: WebView): Any? {
        val attempt = synchronized(phaseLock) { active } ?: return null
        return attempt.submitted?.takeIf { it.web === web && matchingFence(attempt) === it }
    }

    private fun recordPhase(
        selection: Any?,
        name: String,
        web: WebView?,
        documentIsCurrent: (() -> Boolean)?,
        nanos: Long,
    ) {
        if (selection == null && Looper.myLooper() === Looper.getMainLooper()) backDifferent?.observe(name, web, nanos)
        val observerTid = if (preHome) android.os.Process.myTid() else null
        val attempt = synchronized(phaseLock) {
            if (closed) return
            if (selection == null) {
                val renderer = web?.takeIf { usesRowTouch && name in rowRendererPhases }?.let(::WeakReference)
                contextPhases += Phase(name, nanos, renderer, observerTid)
                return
            }
            val current = active?.takeIf { it.selection === selection } ?: return
            if (Looper.myLooper() === Looper.getMainLooper()) backDifferent?.selectedPhase(name, nanos)
            current.phases += Phase(name, nanos, web?.takeIf { preHome }?.let(::WeakReference), observerTid)
            current
        }
        // Only the production document fence carries a WebView. Worker stages above touch no UI.
        if (web == null || documentIsCurrent == null) return
        check(Looper.myLooper() == Looper.getMainLooper())
        if (web.rootView !== attempt.decor || !attempt.decor.isAttachedToWindow) return
        attempt.fences.removeAll { it.web === web || !it.documentIsCurrent() }
        attempt.fences += Fence(web, documentIsCurrent)
        // The next owned window draw can acknowledge the WebView state after the production fence.
        attempt.decor.postInvalidateOnAnimation()
    }

    private fun matchingFence(attempt: Attempt): Fence? {
        if (!attempt.decor.isAttachedToWindow || !attempt.decor.hasWindowFocus() ||
            attempt.decor.viewTreeObserver !== attempt.observer
        ) return null
        val web = attempt.matchingWeb() ?: return null
        if (!web.isHardwareAccelerated || web.rootView !== attempt.decor) return null
        return attempt.fences.lastOrNull { it.web === web && it.documentIsCurrent() }
    }

    private fun armOwnedDraw(attempt: Attempt) {
        if (!isActive(attempt)) return
        attempt.fences.removeAll { !it.documentIsCurrent() }
        val fence = matchingFence(attempt)
        if (attempt.armed?.first === fence) return
        disarm(attempt)
        if (fence == null || attempt.submitted === fence) return
        mark("matching-exposed-pre-draw")

        lateinit var callback: Runnable
        callback = Runnable {
            val committedAt = System.nanoTime()
            // Recheck on main without making a renderer thread wait for the window.
            val verify = Runnable verifyFrame@{
                if (!isActive(attempt) || attempt.armed?.second !== callback) return@verifyFrame
                attempt.armed = null
                if (matchingFence(attempt) === fence) {
                    attempt.submitted = fence
                    mark("body-frame-submitted", committedAt, fence.web)
                    mark("frame-commit-main-validated")
                } else if (attempt.decor.isAttachedToWindow) {
                    attempt.decor.postInvalidateOnAnimation()
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) verify.run() else mainHandler.post(verify)
        }
        attempt.armed = fence to callback
        attempt.observer.registerFrameCommitCallback(callback)
        mark("window-frame-commit-armed")
    }

    private fun isActive(attempt: Attempt): Boolean = synchronized(phaseLock) { !closed && active === attempt }

    private fun disarm(attempt: Attempt) {
        val armed = attempt.armed ?: return
        attempt.armed = null
        if (attempt.observer.isAlive) attempt.observer.unregisterFrameCommitCallback(armed.second)
    }

    /** Main thread. Retire admission first so an already captured callback cannot join a later attempt. */
    fun end() {
        val attempt = synchronized(phaseLock) {
            val retiring = active
            active = null
            if (retiring != null) {
                complete = retiring.phases.toList()
                submittedRenderer = retiring.submitted?.takeIf { matchingFence(retiring) === it }?.web
            }
            retiring
        }
        try {
            if (attempt != null) {
                try {
                    disarm(attempt)
                } finally {
                    if (attempt.observer.isAlive) attempt.preDraw?.let(attempt.observer::removeOnPreDrawListener)
                    attempt.fences.clear()
                    attempt.submitted = null
                }
            }
        } finally {
            endSelectionDispatch()
        }
    }

    private var preHomeLaunchNanos = 0L

    fun markPreHomeLaunch() {
        check(preHome && preHomeLaunchNanos == 0L)
        preHomeLaunchNanos = System.nanoTime()
    }

    fun report(pass: Int, click: Long, end: Long, profileReady: Long = 0L, sampler: SettingsArtMethodSamples? = null) {
        val (selected, context, renderer) = synchronized(phaseLock) {
            val selected = complete.filter { it.nanos in click..end }
            val context = contextPhases.filter { it.nanos > precedingContextEnd && it.nanos <= end }
            val renderer = submittedRenderer
            complete = emptyList()
            submittedRenderer = null
            precedingContextEnd = end
            Triple(selected, context, renderer)
        }
        val profileBinding = if (preHome) {
            check(pass == 1 && renderer != null && profileReady <= end)
            fun ownedEvent(name: String): Long {
                val event = selected.single { it.name == name }
                check(event.web?.get() === renderer) { "Selected frame changed renderer during profile" }
                return event.nanos
            }
            val background = context.single { it.name == "provider-background-start" }
            val full = context.single { it.name == "provider-start" }
            check(background.nanos in preHomeLaunchNanos..full.nanos && full.nanos <= profileReady) {
                "Provider background and full startup must both belong to the sampled launch"
            }
            checkNotNull(sampler).bindPreHomeTiming(preHomeLaunchNanos, click, ownedEvent("production-visual-fence"),
                ownedEvent("body-frame-submitted"), profileReady)
        } else null
        fun events(phases: List<Phase>): JSONArray = JSONArray().apply {
            val clock = if (usesRowTouch) "msFromDown" else "msFromClick"
            for (phase in phases.sortedBy { it.nanos }) {
                val elapsed = (phase.nanos - click) / 1_000_000.0
                val event = JSONObject().put("name", phase.name).put(clock, elapsed)
                if (preHome) {
                    event.put("observedNanos", phase.nanos)
                    phase.observerTid?.let { tid ->
                        event.put("observerLinuxTid", tid)
                        event.put("observerThreadRole", if (tid == android.os.Process.myPid()) "main" else "non-main")
                    }
                }
                put(event)
                if (renderer != null && phase.web?.get() === renderer && phase.nanos >= click) {
                    put(JSONObject().put("name", "submitted-renderer-${phase.name}").put(clock, elapsed))
                }
            }
        }
        instrumentation.sendStatus(0, Bundle().apply {
            putString(
                "emailReaderOpenPhases",
                JSONObject().put("cohort", mode).put("pass", pass)
                    .apply { if (profileBinding != null) put("profileBinding", profileBinding) }
                    .put("phases", events(selected)).put("contextPhases", events(context)).toString(),
            )
        })
    }

    companion object {
        const val PRE_HOME_COHORT = "touch-down-pre-home-art-diagnostic"
        private val rowRendererPhases = setOf(
            "row-passive-load-dispatched",
            "qa-passive-main-frame-served-inline",
            "row-passive-matching-commit",
        )
    }

    override fun close() {
        synchronized(phaseLock) {
            if (closed) return
            closed = true
        }
        capture.onMain {
            try {
                end()
            } finally {
                backDifferent?.close()
                ReaderRouteQaProbe.observe(null)
            }
        }
    }
}
