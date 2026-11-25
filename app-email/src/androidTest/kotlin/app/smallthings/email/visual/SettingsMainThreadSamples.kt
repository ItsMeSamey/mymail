package app.smallthings.email.visual

import android.app.Instrumentation
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Samples the owned process's main Java stack only during an opt-in Settings opening. */
internal class SettingsMainThreadSamples(private val instrumentation: Instrumentation) : AutoCloseable {
    private enum class Work(val label: String) {
        INFLATION("inflation"),
        HOLDER_CREATION("holderCreation"),
        PREFERENCE_BIND("preferenceBinding"),
        DATA_BIND("settingsDataBinding"),
        PALETTE("paletteResolution"),
        ENVIRONMENT("appearanceEnvironment"),
        FONT("typography"),
        LAYOUT("measureOrLayout"),
        LIFECYCLE("settingsLifecycle"),
        IPC("binderCall"),
        IDLE("looperPoll"),
    }

    private data class Sample(val time: Long, val readNanos: Long, val work: Int, val depthLimited: Boolean)

    private class Attempt(private val main: Thread) {
        private val started = CountDownLatch(1)
        private val samples = ArrayList<Sample>(MAX_SAMPLES)
        @Volatile private var stopped = false
        private var failure: Throwable? = null
        private val worker = Thread(::collect, "email-settings-stack-sampler").apply { isDaemon = true }

        fun begin() {
            worker.start()
            check(started.await(2, TimeUnit.SECONDS)) { "Settings stack sampler did not start" }
        }

        private fun collect() {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                val deadline = System.nanoTime() + MAX_CAPTURE_NS
                started.countDown()
                while (!stopped && samples.size < MAX_SAMPLES && System.nanoTime() < deadline) {
                    SystemClock.sleep(PERIOD_MS)
                    if (stopped || System.nanoTime() >= deadline) break
                    val before = System.nanoTime()
                    val stack = main.stackTrace
                    val readNanos = System.nanoTime() - before
                    samples += Sample(before + readNanos / 2, readNanos, classify(stack), stack.size > MAX_DEPTH)
                }
            } catch (error: Exception) {
                failure = error
            } finally {
                started.countDown()
            }
        }

        fun stop() {
            stopped = true
        }

        fun collectUntil(start: Long, ready: Long): List<Sample> {
            close()
            check(failure == null) { "Failed to sample the owned main thread" }
            return samples.filter { it.time in start..ready }
        }

