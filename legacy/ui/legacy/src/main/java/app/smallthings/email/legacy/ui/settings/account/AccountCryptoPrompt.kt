package app.smallthings.email.legacy.ui.settings.account

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.method.LinkMovementMethod
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import java.util.function.Consumer
import kotlin.math.roundToInt
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSettingsRowStyle
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.font.FontStyle
import smallthingz.ui.text.font.FontSynthesis
import smallthingz.ui.text.font.FontWeight
import smallthingz.ui.text.view.NativeActionDescriptionView
import smallthingz.ui.text.view.ParagraphView

/**
 * Retained content for a Fragment-owned account prompt. The Fragment owns dialog dismissal and
 * results; [close] only retires content/input and must be called from onDestroyView.
 */
class AccountCryptoPrompt(anchor: View, title: String, onDismiss: Runnable) : AutoCloseable {
    private val initial = anchor.context.reverbUiEnvironment()
    private var closed = false
    private var built = false
    private val closeGlyph = object : NativeActionDescriptionView(
        anchor.context, anchor.context.getString(android.R.string.cancel),
    ) {
        private val glyph = context.getDrawable(android.R.drawable.ic_menu_close_clear_cancel)!!.mutate()
        override fun onDraw(canvas: Canvas) {
            glyph.setBounds(0, 0, width, height)
            glyph.draw(canvas)
        }
        fun tint(color: Int) { glyph.setTint(color); invalidate() }
    }
    val dialog = NativeActionSheet(
        anchor,
        initial.appearance.modals.actionSheetStyle(initial.textDensity, initial.fontResolver, initial.colors),
        title,
        onDismiss = { if (!closed) onDismiss.run() },
        closeIcon = NativeActionSheetIcon(
            closeGlyph,
            { cursor, node -> closeGlyph.bindAccessibility(cursor) { node(closeGlyph) } },
            closeGlyph::tint,
        ),
    )
    private val body = InteropFrame(dialog.context) { bindAppearance() }
    private val actions = InteropFrame(dialog.context) { bindAppearance() }
    private val groupRecipe = initial.appearance.groupSurfaces.settingsGroup
    private val group = groupRecipe.create(dialog.context)
    private val actionColumn = LinearLayout(dialog.context).apply { orientation = LinearLayout.VERTICAL }
    private val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
    private val actionInput = NativeAndroidInteropNode(actions, actions.nativeInteropRequests)
    private val messages = mutableListOf<ParagraphView>()
    private val linkedMessages = mutableListOf<LinkedMessage>()
    private val rows = mutableListOf<NativeSettingsRow>()
    private val toggleBindings = mutableListOf<() -> Unit>()
    private val toggles = mutableListOf<NativeToggleRow>()
    private val buttonBindings = mutableListOf<() -> Unit>()
    private val buttons = mutableListOf<NativeMaterialButtonView>()

    init {
        body.addView(group, FrameLayout.LayoutParams(-1, -2))
        actions.addView(actionColumn, FrameLayout.LayoutParams(-1, -2))
    }

    fun addMessage(text: CharSequence, links: Boolean) {
        check(!built)
        val view: View = if (links) {
            LinkedMessage(dialog.context).apply {
                // Keep the original URLSpans, movement and accessibility behavior.
                this.text = text
                movementMethod = LinkMovementMethod.getInstance()
                linkedMessages += this
            }
        } else {
            ParagraphView(
                dialog.context,
                initial.appearance.typography[NativeTypographyRole.BODY_LARGE],
                initial.textDensity,
                initial.fontResolver,
                initial.colors.settingsControls.content,
            ).apply {
                setText(text.toString())
                messages += this
            }
        }
        setMessagePadding(view)
        group.addRow(view, NativeGroupLayout.LayoutParams(-1, -2))
    }

    private fun setMessagePadding(view: View) {
        val rowStyle = NativeSettingsRowStyle()
        val density = view.resources.displayMetrics.density
        view.setPaddingRelative(
            (rowStyle.horizontalPaddingDp * density).roundToInt(),
            (rowStyle.verticalPaddingDp * density).roundToInt(),
            (rowStyle.horizontalPaddingDp * density).roundToInt(),
            (rowStyle.verticalPaddingDp * density).roundToInt(),
        )
    }

