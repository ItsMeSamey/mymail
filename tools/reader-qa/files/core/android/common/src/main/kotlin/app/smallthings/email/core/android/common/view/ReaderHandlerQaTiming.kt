package app.smallthings.email.core.android.common.view

import androidx.annotation.MainThread
import java.lang.ref.WeakReference
import java.util.function.BooleanSupplier

/** Per-open timing for an explicitly armed isolated QA handler. Main thread only. */
@MainThread
class ReaderHandlerQaTiming(
    private val fixtureKey: Any,
    private val handlerNanos: Long,
    private val maxElapsedNanos: Long,
    window: Any,
    capturePreCommit: Boolean = false,
    private val preCommitClock: () -> Long = System::nanoTime,
) {
    enum class Reason {
        TRACE_UNAVAILABLE, WRONG_ROUTE, ROUTE_REPLACED, INTERRUPTED, SOURCE_REPLACED,
        DOCUMENT_REPLACED, COMMIT_UNOWNED, FENCE_UNOWNED, FENCE_NOT_EXPOSED, DEADLINE,
    }

    sealed interface Result {
        data class Qualified(
            val handlerNanos: Long,
            val commitNanos: Long,
            val fenceArrivalNanos: Long,
            val acceptedFenceNanos: Long,
            val sourceGeneration: Long,
            val containerGeneration: Long,
            val rendererDispatchSerial: Long,
            val existingDocumentConfirmed: Boolean,
            val preCommit: PreCommit? = null,
        ) : Result

        data class Unknown(val reason: Reason, val ownedFenceArrivalNanos: Long? = null) : Result
    }

    class Document internal constructor(
        generation: Long,
        container: Any,
        renderer: Any,
        source: Any,
        html: String,
        resolver: Any?,
    ) {
        internal val generation = generation
        private val container = WeakReference(container)
        private val renderer = WeakReference(renderer)
        private val source = WeakReference(source)
        private val html = WeakReference(html)
        private val resolver = resolver?.let { WeakReference(it) }

        fun matches(
            generation: Long,
            container: Any,
            renderer: Any,
            source: Any?,
            html: String?,
            resolver: Any?,
        ): Boolean =
            this.generation == generation && this.container.get() === container && this.renderer.get() === renderer &&
                source != null && this.source.get() === source && html != null && this.html.get() === html &&
                (if (this.resolver == null) resolver == null else resolver != null && this.resolver.get() === resolver)
    }

    private class Commit(
        val rendererDispatchSerial: Long,
        val windowAttachCount: Int,
        val url: String,
        val existing: Boolean,
        val nanos: Long,
    )

    enum class PressState { NO_LEASE, NOT_ADOPTED, ADOPTED_UNCONFIRMED, ADOPTED_PENDING, ADOPTED_COMMITTED }

    enum class SubmitState { FRESH, EXISTING, UNKNOWN }

    data class FenceRequest(
        val nanos: Long,
        val visibility: Int,
        val shown: Boolean,
        val stableLayout: Boolean,
        val positiveSize: Boolean,
        val nativeCover: Boolean,
    )

    data class PreCommit(
        val sourceNanos: Long,
        val submitState: SubmitState,
        val submitEnteredNanos: Long?,
        val submitReturnedNanos: Long?,
        val press: PressState?,
        val fenceRequest: FenceRequest?,
    )

    private class Submit(
        val serial: Long,
        val attachCount: Int,
        val url: String,
        val entered: Long,
        val returned: Long,
    )

    private class Phases {
        var sourceNanos: Long? = null
        var submit: Submit? = null
        var ambiguousSubmit = false
        var press: PressState? = null
        var fenceRequest: FenceRequest? = null
    }

    private var phases = if (capturePreCommit) Phases() else null
    val preCommitActive: Boolean get() = phases != null

    private val window = WeakReference(window)
    private var ownsRoute: (() -> Boolean)? = null
    private var source: WeakReference<Any>? = null
    private var sourceGeneration = -1L
    private var sourceStillCurrent: BooleanSupplier? = null
    private var document: Document? = null
    private var commit: Commit? = null
    var result: Result? = null
        private set

    fun routeCreated(key: Any, ownsRoute: () -> Boolean): Boolean {
        if (result != null) return false
        if (key != fixtureKey || this.ownsRoute != null) {
            invalidate(Reason.WRONG_ROUTE)
            return false
        }
        this.ownsRoute = ownsRoute
        return true
    }

    fun handlerReturned() {
        if (result == null && ownsRoute?.invoke() != true) invalidate(Reason.WRONG_ROUTE)
    }

    fun sourceDelivered(
        info: Any, producingGeneration: Long, expectedGeneration: Long, stillCurrent: BooleanSupplier,
    ) {
        if (result != null) return
        if (source != null || producingGeneration < 0 || producingGeneration != expectedGeneration) {
            invalidate(Reason.SOURCE_REPLACED)
            return
        }
        source = WeakReference(info)
        sourceGeneration = producingGeneration
        sourceStillCurrent = stillCurrent
        phases?.let { it.sourceNanos = preCommitClock() }
    }

    fun notePressedAdoption(press: PressState) {
        phases?.press = press
    }

    fun noteSelectedSubmit(
        document: Document,
        rendererDispatchSerial: Long,
        windowAttachCount: Int,
        url: String,
        enteredNanos: Long,
        returnedNanos: Long,
        documentStillOwned: Boolean,
    ) {
        val trace = phases ?: return
        val delivered = trace.sourceNanos
        if (this.document !== document || !documentStillOwned || trace.submit != null ||
            delivered == null || enteredNanos - delivered < 0 || returnedNanos - enteredNanos < 0
        ) {
            trace.ambiguousSubmit = true
            return
        }
        trace.submit = Submit(rendererDispatchSerial, windowAttachCount, url, enteredNanos, returnedNanos)
    }

    fun noteFenceRequest(document: Document, request: FenceRequest) {
        val trace = phases ?: return
        val accepted = commit ?: return
        if (this.document === document && request.nanos - accepted.nanos >= 0) trace.fenceRequest = request
    }

    private fun phasesAtFence(accepted: Commit, arrival: Long): PreCommit? {
        val trace = phases ?: return null
        val delivered = trace.sourceNanos ?: return null
        val submit = trace.submit
        if (delivered - handlerNanos < 0 || accepted.nanos - delivered < 0) return null
        val state = when {
            trace.ambiguousSubmit -> SubmitState.UNKNOWN
            accepted.existing && submit == null -> SubmitState.EXISTING
            !accepted.existing && submit != null && accepted.rendererDispatchSerial == submit.serial &&
                accepted.windowAttachCount == submit.attachCount && accepted.url == submit.url &&
                accepted.nanos - submit.returned >= 0 -> SubmitState.FRESH
            else -> SubmitState.UNKNOWN
        }
        return PreCommit(
            delivered, state,
            submit?.entered?.takeIf { state == SubmitState.FRESH },
            submit?.returned?.takeIf { state == SubmitState.FRESH },
            trace.press,
            trace.fenceRequest?.takeIf { arrival - it.nanos >= 0 },
        )
    }

    private fun sourceIsLive(cacheGeneration: Long): Boolean =
        sourceGeneration == cacheGeneration && try {
            sourceStillCurrent?.asBoolean == true
        } catch (_: RuntimeException) {
            false
        }

    fun beginDocument(
        generation: Long,
        container: Any,
        renderer: Any,
        info: Any?,
        html: String,
        resolver: Any?,
    ): Document? {
        if (result != null) return null
        if (document != null || info == null || source?.get() !== info) {
            invalidate(Reason.DOCUMENT_REPLACED)
            return null
        }
        return Document(generation, container, renderer, info, html, resolver).also { document = it }
    }

    fun documentForGeneration(generation: Long): Document? = document?.takeIf { it.generation == generation }

    fun matchesWindow(windowToken: Any?): Boolean = window.get()?.let { it === windowToken } == true

    fun documentCommitted(
        document: Document,
        rendererDispatchSerial: Long,
        windowAttachCount: Int,
        cacheGeneration: Long,
        url: String,
        existing: Boolean,
        nanos: Long,
        documentStillOwned: Boolean,
    ) {
        if (result != null) return
        if (!sourceIsLive(cacheGeneration)) {
            invalidate(Reason.SOURCE_REPLACED)
            return
        }
        if (this.document !== document || commit != null || !documentStillOwned ||
            ownsRoute?.invoke() != true || nanos < handlerNanos
        ) {
            invalidate(Reason.COMMIT_UNOWNED)
            return
        }
        if (nanos - handlerNanos > maxElapsedNanos) {
            invalidate(Reason.DEADLINE)
            return
        }
        commit = Commit(rendererDispatchSerial, windowAttachCount, url, existing, nanos)
    }

    fun visualFenceAccepted(
        document: Document,
        rendererDispatchSerial: Long,
        windowAttachCount: Int,
        cacheGeneration: Long,
        url: String?,
        existing: Boolean,
        arrivedNanos: Long,
        acceptedNanos: Long,
        documentStillOwned: Boolean,
        selectedAtArrival: Boolean,
        selectedAndExposed: Boolean,
    ) {
        if (result != null) return
        if (!sourceIsLive(cacheGeneration)) {
            invalidate(Reason.SOURCE_REPLACED)
            return
        }
        val accepted = commit
        if (accepted == null || this.document !== document || accepted.rendererDispatchSerial != rendererDispatchSerial ||
            accepted.windowAttachCount != windowAttachCount || accepted.url != url ||
            accepted.existing != existing || !documentStillOwned ||
            ownsRoute?.invoke() != true || arrivedNanos < accepted.nanos || acceptedNanos < arrivedNanos
        ) {
            invalidate(Reason.FENCE_UNOWNED)
            return
        }
        if (acceptedNanos - handlerNanos > maxElapsedNanos) {
            invalidate(Reason.DEADLINE)
            return
        }
        if (!selectedAtArrival || !selectedAndExposed) {
            finish(Result.Unknown(Reason.FENCE_NOT_EXPOSED, arrivedNanos))
            return
        }
        finish(Result.Qualified(
            handlerNanos, accepted.nanos, arrivedNanos, acceptedNanos,
            sourceGeneration, document.generation, rendererDispatchSerial, existing, phasesAtFence(accepted, arrivedNanos),
        ))
    }

    fun invalidate(reason: Reason) {
        if (result == null) finish(Result.Unknown(reason))
    }

    private fun finish(value: Result) {
        result = value
        ownsRoute = null
        source = null
        sourceStillCurrent = null
        document = null
        commit = null
        phases = null
    }
}