        fun close() {
            stop()
            worker.join(2_000L)
            check(!worker.isAlive) { "Settings stack sampler did not stop" }
        }
    }

    private val main = Looper.getMainLooper().thread
    private var attempt: Attempt? = null

    init {
        check(IsolatedVisualDisplay.isActive())
        check(instrumentation.targetContext.applicationInfo.uid == Process.myUid())
        VisualFixtureAdapter.assertIsolatedPackage(instrumentation.targetContext)
        check(Thread.currentThread() !== main)
    }

    fun begin() {
        check(attempt == null)
        val current = Attempt(main)
        attempt = current
        current.begin()
    }

    fun stop() {
        checkNotNull(attempt).stop()
    }

    fun report(route: String, pass: Int, start: Long, ready: Long) {
        val samples = checkNotNull(attempt).collectUntil(start, ready)
        attempt = null
        check(samples.isNotEmpty()) { "No app-owned main-thread samples in the Settings opening interval" }
        fun bit(work: Work) = 1 shl work.ordinal
        fun count(work: Work) = samples.count { it.work and bit(work) != 0 }
        fun intersection(first: Work, second: Work) = samples.count {
            it.work and bit(first) != 0 && it.work and bit(second) != 0
        }
        val categories = JSONObject().apply { Work.entries.forEach { put(it.label, bit(it)) } }
        val hits = JSONObject().apply { Work.entries.forEach { put(it.label, count(it)) } }
        val timeline = JSONArray().apply {
            samples.forEach { sample ->
                put(JSONArray().put((sample.time - start) / 1_000L).put(sample.work))
            }
        }
        val data = JSONObject()
            .put("route", route).put("pass", pass).put("pid", Process.myPid())
            .put("scope", "owned-app-main-java-stack").put("baselineComparable", false)
            .put("readyUs", (ready - start) / 1_000L)
            .put("requestedSpacingMs", PERIOD_MS).put("sampleCap", MAX_SAMPLES)
            .put("samples", samples.size).put("depthLimited", samples.count { it.depthLimited })
            .put("unclassified", samples.count { it.work == 0 })
            .put("maxStackReadUs", samples.maxOf { it.readNanos } / 1_000L)
            .put("stackReadUs", samples.sumOf { it.readNanos } / 1_000L)
            .put("inclusiveHits", hits)
            .put("paletteAndBinding", intersection(Work.PALETTE, Work.PREFERENCE_BIND))
            .put("paletteAndLayout", intersection(Work.PALETTE, Work.LAYOUT))
            .put("inflationAndLayout", intersection(Work.INFLATION, Work.LAYOUT))
            .put("bitLabels", categories).put("timeUsAndBits", timeline)
        instrumentation.sendStatus(0, Bundle().apply { putString("emailSettingsMainStacks", data.toString()) })
    }

    override fun close() {
        attempt?.close()
        attempt = null
    }

    private companion object {
        const val PERIOD_MS = 12L
        const val MAX_DEPTH = 96
        const val MAX_SAMPLES = 96
        const val MAX_CAPTURE_NS = 1_250_000_000L

        fun classify(stack: Array<StackTraceElement>): Int {
            var work = 0
            for (index in 0 until minOf(stack.size, MAX_DEPTH)) {
                val category = category(stack[index]) ?: continue
                work = work or (1 shl category.ordinal)
            }
            return work
        }

        private fun category(frame: StackTraceElement): Work? {
            val cls = frame.className
            val method = frame.methodName
            val adapter = cls.startsWith("androidx.preference.") || cls.startsWith("androidx.recyclerview.") ||
                cls.startsWith("com.mikepenz.fastadapter.")
            val settingsRoute = cls.endsWith(".SettingsActivity") || cls.endsWith(".AccountSettingsActivity") ||
                cls.endsWith(".SettingsListFragment") || cls.endsWith(".AccountSettingsFragment")
            return when {
                cls.startsWith("android.view.LayoutInflater") ||
                    cls.startsWith("androidx.appcompat.app.AppCompatViewInflater") ||
                    cls.startsWith("androidx.preference.PreferenceInflater") -> Work.INFLATION

                method == "onCreateViewHolder" && adapter -> Work.HOLDER_CREATION
                method == "onBindViewHolder" && (adapter || cls.contains(".AccountSettingsFragment")) ||
                    cls.endsWith(".PreferenceRowBindings") && method == "current" ||
                    cls.endsWith(".ReverbPreferenceContent") && (method == "bind" || method == "paint") -> Work.PREFERENCE_BIND

                cls.endsWith(".AccountSettingsFragment") && method.startsWith("bindOverview") ||
                    cls.endsWith(".SettingsListFragment") && method.startsWith("populateSettingsList") -> Work.DATA_BIND

                cls.endsWith(".NativeUiAppearance") && method == "resolveColorScheme" ||
                    cls.endsWith(".NativeColorScheme\$Companion") && method == "resolve" ||
                    cls.endsWith(".NativeColorSchemeKt") && method.startsWith("dynamic") ||
                    cls.endsWith(".NativeThemeKt") && method == "nativeColorScheme" -> Work.PALETTE

                cls.endsWith(".ReverbUiEnvironmentKt") && method == "reverbUiEnvironment" -> Work.ENVIRONMENT

                cls.endsWith(".FontFamilyKt") && method == "createFontFamilyResolver" ||
                    cls.endsWith(".PlatformFontResolver") && method == "resolve" ||
                    cls == "android.graphics.Typeface" && method.startsWith("create") -> Work.FONT

                cls == "android.view.View" && (method == "measure" || method == "layout") ||
                    cls == "android.view.ViewRootImpl" && (method == "performMeasure" || method == "performLayout") ||
                    cls.startsWith("androidx.recyclerview.widget.RecyclerView") && method.startsWith("dispatchLayout") ||
                    cls.endsWith(".LinearLayoutManager") && method == "onLayoutChildren" -> Work.LAYOUT

                settingsRoute && (method.startsWith("onCreate") || method == "onViewCreated" ||
                    method == "onStart" || method == "onResume") -> Work.LIFECYCLE

                cls == "android.os.BinderProxy" && method.startsWith("transact") -> Work.IPC
                cls == "android.os.MessageQueue" && method == "nativePollOnce" -> Work.IDLE
                else -> null
            }
        }
    }
}
