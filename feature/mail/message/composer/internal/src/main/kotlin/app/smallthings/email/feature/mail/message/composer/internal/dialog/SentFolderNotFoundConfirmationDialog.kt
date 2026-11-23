package app.smallthings.email.feature.mail.message.composer.internal.dialog

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.mail.message.composer.internal.R
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeStandardIconButtonView
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.NativeActionDescriptionView
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

/** A retained Reverb sheet; the DialogFragment alone owns confirmation result delivery. */
internal class SentFolderNotFoundConfirmationDialog(
    private val anchor: View,
    onAssignSentFolderClick: () -> Unit,
    onSendAndDeleteClick: () -> Unit,
    private val onDismiss: () -> Unit,
) : AutoCloseable {
    private var ui = anchor.context.reverbUiEnvironment()
    private var closed = false
    private var actionRequested = false
    private var ownerResumed = false
    private var inputReady = false
    private var closeGlyph: View? = null
    private var ownedSheet: NativeActionSheet? = null
    val dialog = NativeActionSheet(
        anchor,
        ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors),
        anchor.context.getString(R.string.sent_folder_not_found_dialog_title),
        ::requestAdmittedDismissal,
        closeIcon(anchor.context),
    ).also { ownedSheet = it }
    private val context = dialog.context
    private val message = ParagraphView(
        context, ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
        ui.textDensity, ui.fontResolver, ui.colors.onSurfaceVariant,
    ).apply { setText(context.getString(R.string.sent_folder_not_found_dialog_supporting_text)) }
    private val assignment = NativeSettingsRow(context, ui.colors.settingsControls).apply {
        bind(
            title = context.getString(R.string.sent_folder_not_found_dialog_assign_folder_action),
            icon = context.getDrawable(R.drawable.ic_sent_folder),
            onClick = { requestAction(onAssignSentFolderClick, assignmentAction = true) },
        )
    }
    private val groupRecipe = ui.appearance.groupSurfaces.settingsGroup
    private val assignmentGroup = groupRecipe.create(context).apply {
        addRow(assignment, NativeGroupLayout.LayoutParams(-1, -2))
    }
    private val body = ComposerSheetInteropFrame(context, ::rebindEnvironment, ::cancelPendingNativeInput).apply {
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(message, LinearLayout.LayoutParams(-1, -2))
            addView(assignmentGroup, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = (ui.appearance.modals.sheet.bodyGapDp * ui.textDensity.density).roundToInt()
            })
        }, FrameLayout.LayoutParams(-1, -2))
    }
    private val cancel = NativeMaterialButtonView(
        context, ui.appearance.buttons.neutralText, ui.textDensity, ui.fontResolver,
        onClick = { requestAction(onDismiss) },
    )
    private val send = NativeMaterialButtonView(
        context, ui.appearance.buttons.destructive, ui.textDensity, ui.fontResolver,
        onClick = { requestAction(onSendAndDeleteClick) },
    )
    private val actions = ComposerSheetInteropFrame(context, ::rebindEnvironment, ::cancelPendingNativeInput).apply {
        addView(ComposerSheetActions(context, cancel, send), FrameLayout.LayoutParams(-1, -2))
    }
    private val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
    private val actionsInput = NativeAndroidInteropNode(actions, actions.nativeInteropRequests)

    init {
        val content = dialog.contentContext
        dialog.setContent(body, actions, listOf(
            content.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
            content.hit(actions, listOf(actionsInput), minimumTouchTarget = Size.Zero),
        ), scrollable = true)
        inputReady = true
        rebindEnvironment()
    }

    /** Repaint the existing window and controls without replacing the pending confirmation. */
    fun rebindEnvironment() {
        if (closed) return
        ui = anchor.context.reverbUiEnvironment()
        dialog.updateStyle(ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
        message.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
            ui.textDensity, ui.fontResolver)
        message.animateTextColor(ui.colors.onSurfaceVariant)
        assignment.applyPalette(ui.colors.settingsControls)
        groupRecipe.bind(assignmentGroup, ui.colors)
        val groupLayout = assignmentGroup.layoutParams as LinearLayout.LayoutParams
        val gap = (ui.appearance.modals.sheet.bodyGapDp * ui.textDensity.density).roundToInt()
        if (groupLayout.topMargin != gap) {
            groupLayout.topMargin = gap
            assignmentGroup.layoutParams = groupLayout
        }
        cancel.bindTypography(ui.textDensity, ui.fontResolver)
        send.bindTypography(ui.textDensity, ui.fontResolver)
        cancel.bind(context.getString(R.string.sent_folder_not_found_dialog_cancel_action), true, ui.colors.buttonPalette)
        send.bind(context.getString(R.string.sent_folder_not_found_dialog_send_and_delete_action), true,
            ui.colors.buttonPalette)
        // updateStyle refreshes the library close callback; restore the direct-input admission.
        val target = closeControl() ?: error("Native sheet close target missing")
        target.bindAction(ui.textDensity.density,
            context.getString(R.string.sent_folder_not_found_dialog_cancel_action),
            true, ui.colors.onSurface, ::requestDirectDismissal)
    }

    fun setOwnerResumed(resumed: Boolean) {
        ownerResumed = resumed
        if (!resumed) cancelPendingNativeInput()
    }

    private fun interactiveWindow(): Boolean {
        val window = dialog.window?.decorView ?: return false
        return !closed && !actionRequested && ownerResumed && dialog.isShowing &&
            dialog.hasCurrentWindowFocus && window.isShown && window.windowVisibility == View.VISIBLE
    }

    // Pinned NativeStandardIconButtonView owns the supplied glyph inside its public ActionVisual.
    private fun closeControl(): NativeStandardIconButtonView? =
        closeGlyph?.parent?.parent as? NativeStandardIconButtonView

    private fun cancelPendingNativeInput() {
        if (!inputReady) return
        dialog.contentContext.inputRoot.cancelPointerInput()
        assignment.cancelPendingInputEvents()
        cancel.cancelInput()
        send.cancelInput()
        closeControl()?.cancelInput()
    }

    private fun requestDirectDismissal() {
        val glyph = closeGlyph ?: return
        if (!interactiveWindow() || !glyph.isShown || glyph.windowVisibility != View.VISIBLE) return
        requestAdmittedDismissal()
    }

    /** Native Back/scrim/drag already admitted a hide. Let its completion retire the same route,
     * even if focus or lifecycle changed during the animation; teardown is still ignored.
     */
    private fun requestAdmittedDismissal() {
        if (closed || actionRequested || ownedSheet?.isShowing != true) return
        actionRequested = true
        onDismiss()
    }

    private fun requestAction(action: () -> Unit, assignmentAction: Boolean = false) {
        val source = if (assignmentAction) assignment else actions
        if (!interactiveWindow() || !source.isShown || source.windowVisibility != View.VISIBLE) return
        actionRequested = true
        action()
    }

    override fun close() {
        if (closed) return
        closed = true
        cancelPendingNativeInput()
        inputReady = false
        bodyInput.close()
        actionsInput.close()
        cancel.close()
        send.close()
    }

    private fun closeIcon(context: Context): NativeActionSheetIcon {
        val image = ImageView(context).apply { setImageResource(android.R.drawable.ic_menu_close_clear_cancel) }
        val description = NativeActionDescriptionView(context,
            context.getString(R.string.sent_folder_not_found_dialog_cancel_action))
        val glyph = FrameLayout(context).apply {
            addView(image, FrameLayout.LayoutParams(-1, -1))
            addView(description, FrameLayout.LayoutParams(-1, -1))
        }
        closeGlyph = glyph
        return NativeActionSheetIcon(glyph,
            { cursor, node -> description.bindAccessibility(cursor) { node(glyph) } },
            { ink -> image.imageTintList = ColorStateList.valueOf(ink) })
    }
}

/** Ordinary Android descendants participate in the sheet's shared pointer owner. */
private class ComposerSheetInteropFrame(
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
        if (callbacksReady && isAttachedToWindow && visibility != View.VISIBLE) onInputInterrupted()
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

/** Retain both controls while allowing long labels and accessibility fonts to stack. */
private class ComposerSheetActions(
    context: Context,
    private val cancel: NativeMaterialButtonView,
    private val send: NativeMaterialButtonView,
) : LinearLayout(context) {
    init {
        gravity = Gravity.END
        addView(NativeButtonTouchTarget(cancel), LayoutParams(-2, -2))
        addView(NativeButtonTouchTarget(send), LayoutParams(-2, -2))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val required = cancel.preferredWidth(false) + send.preferredWidth(false)
        val width = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        orientation = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED || required <= width) {
            HORIZONTAL
        } else {
            VERTICAL
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
