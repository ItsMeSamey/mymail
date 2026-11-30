package app.smallthings.email.legacy.ui.messageview

import androidx.annotation.MainThread
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.common.view.ReaderHandlerQaTiming
import java.lang.ref.WeakReference

/** One physical drag in the explicitly armed QA reader. Times start after child dispatch of UP. */
@MainThread
class ReaderPagerQaTiming(
    private val from: MessageReference,
    private val to: MessageReference,
    private val armedNanos: Long,
    private val armBudgetNanos: Long,
    private val fenceBudgetNanos: Long,
    windowToken: Any,
) {
    enum class Failure {
        INTERRUPTED, ARM_EXPIRED, WRONG_SELECTION, UP_UNOWNED, TRACE_UNAVAILABLE,
        NOT_A_QUALIFIED_DRAG, TARGET_ALREADY_STARTED,
    }

    internal val preparation = ReaderSwipePreparationQa()

    fun preparationReceipt(existing: Boolean): String = preparation.receipt(existing)

    internal fun preparationForTarget(reference: MessageReference, windowToken: Any?): ReaderSwipePreparationQa? =
        preparation.takeIf { failure == null && expectsTarget(reference) && ownsWindow(windowToken) }

    private val window = WeakReference(windowToken)
    private var down = false
    private var downHandled = false
    private var dragged = false
    private var directed = false
    private var progress = 0f
    private var settling = false
    private var settlingTarget = false
    private var upDispatchEnteredNanos: Long? = null
    val awaitingUpConfirmation: Boolean get() = failure == null && upDispatchEnteredNanos != null
    private var upNanos: Long? = null
    private var selectedNanos: Long? = null
    private var selectedDuringDispatch = false
    var failure: Failure? = null
        private set
    var selectedTiming: ReaderHandlerQaTiming? = null
        private set

    fun expectsSource(reference: MessageReference) = from == reference
    fun expectsTarget(reference: MessageReference?) = to == reference
    fun ownsWindow(token: Any?) = window.get()?.let { it === token } == true

    private val awaitingSelection: Boolean get() = failure == null && selectedTiming == null

    fun touchDown() {
        if (!awaitingSelection) return
        if (down) fail(Failure.UP_UNOWNED) else down = true
    }

    fun downReturned(handled: Boolean) {
        if (!awaitingSelection) return
        if (!down || !handled) fail(Failure.UP_UNOWNED) else downHandled = true
    }

    fun horizontalIntent(target: MessageReference?) {
        if (!awaitingSelection || !downHandled || upNanos != null) return
        if (target != to) fail(Failure.WRONG_SELECTION) else directed = true
    }

    fun dragStarted() {
        if (awaitingSelection && downHandled && upNanos == null) dragged = true
    }

    fun dragProgress(target: MessageReference?, logicalProgress: Float) {
        if (!awaitingSelection || !dragged || upNanos != null) return
        when {
            target != to -> fail(Failure.WRONG_SELECTION)
            !logicalProgress.isFinite() || logicalProgress <= 0f || logicalProgress > 1f || logicalProgress < progress ->
                fail(Failure.NOT_A_QUALIFIED_DRAG)
            else -> progress = logicalProgress
        }
    }

    fun settlingStarted() {
        if (awaitingSelection && dragged && (awaitingUpConfirmation || upNanos != null)) settling = true
    }

    fun settlingTarget(target: MessageReference?) {
        if (!awaitingSelection || !settling) return
        if (target != to) fail(Failure.WRONG_SELECTION) else settlingTarget = true
    }

    fun dispatchingUp(nanos: Long) {
        if (!awaitingSelection) return
        if (!downHandled || upNanos != null || awaitingUpConfirmation || nanos - armedNanos < 0) {
            fail(Failure.UP_UNOWNED)
        } else {
            upDispatchEnteredNanos = nanos
        }
    }

    fun touchUp(handled: Boolean, afterChildNanos: Long) {
        if (failure != null || upNanos != null) return
        val releaseStarted = upDispatchEnteredNanos
        upDispatchEnteredNanos = null
        val rejection = when {
            releaseStarted == null || !handled || afterChildNanos - releaseStarted < 0 -> Failure.UP_UNOWNED
            !dragged || !directed || progress <= 0f -> Failure.NOT_A_QUALIFIED_DRAG
            afterChildNanos - armedNanos > armBudgetNanos -> Failure.ARM_EXPIRED
            else -> null
        }
        if (rejection != null) {
            failure = rejection
            selectedTiming?.invalidate(ReaderHandlerQaTiming.Reason.INTERRUPTED)
        } else {
            upNanos = afterChildNanos
        }
    }

    fun select(reference: MessageReference, nanos: Long, ownsRoute: () -> Boolean): ReaderHandlerQaTiming? {
        if (!awaitingSelection) return null
        val up = upNanos ?: upDispatchEnteredNanos
        val token = window.get()
        val rejection = when {
            reference != to -> Failure.WRONG_SELECTION
            up == null || nanos - up < 0 -> Failure.UP_UNOWNED
            !directed || progress <= 0f || !settling || !settlingTarget -> Failure.NOT_A_QUALIFIED_DRAG
            nanos - armedNanos > armBudgetNanos -> Failure.ARM_EXPIRED
            token == null || !ownsRoute() -> Failure.INTERRUPTED
            else -> null
        }
        if (rejection != null || up == null || token == null) {
            fail(rejection ?: Failure.INTERRUPTED)
            return null
        }
        val timing = ReaderHandlerQaTiming(to, up, fenceBudgetNanos, token)
        if (!timing.routeCreated(reference, ownsRoute)) {
            fail(Failure.INTERRUPTED)
            return null
        }
        selectedNanos = nanos
        selectedDuringDispatch = upNanos == null
        selectedTiming = timing
        return timing
    }

    data class Release(val nanos: Long, val selectedDuringDispatch: Boolean, val selectionDelayNanos: Long)

    fun confirmedRelease(): Release? {
        if (failure != null) return null
        val up = upNanos ?: return null
        val selection = selectedNanos ?: return null
        return Release(up, selectedDuringDispatch, selection - up)
    }

    fun resultForStatus(targetStillOwned: Boolean): ReaderHandlerQaTiming.Result? {
        val result = selectedTiming?.result ?: return null
        if (result !is ReaderHandlerQaTiming.Result.Qualified) return result
        if (confirmedRelease() == null) return null
        return if (targetStillOwned) result else ReaderHandlerQaTiming.Result.Unknown(ReaderHandlerQaTiming.Reason.INTERRUPTED)
    }

    fun expire(now: Long) {
        if (awaitingSelection && now - armedNanos > armBudgetNanos) fail(Failure.ARM_EXPIRED)
        val up = upNanos
        if (up != null && now - up > fenceBudgetNanos) selectedTiming?.invalidate(ReaderHandlerQaTiming.Reason.DEADLINE)
    }

    fun fail(reason: Failure) {
        val timing = selectedTiming
        if (timing == null) {
            if (failure == null) failure = reason
        } else {
            if (awaitingUpConfirmation && failure == null) failure = reason
            timing.invalidate(when (reason) {
                Failure.TRACE_UNAVAILABLE -> ReaderHandlerQaTiming.Reason.TRACE_UNAVAILABLE
                Failure.WRONG_SELECTION -> ReaderHandlerQaTiming.Reason.ROUTE_REPLACED
                else -> ReaderHandlerQaTiming.Reason.INTERRUPTED
            })
        }
    }
}
