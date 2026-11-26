package app.smallthings.email.visual

import android.app.Instrumentation
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Looper
import android.os.Process
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** App-process method samples for the explicitly requested isolated diagnostic route. */
internal class SettingsArtMethodSamples(
    private val instrumentation: Instrumentation,
    args: Bundle,
) : AutoCloseable {
    enum class Opening(val route: String, val milestone: String) {
        SETTINGS("settings-launch", "launchReturnedNanos"),
        ACCOUNT("account-open", "focusedActivityNanos"),
        READER("reader-plain", "verifiedDrawableBodyNanos"),
    }

    private enum class Completion { READY, TIMEOUT, ABORTED }

    private data class Start(val called: Long, val returned: Long)
    private data class Stop(val called: Long, val returned: Long, val completion: Completion, val result: Result<Unit>)

    private val context = instrumentation.targetContext
    private val nonce = requireNotNull(args.getString("visualRouteNonce"))
    private val sourceRevision = requireNotNull(args.getString("visualSourceRevision"))
    private val reader = args.getString("visualReaderSampling") == "art-method"
    private val openings = if (reader) listOf(Opening.READER) else listOf(Opening.SETTINGS, Opening.ACCOUNT)
    private val prefix = if (reader) "reader-art" else "settings-art"
    private val statusKey = if (reader) "emailReaderArtTrace" else "emailSettingsArtTrace"
    private val intervalUs = if (reader) 2_000 else 8_000
    private val bufferBytes = if (reader) 8 * 1024 * 1024 else 2 * 1024 * 1024
    private val fileCapBytes = bufferBytes + 2 * 1024 * 1024
    private val pid = Process.myPid()
    private val uid = Process.myUid()
    private val watchdog = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "email-settings-art-watchdog").apply { isDaemon = true }
    }
    private val attempts = mutableListOf<Attempt>()
    private var active: Attempt? = null
    private var handedToCollector = false

    init {
        if (reader) {
            check(args.getString("visualFixture") == "perf-reader-plain" && args.getString("visualReaderTiming") == "fast-open")
            check(args.getString("visualSettingsSampling") == null)
        } else {
            check(args.getString("visualFixture") == "perf-settings" && args.getString("visualSettingsSampling") == "art-method")
        }
        check(args.getString("visualFixtureScope") == "isolated-demo-performance")
        check(args.getString("visualDisplayIsolation") == "private-own-focus" && Build.VERSION.SDK_INT == 36)
        check(nonce.matches(Regex("[a-f0-9]{16}")) && sourceRevision.matches(Regex("[a-f0-9]{40}")))
        check(context.applicationInfo.uid == uid && Thread.currentThread() !== Looper.getMainLooper().thread)
        VisualFixtureAdapter.assertIsolatedPackage(context)
    }

    private inner class Attempt(val opening: Opening, val file: File) {
        private var started: Start? = null
        private var stopped: Stop? = null
        private var deadlineTask: ScheduledFuture<*>? = null
        var receipt: JSONObject? = null
            private set

        @Synchronized
        fun start() {
            val call = System.nanoTime()
            Debug.startMethodTracingSampling(file.path, bufferBytes, intervalUs)
            val returned = System.nanoTime()
            started = Start(call, returned)
            val remaining = (MAX_CAPTURE_NS - (returned - call)).coerceAtLeast(0)
            deadlineTask = watchdog.schedule(Runnable { stop(Completion.TIMEOUT) }, remaining, TimeUnit.NANOSECONDS)
        }

        @Synchronized
        fun stop(completion: Completion): Stop? {
            stopped?.let { return it }
            val start = started ?: return null
            val call = System.nanoTime()
            val outcome = if (call - start.called >= MAX_CAPTURE_NS) Completion.TIMEOUT else completion
            val result = runCatching { Debug.stopMethodTracing() }
            val end = Stop(call, System.nanoTime(), outcome, result)
            stopped = end
            deadlineTask?.cancel(false)
            return end
        }

        fun finish(routeStart: Long, ready: Long, milestone: Long) {
            val end = checkNotNull(stop(Completion.READY))
            val start = checkNotNull(started)
            val timedOut = end.completion == Completion.TIMEOUT
            val record = baseRecord(opening)
                .put("startCallNanos", start.called).put("startReturnNanos", start.returned)
                .put("routeStartNanos", routeStart).put(opening.milestone, milestone).put("readyNanos", ready)
                .put("stopCallNanos", end.called).put("stopReturnNanos", end.returned)
                .put("completion", end.completion.name.lowercase()).put("timedOut", timedOut)
            if (end.completion != Completion.READY || end.result.isFailure) send("${statusKey}Discard", record)
            end.result.getOrThrow()
            check(!timedOut && end.completion == Completion.READY) { "The ART capture reached its time bound" }
            check(start.called <= start.returned && start.returned <= routeStart && routeStart <= milestone &&
                milestone <= ready && ready <= end.called && end.called <= end.returned)
            receipt = record
        }
    }

    fun begin(opening: Opening) {
        check(IsolatedVisualDisplay.isActive() && !instrumentation.isProfiling && !Debug.isDebuggerConnected())
        check(active == null && openings.getOrNull(attempts.size) == opening)
        val directory = context.codeCacheDir.canonicalFile
        check(directory == File(context.dataDir.canonicalFile, "code_cache"))
        val file = File(directory, "$prefix-$nonce-${opening.route}.trace")
        check(file.canonicalFile == file && !file.exists()) { "The ART capture path is occupied" }
        val attempt = Attempt(opening, file)
        attempts.add(attempt)
        active = attempt
        attempt.start()
    }

    fun finish(routeStart: Long, ready: Long, milestone: Long) {
        checkNotNull(active).finish(routeStart, ready, milestone)
        active = null
    }

    fun measure(block: () -> Unit) {
        try {
            block()
        } finally {
            // Tear down the sampler before the enclosing activity and account cleanup.
            active?.stop(Completion.ABORTED)
        }
    }

    /** Publish paths only after the test has closed its isolated display and synthetic account. */
    fun handToCollector() {
        check(!IsolatedVisualDisplay.isActive() && active == null && attempts.size == openings.size)
        val reports = attempts.map { attempt ->
            val file = attempt.file
            val size = file.length()
            check(file.isFile && size in 1L..fileCapBytes.toLong()) { "ART trace size outside bounds" }
            val clock = checkTraceHeader(file)
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                var remaining = size
                while (remaining > 0) {
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    check(read > 0) { "ART trace ended before its expected size" }
                    digest.update(buffer, 0, read)
                    remaining -= read
                }
                check(input.read() == -1) { "ART trace changed size after sampling stopped" }
            }
            checkNotNull(attempt.receipt).put("relativeTracePath", "code_cache/${file.name}")
                .put("traceClock", clock).put("sizeBytes", size)
                .put("sha256", digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) })
        }
        reports.forEach { send(statusKey, it) }
        handedToCollector = true
    }

    private fun checkTraceHeader(file: File): String = file.bufferedReader(Charsets.US_ASCII).use { reader ->
        check(reader.readLine() == "*version") { "Unsupported ART trace format" }
        val version = reader.readLine()
        check(reader.readLine() == "data-file-overflow=false") { "ART trace overflowed or lacks a complete header" }
        val clock = reader.readLine()
        check((version == "2" && clock == "clock=wall") || (version == "3" && clock == "clock=dual")) {
            "ART trace lacks a supported wall clock"
        }
        // The exact binary header, identity, thread table, and record boundaries are validated offline.
        checkNotNull(clock).removePrefix("clock=")
    }

    private fun baseRecord(opening: Opening) = JSONObject()
        .put("route", opening.route).put("pass", 1).put("pid", pid).put("uid", uid).put("mainLinuxTid", pid)
        .put("nonce", nonce).put("sourceRevision", sourceRevision).put("scope", "owned-app-art-method-sampling")
        .put("clock", "system-nano-time").put("requestedIntervalUs", intervalUs).put("eventBufferBytes", bufferBytes)
        .put("fileCapBytes", fileCapBytes).put("maxCaptureNanos", MAX_CAPTURE_NS).put("baselineComparable", false)

    private fun send(key: String, value: JSONObject) {
        instrumentation.sendStatus(0, Bundle().apply { putString(key, value.toString()) })
    }

    override fun close() {
        var failure: Throwable? = null
        fun release(action: () -> Unit) {
            val problem = runCatching(action).exceptionOrNull() ?: return
            val earlier = failure
            if (earlier == null) failure = problem else if (earlier !== problem) earlier.addSuppressed(problem)
        }
        attempts.forEach { attempt -> release { attempt.stop(Completion.ABORTED)?.result?.getOrThrow() } }
        release { watchdog.shutdownNow() }
        release { check(watchdog.awaitTermination(2, TimeUnit.SECONDS)) { "ART watchdog did not stop" } }
        if (!handedToCollector || failure != null) attempts.forEach { attempt ->
            release { check(!attempt.file.exists() || attempt.file.delete()) { "Could not remove the owned ART trace" } }
        }
        failure?.let { throw it }
    }

    private companion object {
        const val MAX_CAPTURE_NS = 1_250_000_000L
    }
}
