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
        PRE_HOME_READER("reader-touch-pre-home-plain", "verifiedDrawableBodyNanos"),
    }

    private val context = instrumentation.targetContext
    private val nonce = requireNotNull(args.getString("visualRouteNonce"))
    private val sourceRevision = requireNotNull(args.getString("visualSourceRevision"))
    val preHome = args.getString("visualReaderSampling") == "art-method-pre-home"
    private val reader = preHome || args.getString("visualReaderSampling") == "art-method"
    val readerCohort = if (preHome) ReaderOpenTiming.PRE_HOME_COHORT else "art-method-diagnostic"
    private val openings = when {
        preHome -> listOf(Opening.PRE_HOME_READER)
        reader -> listOf(Opening.READER)
        else -> listOf(Opening.SETTINGS, Opening.ACCOUNT)
    }
    private val prefix = if (reader) "reader-art" else "settings-art"
    private val statusKey = if (reader) "emailReaderArtTrace" else "emailSettingsArtTrace"
    private val intervalUs = 8_000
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
            check(args.getString("visualFixture") == "perf-reader-plain" && args.getString("visualReaderTiming") == (if (preHome) "touch-down-open" else "fast-open"))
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
        private var started: ArtCaptureWindow? = null
        private var deadlineTask: ScheduledFuture<*>? = null
        var receipt: JSONObject? = null
            private set

        @Synchronized
        fun start() {
            val call = System.nanoTime()
            Debug.startMethodTracingSampling(file.path, bufferBytes, intervalUs)
            val returned = System.nanoTime()
            val window = ArtCaptureWindow(call, returned, reader, preHome)
            started = window
            val remaining = window.remainingNanos()
            if (reader && remaining == 0L) {
                val end = checkNotNull(stop(ArtCompletion.TIMEOUT))
                send("${statusKey}Discard", record(window, end).put("routeStarted", false))
                end.result.getOrThrow()
                error("The ART startup consumed its capture budget")
            }
            deadlineTask = watchdog.schedule(Runnable { stop(ArtCompletion.TIMEOUT) }, remaining, TimeUnit.NANOSECONDS)
        }

        @Synchronized
        fun stop(completion: ArtCompletion): ArtStop? {
            val window = started ?: return null
            return window.stop(completion, Debug::stopMethodTracing).also { deadlineTask?.cancel(false) }
        }

        private fun record(window: ArtCaptureWindow, end: ArtStop): JSONObject = baseRecord(opening)
            .put("startCallNanos", window.called).put("startReturnNanos", window.returned)
            .put("stopCallNanos", end.called).put("stopReturnNanos", end.returned)
            .put("completion", end.completion.name.lowercase()).put("timedOut", end.completion == ArtCompletion.TIMEOUT)
            .put("maxCaptureNanos", window.totalLimit)
            .apply {
                if (reader) {
                    if (!preHome) put("maxPostStartNanos", ArtCaptureWindow.READER_POST_START_NS)
                    put("stopDeadlineNanos", window.deadline)
                    put("limitingBudget", if (window.limitedByPostReturn) "post_start" else "total")
                }
            }

        fun finish(routeStart: Long, ready: Long, milestone: Long) {
            val end = checkNotNull(stop(ArtCompletion.READY))
            val start = checkNotNull(started)
            val timedOut = end.completion == ArtCompletion.TIMEOUT
            val record = record(start, end)
                .put("routeStartNanos", routeStart).put(opening.milestone, milestone).put("readyNanos", ready)
            if (end.completion != ArtCompletion.READY || end.result.isFailure) send("${statusKey}Discard", record)
            end.result.getOrThrow()
            check(!timedOut && end.completion == ArtCompletion.READY) { "The ART capture reached its time bound" }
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

    fun bindPreHomeTiming(home: Long, down: Long, fence: Long, submitted: Long, verified: Long): JSONObject {
        check(preHome && active == null)
        val record = checkNotNull(attempts.single().receipt)
        check(!record.has("profileBinding") && record.getString("completion") == "ready")
        val called = record.getLong("startCallNanos")
        val returned = record.getLong("startReturnNanos")
        val stop = record.getLong("stopCallNanos")
        val stopped = record.getLong("stopReturnNanos")
        check(record.getLong("routeStartNanos") == down && record.getLong("verifiedDrawableBodyNanos") == verified &&
            record.getLong("readyNanos") == verified)
        check(called <= returned && returned <= home && home <= down && down <= fence && fence <= submitted &&
            submitted <= verified && verified <= stop && stop <= stopped && stop < record.getLong("stopDeadlineNanos"))
        return JSONObject().put("sourceRevision", sourceRevision).put("nonce", nonce).put("pid", pid).put("pass", 1)
            .put("startCallNanos", called).put("startReturnNanos", returned).put("homeLaunchNanos", home)
            .put("downNanos", down).put("productionFenceNanos", fence).put("submittedNanos", submitted)
            .put("verifiedDrawableBodyNanos", verified).put("stopCallNanos", stop).put("stopReturnNanos", stopped)
            .also { record.put("profileBinding", it) }
    }

    fun measure(block: () -> Unit) {
        try {
            block()
        } finally {
            // Tear down the sampler before the enclosing activity and account cleanup.
            active?.stop(ArtCompletion.ABORTED)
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
            if (preHome) check(checkNotNull(attempt.receipt).has("profileBinding"))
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
        .put("fileCapBytes", fileCapBytes).put("baselineComparable", false)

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
        attempts.forEach { attempt -> release { attempt.stop(ArtCompletion.ABORTED)?.result?.getOrThrow() } }
        release { watchdog.shutdownNow() }
        release { check(watchdog.awaitTermination(2, TimeUnit.SECONDS)) { "ART watchdog did not stop" } }
        if (!handedToCollector || failure != null) attempts.forEach { attempt ->
            release { check(!attempt.file.exists() || attempt.file.delete()) { "Could not remove the owned ART trace" } }
        }
        failure?.let { throw it }
    }

}
