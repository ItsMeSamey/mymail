package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.common.view.ReaderHandlerQaTiming
import java.lang.ref.WeakReference

/** One explicit arm. Only fixed states leave the window. */
class ReaderPressPreparationQa(private val expected: MessageReference, windowToken: Any) {
    private val window = WeakReference(windowToken)
    private var work: Work? = null
    private var terminal: String? = null

    internal fun begin(reference: MessageReference, token: Any?): Work? {
        if (terminal != null || reference != expected || token == null || window.get() !== token) return null
        return Work().also { work = it }
    }

    internal fun forTransfer(reference: MessageReference): Work? =
        work?.takeIf { reference == expected && terminal == null }

    fun receipt(press: ReaderHandlerQaTiming.PressState?, existing: Boolean): String {
        terminal?.let { return it }
        val row = work
        val promotion = when {
            existing -> "CONFIRMED"
            press == ReaderHandlerQaTiming.PressState.ADOPTED_PENDING -> "COMMIT_PENDING_AT_ADOPTION"
            press == ReaderHandlerQaTiming.PressState.ADOPTED_UNCONFIRMED -> "NO_STAGED_DOCUMENT_AT_ADOPTION"
            press == ReaderHandlerQaTiming.PressState.ADOPTED_COMMITTED -> "UNCONFIRMED_AFTER_COMMITTED_ADOPTION"
            press == ReaderHandlerQaTiming.PressState.NOT_ADOPTED -> "LEASE_ADOPTION_DECLINED"
            else -> "NO_ADOPTED_LEASE"
        }
        val status = row?.decode?.snapshot()
        val handoff = row?.handoff
        val cancelled = row?.cancel ?: Cancel.SCOPE_CANCELLED.takeIf {
            status?.state == ReaderDecodeQa.State.CANCELLED || handoff?.outcome == Transfer.CANCELLED
        }
        return (" rowSpare=${row?.spare ?: "UNOBSERVED"} rowDecodeAtStatus=${status?.state ?: "NONE"}" +
            " rowWorkerEnteredAtStatus=${status?.workerEntered ?: false}" +
            " rowAtTransfer=${handoff?.decode?.state ?: "NONE"}" +
            " rowWorkerEnteredAtTransfer=${handoff?.decode?.workerEntered ?: false}" +
            " rowTransfer=${handoff?.outcome ?: "NONE"} rowSourceAtTransfer=${handoff?.source ?: "UNSTAMPED"}" +
            " rowStage=${row?.stage ?: "NONE"}" +
            " rowLease=${row?.lease ?: "NONE"} rowCancel=${cancelled ?: "NONE"}" +
            " rowPromotion=$promotion").also { terminal = it }
    }

    internal enum class Spare { INELIGIBLE, ALREADY_OWNED, NO_POOL, NO_SPARE, PENDING_RESET, READY }
    internal enum class Transfer { NONE, PENDING, COMPLETE, CANCELLED }
    internal enum class HandoffSource { UNSTAMPED, CURRENT, REPLACED }
    internal enum class Stage { NONE, NO_PLAIN_CANDIDATE, RESET_WAIT, RESET_ENDED, OWNER_REJECTED, STAGE_REJECTED, STAGED }
    internal enum class Lease { NONE, TRANSFERRED, DISCARDED }
    internal enum class Cancel { REPLACED, INPUT_CANCELLED, OWNER_RETIRED, DIFFERENT_SELECTION, SCOPE_CANCELLED }

    internal class Work {
        var spare = Spare.INELIGIBLE
        val decode = ReaderDecodeQa()
        data class Handoff(
            val outcome: Transfer,
            val decode: ReaderDecodeQa.Snapshot,
            val source: HandoffSource,
        )

        var generation: Long? = null
        var handoff: Handoff? = null
            private set

        fun noteHandoff(outcome: Transfer, currentGeneration: Long) {
            if (handoff != null) return
            val source = when (generation) {
                null -> HandoffSource.UNSTAMPED
                currentGeneration -> HandoffSource.CURRENT
                else -> HandoffSource.REPLACED
            }
            handoff = Handoff(outcome, decode.snapshot(), source)
        }

