package app.smallthings.email.visual

internal enum class ArtCompletion { READY, TIMEOUT, ABORTED }

internal data class ArtStop(
    val called: Long,
    val returned: Long,
    val completion: ArtCompletion,
    val result: Result<Unit>,
)

/** Test instrumentation only. An expired stop is never publishable, even if the watchdog was delayed. */
internal class ArtCaptureWindow(
    val called: Long,
    val returned: Long,
    reader: Boolean,
    preHome: Boolean = false,
    private val clock: () -> Long = System::nanoTime,
) {
    val totalLimit = when {
        preHome -> PRE_HOME_TOTAL_NS
        reader -> READER_TOTAL_NS
        else -> SETTINGS_TOTAL_NS
    }
    private val startup = returned - called
    private val remainingTotal = totalLimit - startup
    val limitedByPostReturn = reader && !preHome && READER_POST_START_NS < remainingTotal
    val deadline = returned + if (limitedByPostReturn) READER_POST_START_NS else remainingTotal
    private var terminal: ArtStop? = null

    init { require(startup >= 0 && (!preHome || reader)) }

    fun remainingNanos() = (deadline - clock()).coerceAtLeast(0L)

    @Synchronized
    fun stop(request: ArtCompletion, stopNative: () -> Unit): ArtStop {
        terminal?.let { return it }
        val now = clock()
        val outcome = if (now - deadline >= 0) ArtCompletion.TIMEOUT else request
        val result = runCatching(stopNative)
        return ArtStop(now, clock(), outcome, result).also { terminal = it }
    }

    companion object {
        const val SETTINGS_TOTAL_NS = 1_250_000_000L
        const val PRE_HOME_TOTAL_NS = 5_000_000_000L
        const val READER_TOTAL_NS = 2_750_000_000L
        const val READER_POST_START_NS = 1_500_000_000L
    }
}
