package app.smallthings.email.legacy.ui.compose

import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.R as DesignSystemR
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeIndeterminateLinearProgress
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeStandardIconButtonView
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.NativeActionDescriptionView
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.max
import kotlin.math.roundToInt

/** A Fragment-owned prompt; crypto decisions and cancellation admission remain with the caller. */
internal class NativeComposerPromptSheet private constructor(
    private val anchor: View,
    title: String?,
    parts: List<Part>,
    actions: List<Action>,
    showProgress: Boolean,
    private val canCancel: () -> Boolean,
    private val onCancel: (Dialog) -> Unit,
) : AutoCloseable {
    private data class Part(val text: String = "", val icon: Int = 0, val tint: Int = 0, val diagram: Boolean = false)
    private data class Action(val label: Int, val which: Int, val listener: DialogInterface.OnClickListener?)

    private var ui = anchor.context.reverbUiEnvironment()
    private var closed = false
    private var actionRequested = false
    private var ownerResumed = false
    private var inputReady = false
    private var ownedSheet: NativeActionSheet? = null
    private val closeGlyph = FrameLayout(anchor.context)
    private val closeImage = ImageView(anchor.context).apply {
        setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
    }
    private val closeDescription = NativeActionDescriptionView(anchor.context,
        anchor.context.getString(android.R.string.cancel))
    private val closeIcon = NativeActionSheetIcon(closeGlyph.apply {
        addView(closeImage, FrameLayout.LayoutParams(-1, -1))
        addView(closeDescription, FrameLayout.LayoutParams(-1, -1))
    }, { cursor, node -> closeDescription.bindAccessibility(cursor) { node(closeGlyph) } },
        { ink -> closeImage.imageTintList = ColorStateList.valueOf(ink) })

    val dialog = NativeActionSheet(
        anchor, ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors),
        title.orEmpty(), ::requestAdmittedCancellation, closeIcon,
    ).also { ownedSheet = it }
    private val context = dialog.context
    private val paragraphs = ArrayList<ParagraphView>()
    private val icons = ArrayList<Pair<ImageView, Int>>()
    private val progress = if (showProgress) dialog.contentContext.runtime.let { runtime ->
        NativeIndeterminateLinearProgress(context, ui.colors.primary, ui.colors.secondaryContainer,
            ui.textDensity.density, runtime.frames, runtime.scope) { readCachedAnimatorDurationScale(context) }
    } else null
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        progress?.let { addView(it, LinearLayout.LayoutParams(-1, -2)) }
        parts.forEach { part ->
            val row = when {
                part.diagram -> LinearLayout(context).apply {
                    gravity = Gravity.CENTER
                    addView(icon(DesignSystemR.drawable.ic_no_encryption, R.attr.openpgp_dark_grey))
                    addView(icon(DesignSystemR.drawable.ic_chevron_right, 0))
                    addView(icon(DesignSystemR.drawable.ic_lock, R.attr.openpgp_green))
                }
                part.icon != 0 -> LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                    addView(icon(part.icon, part.tint))
                    addView(paragraph(part.text), LinearLayout.LayoutParams(0, -2, 1f).apply {
                        marginStart = gap()
                    })
                }
                else -> paragraph(part.text)
            }
            addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }
    private val body = ComposerPromptInteropFrame(context, ::rebindEnvironment, ::cancelPendingNativeInput).apply {
        addView(column, FrameLayout.LayoutParams(-1, -2))
    }
    private val buttons = actions.map { action ->
        NativeMaterialButtonView(context,
            if (action.which == DialogInterface.BUTTON_NEGATIVE) ui.appearance.buttons.neutralText
            else ui.appearance.buttons.filled,
            ui.textDensity, ui.fontResolver,
            onClick = { requestAction {
                action.listener?.onClick(dialog, action.which)
                dialog.dismiss()
            } },
        ) to action.label
    }
    private val footer = ComposerPromptInteropFrame(context, ::rebindEnvironment, ::cancelPendingNativeInput).apply {
        if (buttons.isNotEmpty()) addView(ComposerPromptActions(context, buttons.map { it.first }),
            FrameLayout.LayoutParams(-1, -2))
    }
    private val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
    private val footerInput = NativeAndroidInteropNode(footer, footer.nativeInteropRequests)
    private val accessibility = ArrayList<AutoCloseable>()

    init {
        val content = dialog.contentContext
        dialog.setContent(body, footer, listOf(
            content.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
            content.hit(footer, listOf(footerInput), minimumTouchTarget = Size.Zero),
        ), scrollable = true)
        val semantics = content.accessibility
        paragraphs.forEach { text ->
            accessibility += text.bindPlainTextAccessibility(semantics.cursor, semantics.geometry,
                sourceNode = { semantics.sourceNode(text) }) { !closed && semantics.sourceNode(text).present }
        }
        progress?.let { indicator ->
            accessibility += indicator.bindAccessibility(semantics.geometry) {
                !closed && semantics.sourceNode(indicator).present
            }
        }
        buttons.forEach { (button, _) ->
            accessibility += button.mergedRowAccessibility.bindSourceGeometry(semantics.geometry,
                { view -> semantics.sourceNode(view, if (view === button)
                    button.minimumTouchTargetDp * ui.textDensity.density else 0f) }) {
                !closed && semantics.sourceNode(button).present
            }
        }
        inputReady = true
        dialog.setDismissalAdmission { !closed && canCancel() }
        rebindEnvironment()
    }

    private fun paragraph(text: String) = ParagraphView(
        context, ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
        ui.textDensity, ui.fontResolver, ui.colors.onSurfaceVariant,
    ).apply {
        setText(text)
        isScreenReaderFocusable = true
        paragraphs += this
    }

    private fun icon(drawable: Int, tint: Int) = ImageView(context).apply {
        setImageResource(drawable)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        icons += this to tint
    }

    private fun gap() = (ui.appearance.modals.sheet.bodyGapDp * ui.textDensity.density).roundToInt()

    fun rebindEnvironment() {
        if (closed) return
        ui = anchor.context.reverbUiEnvironment()
        dialog.updateStyle(ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
        paragraphs.forEach {
            it.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM], ui.textDensity, ui.fontResolver)
            it.animateTextColor(ui.colors.onSurfaceVariant)
        }
        for (index in 0 until column.childCount) {
            val row = column.getChildAt(index)
            (row.layoutParams as LinearLayout.LayoutParams).let {
                it.topMargin = if (index == 0) 0 else gap()
                row.layoutParams = it
            }
        }
        icons.forEach { (icon, tint) ->
            val color = if (tint == 0) ui.colors.onSurfaceVariant else {
                val values = context.obtainStyledAttributes(intArrayOf(tint))
                try { values.getColor(0, ui.colors.onSurfaceVariant) } finally { values.recycle() }
            }
            icon.imageTintList = ColorStateList.valueOf(color)
        }
        progress?.bindColors(ui.colors.primary, ui.colors.secondaryContainer, ui.textDensity.density)
        buttons.forEach { (button, label) ->
            button.bindTypography(ui.textDensity, ui.fontResolver)
            button.bind(context.getString(label), true, ui.colors.buttonPalette)
        }
        refreshCancellation()
    }

    /** Native close is a direct callback, so busy policy must cover it as well as Back/drag/scrim. */
    fun refreshCancellation() {
        if (closed) return
        dialog.refreshDismissalAdmission()
        // Pinned NativeStandardIconButtonView owns the supplied glyph inside its public ActionVisual.
        val target = (closeGlyph.parent?.parent as? NativeStandardIconButtonView)
            ?: error("Native sheet close target missing")
        val allowed = canCancel()
        target.bindAction(ui.textDensity.density, context.getString(android.R.string.cancel),
            allowed, ui.colors.onSurface, ::requestDirectCancellation)
        target.visibility = if (allowed) View.VISIBLE else View.INVISIBLE
        target.importantForAccessibility = if (allowed) View.IMPORTANT_FOR_ACCESSIBILITY_NO
            else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (!allowed) target.cancelInput()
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

    private fun cancelPendingNativeInput() {
        if (!inputReady) return
        dialog.contentContext.inputRoot.cancelPointerInput()
        buttons.forEach { it.first.cancelInput() }
        (closeGlyph.parent?.parent as? NativeStandardIconButtonView)?.cancelInput()
    }

    private fun requestDirectCancellation() {
        if (!interactiveWindow() || !closeGlyph.isShown || closeGlyph.windowVisibility != View.VISIBLE) return
        requestAdmittedCancellation()
    }

    /** The native owner invokes this after an admitted hide gesture/Back animation finishes.
     * A transient pause must not revoke that earlier cancellation or leave an invisible sheet open.
     */
    private fun requestAdmittedCancellation() {
        if (closed || actionRequested || ownedSheet?.isShowing != true || !canCancel()) return
        actionRequested = true
        onCancel(dialog)
    }

    private fun requestAction(action: () -> Unit) {
        if (!interactiveWindow() || !footer.isShown || footer.windowVisibility != View.VISIBLE) return
        actionRequested = true
        action()
    }

    override fun close() {
        if (closed) return
        closed = true
        cancelPendingNativeInput()
        inputReady = false
        accessibility.forEach(AutoCloseable::close)
        accessibility.clear()
        bodyInput.close()
        footerInput.close()
        buttons.forEach { it.first.close() }
        // The same native sheet window owns and retires the progress frame scope.
    }

    companion object {
        fun progress(anchor: View, title: String?, message: String?, canCancel: () -> Boolean,
            onCancel: (Dialog) -> Unit): NativeComposerPromptSheet =
            NativeComposerPromptSheet(anchor, title, listOf(Part(message.orEmpty())), emptyList(),
                true, canCancel, onCancel)

        fun crypto(anchor: View, layout: Int, positiveLabel: Int,
            positive: DialogInterface.OnClickListener?, negativeLabel: Int,
            negative: DialogInterface.OnClickListener?, canCancel: () -> Boolean,
            onCancel: (Dialog) -> Unit): NativeComposerPromptSheet {
            val context = anchor.context
            fun text(id: Int) = Part(context.getString(id))
            fun positiveBullet(id: Int) = Part(context.getString(id), DesignSystemR.drawable.ic_add_circle,
                R.attr.tintColorBulletPointPositive)
            fun negativeBullet(id: Int) = Part(context.getString(id), DesignSystemR.drawable.ic_do_not_disturb_on,
                R.attr.tintColorBulletPointNegative)
            val (title, parts) = when (layout) {
                R.layout.openpgp_enabled_error_dialog -> R.string.openpgp_enabled_error_title to
                    listOf(text(R.string.openpgp_enabled_error_msg))
                R.layout.openpgp_encrypt_description_dialog -> R.string.openpgp_encryption to listOf(
                    text(R.string.openpgp_description_text1), Part(diagram = true),
                    text(R.string.openpgp_description_text2), text(R.string.openpgp_description_text3),
                )
                R.layout.openpgp_inline_dialog -> R.string.openpgp_inline_title to listOf(
                    text(R.string.openpgp_inline_text), positiveBullet(R.string.openpgp_inline_plus_compat),
                    negativeBullet(R.string.openpgp_inline_minus_transit), negativeBullet(R.string.openpgp_inline_minus_attach),
                )
                R.layout.openpgp_sign_only_dialog -> R.string.openpgp_dialog_sign_only_title to listOf(
                    text(R.string.openpgp_dialog_sign_only_text),
                    positiveBullet(R.string.openpgp_dialog_sign_only_plus_verified),
                    negativeBullet(R.string.openpgp_dialog_sign_only_minus_break),
                    negativeBullet(R.string.openpgp_dialog_sign_only_minus_attach),
                    Part(context.getString(R.string.openpgp_dialog_sign_only_neutral_encsigned),
                        DesignSystemR.drawable.ic_adjust, R.attr.tintColorBulletPointNeutral),
                )
                else -> error("Unsupported composer crypto prompt")
            }
            val actions = buildList {
                if (negativeLabel != 0) add(Action(negativeLabel, DialogInterface.BUTTON_NEGATIVE, negative))
                if (positiveLabel != 0) add(Action(positiveLabel, DialogInterface.BUTTON_POSITIVE, positive))
            }
            return NativeComposerPromptSheet(anchor, context.getString(title), parts, actions,
                false, canCancel, onCancel)
        }
    }
}

private class ComposerPromptInteropFrame(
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

private class ComposerPromptActions(
    context: Context,
    private val buttons: List<NativeMaterialButtonView>,
) : LinearLayout(context) {
    init {
        gravity = Gravity.END
        buttons.forEach { addView(NativeButtonTouchTarget(it), LayoutParams(-2, -2)) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val required = buttons.sumOf {
            max(it.preferredWidth(false), (it.minimumTouchTargetDp * resources.displayMetrics.density).roundToInt())
        }
        val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        orientation = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED || required <= available) {
            HORIZONTAL
        } else VERTICAL
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