        var stage = Stage.NONE
        var lease = Lease.NONE
        var cancel: Cancel? = null
            private set

        fun cancelled(reason: Cancel) {
            if (cancel == null) cancel = reason
        }
    }
}

/** A worker writes only its own decode state and retains no source or View. */
internal class ReaderDecodeQa {
    enum class State { NONE, REQUESTED, RUNNING, DECLINED, PREPARED, CANCELLED }

    data class Snapshot(val state: State, val workerEntered: Boolean)

    @Volatile private var current = Snapshot(State.NONE, workerEntered = false)

    fun snapshot(): Snapshot = current

    @Synchronized
    fun requested() {
        if (current.state == State.NONE) current = Snapshot(State.REQUESTED, workerEntered = false)
    }

    @Synchronized
    fun started() {
        if (current.state == State.REQUESTED) current = Snapshot(State.RUNNING, workerEntered = true)
    }

    @Synchronized
    fun finished(prepared: Boolean) {
        if (current.state != State.CANCELLED) {
            current = Snapshot(if (prepared) State.PREPARED else State.DECLINED, current.workerEntered)
        }
    }

    @Synchronized
    fun cancelled() {
        current = Snapshot(State.CANCELLED, current.workerEntered)
    }
}

internal class ReaderSwipePreparationQa {
    enum class Forecast { NONE, QUEUED, DECODING, MOUNTED }
    enum class ForecastExit { NONE, PRESERVED, CANCELLED, CLAIMED, DECLINED }
    enum class Path { NONE, TARGETED, WAIT_LAYOUT, NO_POOL, NO_SPARE, WAIT_RESET, HELD, CLAIMED_FORECAST, MOUNTED }
    enum class Cache { NONE, PREEXISTING_PENDING, PREEXISTING_COMPLETE, REQUESTED, PREPARED, DECLINED, CANCELLED }
    enum class Renderer { NONE, MOUNTED, FENCED }
    enum class Lease { NONE, SOURCE_REJECTED, ACCOUNT_REPLACED, POOL_REJECTED, ADOPTED }
    enum class Promotion { NONE, AUTHORED_DOCUMENT, VIEWPORT_UNFENCED, RESERVATION_DECLINED, RESERVED }

    var forecast = Forecast.NONE
    var forecastExit = ForecastExit.NONE
    var path = Path.NONE
    class CacheWork {
        var status = Cache.REQUESTED
    }

    var cacheAtArm = Cache.NONE
    private var cacheWork: CacheWork? = null

    fun beginCache(): CacheWork = CacheWork().also { cacheWork = it }

    private var rendererAtUp = Renderer.NONE
    private var decodeAtUp: ReaderDecodeQa.Snapshot? = null

    fun noteUp(renderer: Renderer) {
        rendererAtUp = renderer
        decodeAtUp = decode?.snapshot()
    }

    var lease = Lease.NONE
    var promotion = Promotion.NONE
    var decode: ReaderDecodeQa? = null
    private var terminal: String? = null

    fun receipt(existing: Boolean): String {
        terminal?.let { return it }
        val outcome = when {
            existing -> "CONFIRMED"
            promotion == Promotion.RESERVED -> "RESERVED_UNCONFIRMED"
            lease == Lease.NONE -> "NO_LEASE"
            else -> promotion.name
        }
        val status = decode?.snapshot()
        val up = decodeAtUp
        val cache = cacheWork?.status ?: cacheAtArm
        return (" swipeForecast=$forecast swipeForecastExit=$forecastExit swipePath=$path swipeCache=$cache" +
            " swipeDecodeAtStatus=${status?.state ?: "NONE"} swipeWorkerEnteredAtStatus=${status?.workerEntered ?: false}" +
            " swipeDecodeAtUp=${up?.state ?: "NONE"} swipeWorkerEnteredAtUp=${up?.workerEntered ?: false}" +
            " swipeAtUp=$rendererAtUp swipeLease=$lease swipePromotion=$outcome").also { terminal = it }
    }
}
