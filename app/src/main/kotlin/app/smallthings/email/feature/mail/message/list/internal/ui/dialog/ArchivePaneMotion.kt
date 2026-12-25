package app.smallthings.email.feature.mail.message.list.internal.ui.dialog

import android.animation.ValueAnimator
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.Choreographer
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.appcompat.R as AppCompatR
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogContract
import app.smallthings.email.feature.mail.message.list.ui.dialog.SetupArchiveFolderDialogFragmentFactory
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf

internal interface ArchiveFrameClock {
    val durationScale: Float
    fun post(frame: Choreographer.FrameCallback)
    fun cancel(frame: Choreographer.FrameCallback)

    object Display : ArchiveFrameClock {
        override val durationScale get() = ValueAnimator.getDurationScale()
        override fun post(frame: Choreographer.FrameCallback) = Choreographer.getInstance().postFrameCallback(frame)
        override fun cancel(frame: Choreographer.FrameCallback) = Choreographer.getInstance().removeFrameCallback(frame)
    }
}

/** Source class-keyed horizontal body transition, or its nested Boolean loading crossfade. */
internal class ArchivePaneMotion(
    context: Context,
    private val clock: ArchiveFrameClock = ArchiveFrameClock.Display,
    private val crossfade: Boolean = false,
    private val slide: Boolean = true,
) : ViewGroup(context), AutoCloseable {
    internal class Pane(context: Context, val key: Any, val content: View, val dispose: () -> Unit) : FrameLayout(context) {
        var admitted = false
            set(value) {
                field = value
                descendantFocusability = if (value) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
                importantForAccessibility = if (value) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                if (!value) { cancelPendingInputEvents(); clearFocus() }
            }
        override fun onInterceptTouchEvent(event: MotionEvent) = !admitted || super.onInterceptTouchEvent(event)
        override fun dispatchKeyEvent(event: KeyEvent) = if (admitted) super.dispatchKeyEvent(event) else true
        init { addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
    }
    private class Track(initial: Float, private val fade: Boolean = false) {
        var value = initial
            private set
        private var start = initial
        private var target = initial
        private var since = 0L
        private var velocity = 0.0
        private var initialVelocity = 0.0
        private var tween = false
        var running = false
            private set

        fun snap(next: Float) {
            value = next
            target = next
            velocity = 0.0
            running = false
        }

        fun target(next: Float, now: Long) {
            if (next == target) return
            tween = fade && !running
            start = value
            initialVelocity = velocity
            target = next
            since = now
            running = true
        }

        fun frame(now: Long, finish: Boolean) {
            if (!running) return
            val seconds = (now - since).coerceAtLeast(0L) / 1e9
            if (finish || (tween && seconds >= 0.3)) {
                snap(target)
            } else if (tween) {
                val fraction = (seconds / 0.3).toFloat()
                val progress = fadeCurve.getInterpolation(fraction)
                value = start + (target - start) * progress
                val prior = (fraction - 0.001f).coerceAtLeast(0f)
                velocity = if (fraction == prior) 0.0 else
                    ((target - start) * (progress - fadeCurve.getInterpolation(prior)) / ((fraction - prior) * 0.3))
            } else {
                // Critically damped spring. A reversal retains the displayed position and velocity.
                val omega = if (fade) sqrt(1500.0) else sqrt(400.0)
                val distance = (start - target).toDouble()
                val factor = initialVelocity + omega * distance
                val decay = exp(-omega * seconds)
                value = (target + (distance + factor * seconds) * decay).toFloat()
                velocity = (initialVelocity - omega * factor * seconds) * decay
                val threshold = if (fade) 0.01 else 1.0
                if (abs(value - target) < threshold && abs(velocity) < threshold * 10) snap(target)
            }
        }
    }

    private class Entry(val pane: Pane, x: Int, alpha: Float) {
        val offset = Track(x.toFloat())
        val fade = Track(alpha, fade = true)
        val running get() = offset.running || fade.running
    }
    private val entries = mutableListOf<Entry>()
    private var current: Entry? = null
    private var stateToken: Any? = null
    private var active = false
    private var closed = false
    private var playTime = 0L
    private var previousFrame: Long? = null
    private var resizing = false
    private val size = Track(0f)
    private var pending: Choreographer.FrameCallback? = null

    private fun requestFrame() {
        if (pending != null || !active || closed || !isAttachedToWindow || !running) return
        val frame = object : Choreographer.FrameCallback {
            override fun doFrame(time: Long) {
                if (pending !== this) return
                pending = null
                sample(time, clock.durationScale)
                requestFrame()
            }
        }
        pending = frame
        clock.post(frame)
    }
    private val running get() = entries.any { it.running } || size.running

    init { clipChildren = true; clipToPadding = true }

    val isResizingContent: Boolean get() = resizing

    fun currentContent(): View? = current?.pane?.content

    fun owns(content: View): Boolean = !closed && active && current?.pane?.content === content

    fun setStarted(value: Boolean) {
        active = value
        if (!value) settle()
        current?.pane?.admitted = value
    }

    fun show(key: Any, transitionState: Any = key, factory: () -> Pair<View, () -> Unit>): View {
        check(!closed)
        val changed = transitionState != stateToken
        stateToken = transitionState
        if (current?.pane?.key == key) {
            // Content keys retain the pane; full transition state still drives SizeTransform.
            if (changed && !crossfade && active && isAttachedToWindow && width > 0) {
                if (clock.durationScale > 0f) resizing = true else settle()
                requestLayout()
            }
            return checkNotNull(current).pane.content
        }
        val old = current
        val animate = old != null && active && isAttachedToWindow && width > 0 && clock.durationScale > 0f
        val next = entries.firstOrNull { it.pane.key == key } ?: factory().let { (view, close) ->
            Entry(Pane(context, key, view, close), if (animate && !crossfade && slide) width else 0, if (animate && crossfade) 0f else 1f)
                .also { entries += it; addView(it.pane) }
        }
        current = next
        entries.forEach { entry ->
            entry.pane.admitted = entry === next && active
            if (animate) {
                if (crossfade) entry.fade.target(if (entry === next) 1f else 0f, playTime)
                else if (slide) entry.offset.target(if (entry === next) 0f else -width.toFloat(), playTime)
            }
        }
        resizing = animate && !crossfade
        if (!animate) settle() else { publish(); requestFrame() }
        requestLayout()
        return next.pane.content
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        entries.forEach {
            it.pane.measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        }
        val target = current?.pane?.measuredHeight?.toFloat() ?: 0f
        if (crossfade) {
            size.snap(entries.maxOfOrNull { it.pane.measuredHeight }?.toFloat() ?: 0f)
        } else if (resizing) {
            size.target(target, playTime)
        } else size.snap(target)
        setMeasuredDimension(resolveSize(available, widthMeasureSpec), resolveSize(size.value.roundToInt().coerceAtLeast(0), heightMeasureSpec))
        if (running) {
            requestFrame()
        } else if (entries.size > 1) {
            settle()
        } else {
            resizing = false
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        entries.forEach { it.pane.layout(0, 0, it.pane.measuredWidth, it.pane.measuredHeight) }
    }

    private fun sample(time: Long, scale: Float) {
        val previous = previousFrame
        previousFrame = time
        // Live scale changes affect future deltas, preserving the already presented pose.
        if (scale > 0f && previous != null) playTime += ((time - previous).coerceAtLeast(0L) / scale.toDouble()).roundToLong()
        entries.forEach { it.offset.frame(playTime, scale <= 0f); it.fade.frame(playTime, scale <= 0f) }
        size.frame(playTime, scale <= 0f)
        publish()
        requestLayout()
        if (!running) settle()
    }

    private fun publish() {
        entries.forEach { it.pane.translationX = it.offset.value.roundToInt().toFloat(); it.pane.alpha = it.fade.value }
    }

    fun settle() {
        pending?.let(clock::cancel)
        pending = null
        val retained = current
        entries.toList().forEach { entry ->
            if (entry !== retained) {
                entry.pane.admitted = false
                entries.remove(entry)
                removeView(entry.pane)
                entry.pane.dispose()
            }
        }
        retained?.let {
            it.offset.snap(0f); it.fade.snap(1f)
            it.pane.translationX = 0f; it.pane.alpha = 1f
        }
        size.snap(retained?.pane?.measuredHeight?.toFloat() ?: 0f)
        playTime = 0L; previousFrame = null; resizing = false
        requestLayout()
    }

    override fun onDetachedFromWindow() { settle(); super.onDetachedFromWindow() }

    override fun close() {
        if (closed) return
        closed = true; active = false; current = null
        settle()
    }

    private companion object {
        val fadeCurve = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    }
}

internal class SetupArchiveFolderDialogFragment : DialogFragment() {
    private val model: SetupArchiveFolderDialogContract.ViewModel by viewModel {
        parametersOf(AccountIdFactory.of(requireNotNull(requireArguments().getString(ACCOUNT_UUID_ARG))))
    }
    private var content: NativeArchiveFolderDialogView? = null
    private var sheet: PortableDialogWindow? = null
    private var updates: Job? = null
    private var resultDelivered = false
    private var closeRequested = false
    private var closeCommitted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        resultDelivered = savedInstanceState?.getBoolean(RESULT_DELIVERED) ?: false
        closeRequested = savedInstanceState?.getBoolean(CLOSE_REQUESTED) ?: false
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val activity = requireActivity()
        val owner = model
        lateinit var view: NativeArchiveFolderDialogView
        view = NativeArchiveFolderDialogView(activity, ArchiveFrameClock.Display, { event ->
            val window = sheet
            if (content === view && window != null && window.acceptsContentAction() && view.represents(owner.state.value)) {
                if (event == SetupArchiveFolderDialogContract.Event.OnDismissClicked) window.requestDismissal()
                else owner.event(event)
            }
        }, savedInstanceState?.getString(DRAFT_FOLDER_NAME).orEmpty()) { title -> if (content === view) sheet?.setContentTitle(title) }
        content = view
        val window = PortableDialogWindow(activity, activity.window,
            getString(R.string.setup_archive_folder_dialog_email_can_not_be_archived), "",
            getString(android.R.string.cancel), null, AppCompatR.attr.isLightTheme,
            takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = SheetContentSlots(view, view.actions, view::refreshAppearance),
        ) {
            if (content === view && canDismiss()) owner.event(SetupArchiveFolderDialogContract.Event.OnDismissClicked)
        }
        sheet = window
        window.useEditorBackPriority()
        window.setDismissalAdmission { content === view && canDismiss() }
        return window.dialog
    }

    private fun canDismiss(): Boolean {
        return !closeRequested && content?.canDismiss(model.state.value) == true
    }

    override fun onStart() {
        super.onStart()
        val view = content ?: return
        val window = sheet ?: return
        view.setStarted(true)
        updates = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    model.state.collect { state ->
                        if (content !== view) return@collect
                        if (state is SetupArchiveFolderDialogContract.State.Closed) {
                            closeDialog()
                        } else {
                            view.render(state)
                            if (content === view) window.refreshDismissalAdmission()
                        }
                    }
                }
                launch {
                    model.collectEffects { effect ->
                        if (content === view && effect == SetupArchiveFolderDialogContract.Effect.DismissDialog) closeDialog()
                    }
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        sheet?.rebindEnvironment()
    }

    override fun onStop() {
        updates?.cancel()
        updates = null
        content?.setStarted(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        sheet?.setOwnerResumed(true)
        if (closeRequested || model.state.value is SetupArchiveFolderDialogContract.State.Closed) closeDialog()
    }

    override fun onPause() {
        sheet?.setOwnerResumed(false)
        super.onPause()
    }

    private fun closeDialog() {
        closeRequested = true
        // A completion may race Activity state saving. Keep the request until onResume instead
        // of losing the transaction or marking DialogFragment dismissed before commit is legal.
        if (closeCommitted || !isAdded || parentFragmentManager.isStateSaved) return
        closeCommitted = true
        if (!resultDelivered) {
            resultDelivered = true
            setFragmentResult(SetupArchiveFolderDialogFragmentFactory.RESULT_CODE_DISMISS_REQUEST_KEY, Bundle.EMPTY)
        }
        dismiss()
    }

    // Do not send a result from onDismiss: DialogFragment also closes its window during
    // configuration-change view teardown, which is not a user dismissal or terminal outcome.
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(DRAFT_FOLDER_NAME, content?.draftFolderName)
        outState.putBoolean(RESULT_DELIVERED, resultDelivered)
        outState.putBoolean(CLOSE_REQUESTED, closeRequested)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        val retiring = content
        content = null
        retiring?.close()
        updates?.cancel()
        updates = null
        sheet?.close()
        sheet = null
        super.onDestroyView()
    }

    companion object Factory : SetupArchiveFolderDialogFragmentFactory {
        private const val TAG = "SetupArchiveFolderDialogFragmentFactory"
        private const val ACCOUNT_UUID_ARG = "SetupArchiveFolderDialogFragmentFactory_accountUuid"
        private const val DRAFT_FOLDER_NAME = "archive_folder_draft_name"
        private const val RESULT_DELIVERED = "archive_folder_result_delivered"
        private const val CLOSE_REQUESTED = "archive_folder_close_requested"

        override fun show(accountUuid: String, fragmentManager: FragmentManager) {
            SetupArchiveFolderDialogFragment().apply {
                arguments = Bundle().apply { putString(ACCOUNT_UUID_ARG, accountUuid) }
            }.show(fragmentManager, TAG)
        }
    }
}