    fun addChoice(label: String, icon: Drawable?, selected: Boolean, onSelected: Runnable) {
        check(!built)
        val row = NativeSettingsRow(dialog.context, initial.colors.settingsControls).apply {
            bind(title = label, icon = icon) { if (!closed) onSelected.run() }
            isSelected = selected
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = RadioButton::class.java.name
                    info.isCheckable = true
                    info.isChecked = selected
                }
            }
        }
        rows += row
        group.addRow(row, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = rows.size > 1 })
    }

    fun addToggle(label: String, checked: Boolean, onChanged: Consumer<Boolean>) {
        check(!built)
        var current = checked
        val title = ParagraphView(
            dialog.context,
            initial.appearance.typography[NativeTypographyRole.BODY_LARGE],
            initial.textDensity,
            initial.fontResolver,
            initial.colors.settingsControls.content,
        ).apply { setText(label) }
        lateinit var row: NativeToggleRow
        fun bind() {
            val ui = dialog.context.reverbUiEnvironment()
            title.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver)
            title.animateTextColor(ui.colors.settingsControls.content)
            row.bindToggle(current, true, ui.textDensity.density, ui.colors.ink, ui.colors.switchPalette)
        }
        row = NativeToggleRow(
            dialog.context, title, null,
            NativeMaterialSwitchView(dialog.context, initial.colors.switchPalette),
            onChanged = { value ->
                if (!closed) {
                    current = value
                    onChanged.accept(value)
                    bind()
                }
            },
        )
        toggles += row
        toggleBindings += ::bind
        group.addRow(row, NativeGroupLayout.LayoutParams(-1, -2))
    }

    fun addAction(label: String, primary: Boolean, action: Runnable) {
        check(!built)
        val button = NativeMaterialButtonView(
            dialog.context,
            if (primary) initial.appearance.buttons.filled else initial.appearance.buttons.neutralText,
            initial.textDensity,
            initial.fontResolver,
            onClick = { if (!closed) action.run() },
        )
        buttons += button
        buttonBindings += {
            val ui = dialog.context.reverbUiEnvironment()
            button.bindTypography(ui.textDensity, ui.fontResolver)
            button.bind(label, true, ui.colors.buttonPalette)
        }
        actionColumn.addView(NativeButtonTouchTarget(button), LinearLayout.LayoutParams(-1, -2))
    }

    fun build(): NativeActionSheet {
        check(!built)
        built = true
        dialog.setContent(
            body, actions,
            listOf(
                dialog.contentContext.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
                dialog.contentContext.hit(actions, listOf(actionInput), minimumTouchTarget = Size.Zero),
            ),
            scrollable = true,
        )
        bindAppearance()
        return dialog
    }

    private fun bindAppearance() {
        if (closed) return
        val ui = dialog.context.reverbUiEnvironment()
        dialog.updateStyle(initial.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
        groupRecipe.bind(group, ui.colors)
        messages.forEach {
            it.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver)
            it.animateTextColor(ui.colors.settingsControls.content)
            setMessagePadding(it)
        }
        linkedMessages.forEach {
            it.bindAppearance(ui)
            setMessagePadding(it)
        }
        rows.forEach { it.applyPalette(ui.colors.settingsControls) }
        toggleBindings.forEach { it() }
        buttonBindings.forEach { it() }
    }

    override fun close() {
        if (closed) return
        closed = true
        bodyInput.close()
        actionInput.close()
        toggles.forEach(NativeToggleRow::close)
        buttons.forEach(NativeMaterialButtonView::close)
    }

    /** Android owns URLSpan input; project the actual role through NativeText's public style API. */
    private class LinkedMessage(context: Context) : NativeText(context, context.reverbUiEnvironment().colors.settingsControls) {
        private var resolvedTypeface: Typeface? = null

        fun bindAppearance(ui: ReverbUiEnvironment) {
            val role = NativeTypographyRole.BODY_LARGE
            val style = ui.appearance.typography[role]
            val size = if (style.fontSize.isSp) style.fontSize.value else role.style.fontSizeSp
            val height = when {
                style.lineHeight.isSp -> style.lineHeight.value
                style.lineHeight.isEm -> style.lineHeight.value * size
                else -> role.style.lineHeightSp
            }
            applyStyle(NativeTextStyle(
                sizeSp = size,
                lineHeightSp = height,
                weight = style.fontWeight?.weight ?: role.style.fontWeight,
                letterSpacing = if (style.letterSpacing.isEm) style.letterSpacing.value else 0f,
                letterSpacingSp = if (style.letterSpacing.isSp) style.letterSpacing.value else null,
                includeFontPadding = style.platformStyle?.includeFontPadding ?: false,
                lineHeightStyle = style.lineHeightStyle,
                italic = style.fontStyle == FontStyle.Italic,
            ))
            applyPalette(ui.colors.settingsControls)
            resolvedTypeface = ui.fontResolver.resolve(
                style.fontFamily,
                style.fontWeight ?: FontWeight.Normal,
                style.fontStyle ?: FontStyle.Normal,
                style.fontSynthesis ?: FontSynthesis.All,
            ).value
            typeface = resolvedTypeface
            setLinkTextColor(ui.colors.settingsControls.accent)
            highlightColor = ui.colors.settingsControls.selection
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            bindAppearance(context.reverbUiEnvironment())
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            // NativeText may refresh its Android metrics; retain the actual appearance resolver's family.
            val face = resolvedTypeface
            if (face != null && typeface !== face) {
                typeface = face
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
    }

    private class InteropFrame(context: Context, private val changed: () -> Unit) :
        FrameLayout(context), NativeAndroidInteropHost {
        override val nativeInteropRequests = NativeAndroidInteropRequests()
        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
            nativeInteropRequests.request(disallowIntercept)
            super.requestDisallowInterceptTouchEvent(disallowIntercept)
        }
        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            changed()
        }
    }
}
