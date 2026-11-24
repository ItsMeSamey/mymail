package app.smallthings.email.legacy.fragment

import android.content.Context
import android.content.DialogInterface
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.smallthings.email.core.ui.theme.api.reverbActionSheet
import app.smallthings.email.core.ui.theme.api.ReverbSheetActionRow
import app.smallthings.email.core.ui.theme.api.nativeSheetCloseIcon
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeDeterminateLinearProgress
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeStandardIconButtonView
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

/** One native modal window. Fragment owners retain result and controller-listener ownership. */
class NativeLegacyDialogSheet private constructor(
    private val anchor: View,
    private val title: String?,
    private val message: String?,
    private val confirmLabel: String?,
    private val cancelLabel: String?,
    private val destructiveButton: Int?,
    private val maximum: Int?,
    private val unit: String?,
    private val onButton: ButtonAction?,
    private val onCancel: Runnable,
) : AutoCloseable {
    fun interface ButtonAction {
        fun onClick(which: Int)
    }

    private var ui = anchor.context.reverbUiEnvironment()
    @Volatile private var closed = false
    private var exiting = false
    private var delivered = false
    private var buttonInterrupted = false
    private var ownerResumed = false
    private var inputReady = false
    private val closeIcon = anchor.context.nativeSheetCloseIcon()
    private val closeGlyph = closeIcon.view
    private var ownedSheet: NativeActionSheet? = null
    val dialog = reverbActionSheet(
        anchor, ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors),
        title.orEmpty(), { finishDismissal(null) }, closeIcon,
    ).also { ownedSheet = it }
    private val context = dialog.context
    private val main = Handler(Looper.getMainLooper())
    private val pendingProgress = AtomicBoolean()
    private val latestProgress = AtomicInteger()
    private val renderProgress = Runnable {
        pendingProgress.set(false)
        if (!closed) bindProgress()
    }
    private val paragraph = ParagraphView(
        context, ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
        ui.textDensity, ui.fontResolver, ui.colors.onSurfaceVariant,
    ).apply {
        setText(message.orEmpty())
        isScreenReaderFocusable = true
    }
    private val progress = maximum?.let {
        NativeDeterminateLinearProgress(context, ui.colors.primary,
            ui.colors.secondaryContainer, ui.textDensity.density)
    }
    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        if (progress != null) addView(progress, LinearLayout.LayoutParams(-1, -2))
        addView(paragraph, LinearLayout.LayoutParams(-1, -2))
    }
    private val body = LegacySheetInteropFrame(context, ::rebindEnvironment, ::cancelPendingNativeInput).apply {
        addView(content, FrameLayout.LayoutParams(-1, -2))
    }
    private val buttons = buildList {
        if (cancelLabel != null) add(NativeMaterialButtonView(
            context, if (destructiveButton == DialogInterface.BUTTON_NEGATIVE) ui.appearance.buttons.destructive
                else ui.appearance.buttons.neutralText, ui.textDensity, ui.fontResolver,
            onClick = { requestButton(if (confirmLabel == null) DialogInterface.BUTTON_NEUTRAL
                else DialogInterface.BUTTON_NEGATIVE) },
        ))
        if (confirmLabel != null) add(NativeMaterialButtonView(
            context, if (destructiveButton == DialogInterface.BUTTON_POSITIVE) ui.appearance.buttons.destructive
                else ui.appearance.buttons.filled,
            ui.textDensity, ui.fontResolver,
            onClick = { requestButton(DialogInterface.BUTTON_POSITIVE) },
        ))
    }
    private val actions = LegacySheetInteropFrame(context, ::rebindEnvironment, ::cancelPendingNativeInput).apply {
        if (buttons.isNotEmpty()) addView(ReverbSheetActionRow(context, buttons),
            FrameLayout.LayoutParams(-1, -2))
    }
    private val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
    private val actionsInput = NativeAndroidInteropNode(actions, actions.nativeInteropRequests)
    private val accessibility = ArrayList<AutoCloseable>()

    init {
        val nativeContent = dialog.contentContext
        dialog.setContent(body, actions, listOf(
            nativeContent.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
            nativeContent.hit(actions, listOf(actionsInput), minimumTouchTarget = Size.Zero),
        ), scrollable = true)
        val semantics = nativeContent.accessibility
        accessibility += paragraph.bindPlainTextAccessibility(semantics.cursor, semantics.geometry,
            sourceNode = { semantics.sourceNode(paragraph) }) { !closed && semantics.sourceNode(paragraph).present }
        progress?.let { indicator ->
            accessibility += indicator.bindAccessibility(semantics.geometry) {
                !closed && semantics.sourceNode(indicator).present
            }
        }
        buttons.forEach { button ->
            accessibility += button.mergedRowAccessibility.bindSourceGeometry(semantics.geometry,
                { view -> semantics.sourceNode(view, if (view === button)
                    button.minimumTouchTargetDp * ui.textDensity.density else 0f) }) {
                !closed && semantics.sourceNode(button).present
            }
        }
        inputReady = true
        rebindEnvironment()
    }

    /** MessagingController may report from a worker. Coalesce without retaining an obsolete owner. */
    fun setProgress(value: Int) {
        if (closed) return
        latestProgress.set(value)
        if (pendingProgress.compareAndSet(false, true)) {
            main.post(renderProgress)
            // A worker can race close() between its first check and post().
            if (closed) main.removeCallbacks(renderProgress)
        }
    }

    fun rebindEnvironment() {
        if (closed) return
        ui = anchor.context.reverbUiEnvironment()
        dialog.updateStyle(ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
        paragraph.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
            ui.textDensity, ui.fontResolver)
        paragraph.animateTextColor(ui.colors.onSurfaceVariant)
        if (maximum != null) {
            val layout = paragraph.layoutParams as LinearLayout.LayoutParams
            layout.topMargin = (ui.appearance.modals.sheet.bodyGapDp * ui.textDensity.density).roundToInt()
            paragraph.layoutParams = layout
            bindProgress()
        }
        buttons.forEachIndexed { index, button ->
            button.bindTypography(ui.textDensity, ui.fontResolver)
            button.bind(if (index == 0 && cancelLabel != null) cancelLabel else confirmLabel.orEmpty(),
                true, ui.colors.buttonPalette)
        }
        // This fragment also checks foreground input admission before starting a title dismissal.
        val close = (closeGlyph.parent?.parent as? NativeStandardIconButtonView)
            ?: error("Native sheet close target missing")
        close.bindAction(ui.textDensity.density, context.getString(android.R.string.cancel),
            true, ui.colors.onSurface, ::requestDirectCancellation)
    }

    private fun bindProgress() {
        val limit = maximum?.coerceAtLeast(0) ?: return
        val current = latestProgress.get().coerceIn(0, limit)
        progress?.bind(if (limit > 0) current.toFloat() / limit else 0f,
            ui.colors.primary, ui.colors.secondaryContainer, ui.textDensity.density,
            operationId = 1L, terminal = limit > 0 && current >= limit)
        paragraph.setText(String.format(Locale.getDefault(), "%1d/%2d %s", current, limit, unit.orEmpty()))
    }

    fun setOwnerResumed(resumed: Boolean) {
        ownerResumed = resumed
        if (!resumed) cancelPendingNativeInput()
    }

    private fun interactiveWindow(): Boolean {
        val window = dialog.window?.decorView ?: return false
        return !closed && !exiting && ownerResumed && dialog.isShowing &&
            dialog.hasCurrentWindowFocus && window.isShown && window.windowVisibility == View.VISIBLE
    }

    private fun cancelPendingNativeInput() {
        if (!inputReady) return
        if (exiting) buttonInterrupted = true
        dialog.contentContext.inputRoot.cancelPointerInput()
        buttons.forEach(NativeMaterialButtonView::cancelInput)
        (closeGlyph.parent?.parent as? NativeStandardIconButtonView)?.cancelInput()
    }

    private fun requestDirectCancellation() {
        if (!interactiveWindow() || !closeGlyph.isShown || closeGlyph.windowVisibility != View.VISIBLE) return
        dialog.requestAnimatedDismiss()
    }

    private fun requestButton(which: Int) {
        if (!interactiveWindow() || !actions.isShown || actions.windowVisibility != View.VISIBLE) return
        exiting = true
        buttonInterrupted = false
        dialog.requestAnimatedDismiss(
            onHidden = { finishDismissal(which) },
            onInterrupted = { exiting = false },
        )
    }

    private fun finishDismissal(which: Int?) {
        if (closed || delivered || ownedSheet?.isShowing != true) return
        delivered = true
        exiting = true
        when {
            which == null -> onCancel.run()
            !buttonInterrupted && ownerResumed && dialog.hasCurrentWindowFocus -> onButton?.onClick(which)
            else -> dialog.dismiss()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        cancelPendingNativeInput()
        inputReady = false
        main.removeCallbacks(renderProgress)
        pendingProgress.set(false)
        accessibility.forEach(AutoCloseable::close)
        accessibility.clear()
        bodyInput.close()
        actionsInput.close()
        buttons.forEach(NativeMaterialButtonView::close)
    }


    companion object {
        @JvmStatic
        fun confirmation(anchor: View, title: String?, message: String?, confirmLabel: String?,
            cancelLabel: String, onButton: ButtonAction, onCancel: Runnable): NativeLegacyDialogSheet =
            confirmation(anchor, title, message, confirmLabel, cancelLabel, false, onButton, onCancel)

        @JvmStatic
        fun confirmation(anchor: View, title: String?, message: String?, confirmLabel: String?,
            cancelLabel: String, destructive: Boolean, onButton: ButtonAction, onCancel: Runnable): NativeLegacyDialogSheet =
            confirmation(anchor, title, message, confirmLabel, cancelLabel,
                if (destructive) DialogInterface.BUTTON_POSITIVE else null, onButton, onCancel)

        @JvmStatic
        fun confirmation(anchor: View, title: String?, message: String?, confirmLabel: String?,
            cancelLabel: String, destructiveButton: Int?, onButton: ButtonAction, onCancel: Runnable): NativeLegacyDialogSheet =
            NativeLegacyDialogSheet(anchor, title, message, confirmLabel, cancelLabel, destructiveButton,
                null, null, onButton, onCancel)

        @JvmStatic
        fun progress(anchor: View, message: String?, maximum: Int, unit: String,
            onCancel: Runnable): NativeLegacyDialogSheet =
            NativeLegacyDialogSheet(anchor, message, null, null, null, null, maximum, unit, null, onCancel)
    }
}

/** Both native controls and retained Android descendants use the sheet's existing input owner. */
private class LegacySheetInteropFrame(
    context: Context,
    private val onEnvironmentChanged: () -> Unit,
    private val onInputInterrupted: () -> Unit,
) : FrameLayout(context), NativeAndroidInteropHost {
    override val nativeInteropRequests = NativeAndroidInteropRequests()
    private var callbacksReady = false

    init { callbacksReady = true }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (callbacksReady) onEnvironmentChanged()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (callbacksReady && !hasWindowFocus) onInputInterrupted()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (callbacksReady && visibility != View.VISIBLE && isAttachedToWindow) onInputInterrupted()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (callbacksReady && isAttachedToWindow && (visibility != View.VISIBLE || !isShown)) onInputInterrupted()
    }

    override fun onDetachedFromWindow() {
        if (callbacksReady) onInputInterrupted()
        super.onDetachedFromWindow()
    }

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        nativeInteropRequests.request(disallowIntercept)
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }
}
