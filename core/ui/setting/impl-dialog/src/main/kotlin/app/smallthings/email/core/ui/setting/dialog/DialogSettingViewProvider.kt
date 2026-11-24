package app.smallthings.email.core.ui.setting.dialog

import android.content.Context
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Parcelable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import app.smallthings.email.core.ui.setting.Setting
import app.smallthings.email.core.ui.setting.SettingDecoration
import app.smallthings.email.core.ui.setting.SettingValue
import app.smallthings.email.core.ui.setting.SettingViewProvider
import app.smallthings.email.core.ui.setting.Settings
import app.smallthings.email.core.ui.theme.api.NativeToolbarBackAction
import app.smallthings.email.core.ui.theme.api.nativeExpandMoreIcon
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeCenteredTopBarLayout
import smallthingz.ui.components.NativeToolbarBackground
import smallthingz.ui.components.NativeChip
import smallthingz.ui.components.NativeChoiceStyle
import smallthingz.ui.components.NativeChoiceSemantics
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeDropdownColors
import smallthingz.ui.components.NativeDropdownContent
import smallthingz.ui.components.NativeDropdownIcon
import smallthingz.ui.components.NativePopupMenu
import smallthingz.ui.components.NativeMenuChoices
import smallthingz.ui.components.NativeMenuColors
import smallthingz.ui.components.NativeMenuIcons
import smallthingz.ui.scroll.NativeVerticalScrollState
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.text.NativeTypographyRole
import app.smallthings.email.core.ui.setting.component.settingDp
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeActionSheetIcon
import smallthingz.ui.text.view.NativeActionDescriptionView
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeText
import smallthingz.ui.controls.ControlPalette

/** Renders the shared setting models with retained Android Views. */
class DialogSettingViewProvider : SettingViewProvider {
    override fun createView(
        context: Context,
        title: String,
        settings: Settings,
        onSettingValueChange: (SettingValue<*>) -> Unit,
        onBack: () -> Unit,
        subtitle: String?,
        actions: List<View>,
    ): View = NativeSettingScreen(context, title, subtitle, settings, actions, onSettingValueChange, onBack, this)

    override fun bindView(
        existingView: View?,
        context: Context,
        title: String,
        settings: Settings,
        onSettingValueChange: (SettingValue<*>) -> Unit,
        onBack: () -> Unit,
        subtitle: String?,
        actions: List<View>,
    ): View {
        val screen = existingView as? NativeSettingScreen
        return if (screen != null && screen.context === context && screen.owner === this && !screen.retired) {
            screen.bind(title, subtitle, settings, actions, onSettingValueChange, onBack)
            screen
        } else createView(context, title, settings, onSettingValueChange, onBack, subtitle, actions)
    }
}

private class NativeSettingScreen(
    context: Context,
    title: String,
    subtitle: String?,
    private var settings: Settings,
    actions: List<View>,
    private var onChange: (SettingValue<*>) -> Unit,
    private var onBack: () -> Unit,
    val owner: DialogSettingViewProvider,
) : LinearLayout(context) {
    private var ui = context.reverbUiEnvironment()
    private val labelPresentations = java.util.WeakHashMap<ParagraphView, Pair<NativeTypographyRole, Boolean>>()
    private val palette get() = ui.colors.settingsControls
    private val backdrop = ui.appearance.backdrops.attachPage(this, ui.colors)
    private val backButton = NativeToolbarBackAction(context, ui, context.getString(R.string.core_ui_setting_dialog_navigate_back))
    private var activeDialog: NativeActionSheet? = null
    private var disposeEditor: (() -> Unit)? = null
    private var bindEditorPalette: (() -> Unit)? = null
    var retired = false
        private set
    private var activeSettingId: String? = null
    private var draftValue: String? = null
    private val titleView = label("", 22f).apply { isAccessibilityHeading = true }
    private val subtitleView = label("", 14f, muted = true)
    private val heading = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(titleView)
        addView(subtitleView)
    }
    private val actionRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val toolbar = NativeCenteredTopBarLayout(context, ui.textDensity.density, backButton, heading, actionRow)
    private val toolbarBackground = NativeToolbarBackground(toolbar, ui.appearance.toolbars,
        ui.appearance.toolbars.backgroundColor(ui.colors))
    private val items = LinearLayout(context).apply { orientation = VERTICAL }
    private class BoundContent(val view: View, val bind: (Setting) -> Unit)
    private class BoundRow(val kind: Class<*>, val container: FrameLayout, val content: BoundContent)
    private val rows = linkedMapOf<String, BoundRow>()
    private val groups = linkedMapOf<String, NativeGroupLayout>()

    init {
        id = R.id.core_ui_setting_dialog_screen
        orientation = VERTICAL
        addView(toolbar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val responsive = object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
                val contentWidth = when {
                    availableWidth >= context.settingDp(840) -> context.settingDp(840)
                    availableWidth >= context.settingDp(600) -> context.settingDp(600)
                    else -> availableWidth
                }
                super.onMeasure(MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply { addView(items, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
        val centering = FrameLayout(context).apply {
            addView(responsive, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
        addView(ScrollView(context).apply {
            id = R.id.core_ui_setting_dialog_scroll
            isFillViewport = true
            addView(centering)
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        bind(title, subtitle, settings, actions, onChange, onBack)
    }

    fun bind(
        title: String,
        subtitle: String?,
        settings: Settings,
        actions: List<View>,
        onChange: (SettingValue<*>) -> Unit,
        onBack: () -> Unit,
    ) {
        val editingId = activeSettingId
        if (editingId != null) {
            val previous = this.settings.find { it.id == editingId }
            val next = settings.find { it.id == editingId }
            if (next == null || previous?.javaClass != next.javaClass) {
                disposeEditor?.invoke()
                disposeEditor = null
                bindEditorPalette = null
                activeDialog?.dismiss()
                activeDialog = null
                activeSettingId = null
                draftValue = null
            }
        }
        this.settings = settings
        this.onChange = onChange
        this.onBack = onBack
        ui = context.reverbUiEnvironment()
        ui.appearance.backdrops.bindPage(backdrop, ui.colors)
        toolbarBackground.bind(ui.appearance.toolbars, ui.appearance.toolbars.backgroundColor(ui.colors))
        toolbar.bindStyle(ui.textDensity.density, ui.appearance.toolbars)
        backButton.bind(ui, onBack = onBack)
        activeDialog?.updateStyle(ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors))
        bindEditorPalette?.invoke()
        titleView.applyPalette(ui.colors.pageControls)
        subtitleView.applyPalette(ui.colors.pageControls)
        if (titleView.text.toString() != title) titleView.text = title
        if (subtitleView.text.toString() != subtitle.orEmpty()) subtitleView.text = subtitle.orEmpty()
        subtitleView.visibility = if (subtitle == null) GONE else VISIBLE
        if (actionRow.childCount != actions.size || actions.indices.any { actionRow.getChildAt(it) !== actions[it] }) {
            actionRow.removeAllViews()
            actions.forEach {
                (it.parent as? ViewGroup)?.removeView(it)
                actionRow.addView(it)
            }
        }
        val remaining = settings.map { it.id }.toSet()
        rows.keys.filter { it !in remaining }.forEach { key ->
            rows.remove(key)?.let {
                retireContent(it.content.view)
                (it.container.parent as? ViewGroup)?.removeView(it.container)
            }
        }
        val placements = mutableListOf<View>()
        val customPlacements = mutableSetOf<View>()
        val groupedRows = linkedMapOf<String, MutableList<FrameLayout>>()
        var groupKey: String? = null
        settings.forEach { setting ->
            var row = rows[setting.id]
            if (row == null || row.kind != setting.javaClass) {
                row?.let {
                    retireContent(it.content.view)
                    (it.container.parent as? ViewGroup)?.removeView(it.container)
                }
                val content = createContent(setting)
                val container = FrameLayout(context).apply {
                    addView(content.view, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                }
                row = BoundRow(setting.javaClass, container, content)
                rows[setting.id] = row
            }
            val container = row.container
            row.content.bind(setting)
            if (setting is SettingValue<*>) {
                val key = groupKey ?: setting.id.also { groupKey = it }
                val members = groupedRows.getOrPut(key) {
                    val group = groups.getOrPut(key) { ui.appearance.groupSurfaces.settingsGroup.create(context) }
                    placements.add(group)
                    mutableListOf()
                }
                members.add(container)
            } else {
                groupKey = null
                placements.add(container)
                if (setting is SettingDecoration.Custom) customPlacements.add(container)
            }
        }
        groupedRows.forEach { (key, members) ->
            val group = groups.getValue(key)
            ui.appearance.groupSurfaces.settingsGroup.bind(group, ui.colors)
            members.forEachIndexed { index, child ->
                val params = NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    dividerTop = index > 0
                }
                if (child.parent !== group.pointerContent || group.pointerContent.indexOfChild(child) != index) {
                    (child.parent as? ViewGroup)?.removeView(child)
                    group.addRow(index, child, params)
                } else child.layoutParams = params
            }
            (group.pointerContent.childCount - 1 downTo 0).forEach { index ->
                val child = group.pointerContent.getChildAt(index)
                if (child !in members) group.removeRow(child)
            }
        }
        groups.keys.filter { it !in groupedRows }.forEach { key ->
            groups.remove(key)?.let(items::removeView)
        }
        (items.childCount - 1 downTo 0).forEach { index ->
            val child = items.getChildAt(index)
            if (child !in placements) items.removeView(child)
        }
        placements.forEachIndexed { index, child ->
            val inset = child is NativeGroupLayout || child in customPlacements
            val side = if (inset) {
                (ui.appearance.settingsSelectors.retentionSection.sideInsetDp * ui.textDensity.density).toInt()
            } else 0
            val gap = if (inset) context.settingDp(4) else 0
            val params = (child.layoutParams as? LayoutParams) ?: LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
            )
            val insetsChanged = params.marginStart != side || params.marginEnd != side ||
                params.topMargin != gap || params.bottomMargin != gap
            params.marginStart = side
            params.marginEnd = side
            params.topMargin = gap
            params.bottomMargin = gap
            if (items.indexOfChild(child) != index) {
                (child.parent as? ViewGroup)?.removeView(child)
                items.addView(child, index, params)
            } else if (insetsChanged) child.layoutParams = params
        }
    }

    override fun onSaveInstanceState(): Parcelable = Bundle().apply {
        putParcelable("parent", super.onSaveInstanceState())
        putString("setting", activeSettingId)
        putString("draft", draftValue)
    }

    @Suppress("DEPRECATION")
    override fun onRestoreInstanceState(state: Parcelable?) {
        if (state !is Bundle) {
            super.onRestoreInstanceState(state)
            return
        }
        super.onRestoreInstanceState(state.getParcelable("parent"))
        activeSettingId = state.getString("setting")
        draftValue = state.getString("draft")
        val expectedId = activeSettingId
        val expectedType = settings.find { it.id == expectedId }?.javaClass
        if (expectedId != null && expectedType != null) post {
            if (!isAttachedToWindow || retired || activeSettingId != expectedId || activeDialog != null) return@post
            val current = settings.find { it.id == expectedId && it.javaClass == expectedType } ?: return@post
            when (current) {
                is SettingValue.Text -> showText(current)
                is SettingValue.Select -> showSelect(current)
                is SettingValue.Color -> showColor(current)
                else -> Unit
            }
        }
    }

    private fun commit(setting: SettingValue<*>) {
        activeSettingId = null
        draftValue = null
        val current = settings.find { it.id == setting.id }
        val updated = when {
            current is SettingValue.Text && setting is SettingValue.Text -> current.copy(value = setting.value)
            current is SettingValue.Select && setting is SettingValue.Select ->
                current.copy(value = current.options.find { it.id == setting.value.id } ?: return)
            current is SettingValue.Color && setting is SettingValue.Color ->
                if (setting.value in current.colors) current.copy(value = setting.value) else return
            else -> return
        }
        onChange(updated)
    }

    override fun onDetachedFromWindow() {
        retired = true
        backButton.cancelInput()
        rows.values.forEach { retireContent(it.content.view) }
        disposeEditor?.invoke()
        disposeEditor = null
        bindEditorPalette = null
        activeDialog?.dismiss()
        activeDialog = null
        super.onDetachedFromWindow()
    }

    private fun retireContent(view: View) {
        when (view) {
            // An owning custom root retires its descendants itself; do not double-close them.
            is AutoCloseable -> view.close()
            is ViewGroup -> (0 until view.childCount).forEach { retireContent(view.getChildAt(it)) }
        }
    }

    private var ParagraphView.text: CharSequence
        get() = getText()
        set(value) { setText(value.toString()) }

    private fun ParagraphView.applyPalette(palette: ControlPalette) {
        val (role, muted) = checkNotNull(labelPresentations[this])
        setTypography(ui.appearance.typography[role], ui.textDensity, ui.fontResolver)
        animateTextColor(if (muted) palette.muted else palette.content)
    }

    private fun label(text: CharSequence, size: Float = 16f, muted: Boolean = false, weight: Int = 400): ParagraphView {
        val role = when {
            size >= 24f -> NativeTypographyRole.HEADLINE_SMALL
            size >= 22f -> NativeTypographyRole.TITLE_LARGE
            weight >= 500 -> NativeTypographyRole.TITLE_MEDIUM
            size < 16f -> NativeTypographyRole.BODY_MEDIUM
            else -> NativeTypographyRole.BODY_LARGE
        }
        return ParagraphView(context, ui.appearance.typography[role], ui.textDensity, ui.fontResolver,
            if (muted) palette.muted else palette.content).also {
            labelPresentations[it] = role to muted
            it.setText(text.toString())
        }
    }

    private fun row(title: String, detail: String? = null, icon: Drawable? = null, action: (() -> Unit)? = null): NativeSettingsRow =
        NativeSettingsRow(context, palette).apply { bind(title = title, detail = detail, icon = icon, onClick = action) }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Setting> binding(initial: T, view: View, bind: (T) -> Unit): BoundContent =
        BoundContent(view) { bind(it as T) }.also { it.bind(initial) }

    private fun createContent(setting: Setting): BoundContent = when (setting) {
        is SettingDecoration.Custom -> {
            val container = FrameLayout(context)
            container.addView(setting.customUi(context), FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            var first = true
            BoundContent(container) { value ->
                val current = value as SettingDecoration.Custom
                if (first) {
                    first = false
                } else if (current.bindUi?.invoke(container.getChildAt(0), context) != true) {
                    container.getChildAt(0)?.let(::retireContent)
                    container.removeAllViews()
                    container.addView(current.customUi(context), FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                }
            }
        }
        is SettingDecoration.SectionHeader -> {
            val view = label("", 14f, weight = 500).apply {
                setPaddingRelative(context.settingDp(16), context.settingDp(24), context.settingDp(16), context.settingDp(8))
            }
            binding(setting, view) {
                view.applyPalette(palette)
                view.text = it.title()
                view.setTextColor(it.color() ?: palette.accent)
            }
        }
        is SettingDecoration.SectionDivider -> {
            // The marker separates recipe groups; the groups own their perimeter and row dividers.
            binding(setting, View(context)) {}
        }
        is SettingValue.Text -> {
            var current = setting
            val view = row("")
            binding(setting, view) {
                current = it
                view.applyPalette(palette)
                view.bind(title = current.title(), detail = current.value, icon = current.icon(),
                    onClick = { showText(current) })
                view.isEnabled = current.enabled
                view.alpha = if (current.enabled) 1f else 0.4f
            }
        }
        is SettingValue.ActionText -> {
            var current = setting
            val view = row("")
            binding(setting, view) {
                current = it
                view.applyPalette(palette)
                view.bind(title = current.title(), detail = current.value.ifEmpty { current.description().orEmpty() },
                    icon = current.icon(), onClick = { current.onClick() })
            }
        }
        is SettingValue.Select -> {
            var current = setting
            val view = row("")
            val arrow = ImageView(context).apply {
                setImageDrawable(context.nativeExpandMoreIcon())
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val iconSize = context.settingDp(24)
            view.setAccessory(arrow, FrameLayout.LayoutParams(iconSize, iconSize))
            binding(setting, view) {
                current = it
                view.applyPalette(palette)
                arrow.imageTintList = ColorStateList.valueOf(palette.muted)
                view.bind(
                    title = if (current.displayValueAsSecondaryText) current.title() else current.value.title(),
                    detail = if (current.displayValueAsSecondaryText) current.value.title() else current.description(),
                    icon = current.icon(), onClick = { showSelect(current) },
                )
            }
        }
        is SettingValue.Color -> {
            val initial = setting
            var current: SettingValue.Color = initial
            val view = row("")
            // The row owns the action and accessible label; the swatch is passive content.
            val swatch = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(initial.value) }
            val preview = ImageView(context).apply {
                setImageDrawable(swatch)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            view.setAccessory(preview, FrameLayout.LayoutParams(context.settingDp(24), context.settingDp(24)))
            binding(setting, view) {
                current = it
                view.applyPalette(palette)
                view.bind(title = current.title(), detail = current.description(), icon = current.icon(),
                    onClick = { showColor(current) })
                swatch.setColor(current.value)
            }
        }
        is SettingValue.Switch -> switchContent(setting)
        is SettingValue.IconList -> iconContent(setting)
        is SettingValue.SegmentedButton<*> -> {
            var content = SegmentRow(setting)
            val container = FrameLayout(context).apply { addView(content) }
            binding(setting, container) {
                if (!content.bind(it)) {
                    container.removeView(content)
                    content = SegmentRow(it)
                    container.addView(content)
                }
            }
        }
    }

    private fun switchContent(initial: SettingValue.Switch): BoundContent {
        var current = initial
        val container = FrameLayout(context)
        var row: NativeToggleRow? = null
        var title: ParagraphView? = null
        var summary: ParagraphView? = null
        var hasSummary = false
        return binding(initial, container) {
            current = it
            val description = current.description()
            val nextHasSummary = description != null
            var restoreFocus = false
            var restoreAccessibilityFocus = false
            if (row == null || hasSummary != nextHasSummary) {
                row?.let { previous ->
                    restoreFocus = previous.hasFocus()
                    restoreAccessibilityFocus = previous.isAccessibilityFocused
                    retireContent(previous)
                    container.removeView(previous)
                }
                hasSummary = nextHasSummary
                val titleNode = label(current.title(), weight = 500)
                val summaryNode = description?.let { text -> label(text, 14f, muted = true) }
                title = titleNode
                summary = summaryNode
                val control = NativeMaterialSwitchView(context, ui.colors.switchPalette, current.value, current.enabled)
                row = NativeToggleRow(context, titleNode, summaryNode, control, onChanged = { checked ->
                    if (current.enabled) onChange(current.copy(value = checked))
                }).also { next ->
                    container.addView(next, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                }
            }
            checkNotNull(title).apply {
                text = current.title()
                applyPalette(palette)
            }
            summary?.apply {
                text = description.orEmpty()
                applyPalette(palette)
            }
            val bound = checkNotNull(row)
            bound.bindToggle(current.value, current.enabled, ui.textDensity.density,
                palette.content, ui.colors.switchPalette)
            if (current.enabled && restoreFocus) bound.requestFocus()
            if (current.enabled && restoreAccessibilityFocus) {
                bound.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
            }
        }
    }

    private fun iconContent(initial: SettingValue.IconList): BoundContent {
        var current = initial
        val choices = ChoiceFlow(context, 48, 8)
        val content = SettingGroup(choices, 8)
        val buttons = linkedMapOf<String, NativeChip>()
        return binding(initial, content) {
            current = it
            content.bind(current.title(), current.description())
            val ids = current.icons.map { option -> option.id }.toSet()
            buttons.keys.filter { key -> key !in ids }.forEach { key ->
                buttons.remove(key)?.let { button ->
                    button.close()
                    choices.removeView(button)
                }
            }
            current.icons.forEach { option ->
                val button = buttons.getOrPut(option.id) {
                    choiceChip().apply {
                        onActivationRequest = {
                            val latest = current.icons.find { it.id == option.id }
                            if (latest == null) false else {
                                onChange(current.copy(value = latest))
                                true
                            }
                        }
                    }
                }
                button.applyPalette(palette.copy(content = current.color))
                button.setIcons(option.icon())
                button.contentDescription = option.id
                button.bind("", option.id == current.value.id)
                if (button.parent == null) choices.addView(button)
            }
            // Reorder without detach so keyboard and accessibility focus remain on retained IDs.
            current.icons.forEach { option -> choices.bringChildToFront(buttons.getValue(option.id)) }
        }
    }

    private fun choiceChip(): NativeChip = NativeChip(context, palette,
        NativeChoiceStyle(iconSizeDp = 24f, iconGapDp = 0f,
            normalIconRole = NativeTextRole.CONTENT, selectedIconRole = NativeTextRole.CONTENT),
        NativeChoiceSemantics.RADIO)

    private inner class SettingGroup(child: View, spacing: Int) : LinearLayout(context) {
        private val titleView = label("", weight = 500)
        private val descriptionView = label("", 14f, muted = true)
        init {
            orientation = VERTICAL
            setPaddingRelative(context.settingDp(16), context.settingDp(12), context.settingDp(16), context.settingDp(12))
            addView(titleView)
            addView(descriptionView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.settingDp(4)
            })
            addView(child, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.settingDp(spacing)
            })
        }
        fun bind(title: String, description: String?) {
            titleView.applyPalette(palette)
            descriptionView.applyPalette(palette)
            titleView.text = title
            descriptionView.text = description.orEmpty()
            descriptionView.visibility = if (description == null) GONE else VISIBLE
        }
    }

    private inner class SegmentRow(initial: SettingValue.SegmentedButton<*>) : NativeSettingsRow(context, palette) {
        @Suppress("UNCHECKED_CAST")
        private var current = initial as SettingValue.SegmentedButton<Any?>
        private val segments = NativeSettingSegments(context, current.options, current.value.id, palette) { option ->
            onChange(current.copy(value = option))
        }

        init {
            setAccessory(segments)
            bind(initial)
        }

        @Suppress("UNCHECKED_CAST")
        fun bind(setting: SettingValue.SegmentedButton<*>): Boolean {
            current = setting as SettingValue.SegmentedButton<Any?>
            applyPalette(palette)
            bind(title = current.title(), detail = current.description())
            segments.bindOptions(current.options, current.value.id) { option ->
                onChange(current.copy(value = option))
            }
            return true
        }
    }

    private fun showText(setting: SettingValue.Text) {
        fun currentSetting(): SettingValue.Text = settings.find { it.id == setting.id } as? SettingValue.Text ?: setting
        val initialValue = if (activeSettingId == setting.id) draftValue ?: setting.value else setting.value
        activeSettingId = setting.id
        draftValue = initialValue
        val field = ui.appearance.joinedFields.createField(context, ui.colors, setting.title())
        field.setSupportingText(setting.description())
        val fields = ui.appearance.joinedFields.createGroup(context, ui.colors, field)
        val input = field.editor.apply {
            setText(initialValue)
            setSelection(text.length)
            isSingleLine = false
        }
        var transforming = false
        var accept: ((Boolean) -> Unit)? = null
        val validation = Runnable {
            if (activeSettingId != setting.id) return@Runnable
            val failure = currentSetting().validate(input.text.toString())
            field.setError(failure)
            accept?.invoke(failure == null)
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(value: Editable?) {
                if (transforming) return
                val raw = value.toString()
                val transformed = currentSetting().transform(raw)
                if (raw != transformed) {
                    transforming = true
                    val selection = input.selectionStart.coerceIn(0, transformed.length)
                    input.setText(transformed)
                    input.setSelection(selection)
                    transforming = false
                }
                draftValue = transformed
                input.removeCallbacks(validation)
                input.postDelayed(validation, 300)
            }
        })
        accept = showEditor(setting.title(), null, fields.view, {
            val current = currentSetting()
            val transformed = current.transform(input.text.toString())
            val failure = current.validate(transformed)
            field.setError(failure)
            if (failure == null) {
                commit(current.copy(value = transformed))
                true
            } else false
        }, onDispose = { input.removeCallbacks(validation) },
            onPalette = { fields.bindPalette(ui.colors) })
        input.post(validation)
        input.post {
            if (!input.isAttachedToWindow || activeSettingId != setting.id) return@post
            input.requestFocus()
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun showSelect(setting: SettingValue.Select) {
        fun current() = settings.find { it.id == setting.id } as? SettingValue.Select ?: setting
        var selection = setting.options.find { activeSettingId == setting.id && it.id == draftValue }?.id ?: setting.value.id
        activeSettingId = setting.id
        draftValue = selection
        var popup: NativePopupMenu<Unit>? = null
        var expanded = false
        var acceptState: ((Boolean) -> Unit)? = null
        fun colors() = NativeMenuColors(ui.colors.raised, ui.colors.surfaceContainerHigh,
            ui.colors.ink, ui.colors.muted, ui.colors.primary)
        val title = ParagraphView(context, ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
            ui.textDensity, ui.fontResolver, palette.muted)
        val selected = ParagraphView(context, ui.appearance.typography[NativeTypographyRole.BODY_LARGE],
            ui.textDensity, ui.fontResolver, palette.content)
        val arrow = ImageView(context).apply {
            setImageDrawable(context.nativeExpandMoreIcon())
            contentDescription = setting.title()
        }
        val icons = object : NativeMenuIcons<Unit> {
            override val check = Unit
            override fun create(context: Context, icon: Unit, color: Int): View =
                NativeText(context, palette).apply { text = "\u2713"; gravity = Gravity.CENTER; setTextColor(color) }
            override fun bind(view: View, icon: Unit, color: Int) { (view as NativeText).setTextColor(color) }
        }
        lateinit var dropdown: NativeDropdown<String>
        lateinit var bind: () -> Unit
        fun closePopup() {
            expanded = false
            popup?.expanded(false)
            bind()
        }
        dropdown = NativeDropdown(context, title, selected,
            NativeDropdownIcon(arrow) { arrow.imageTintList = ColorStateList.valueOf(it) },
            NativeDropdownColors(ui.colors.field, ui.colors.raised, palette.muted, palette.content, ui.colors.border),
            inputRoot = { null }, onBinding = { _, _ -> },
            open = { anchor, _ ->
                if (popup == null) {
                    val runtime = activeDialog?.contentContext?.runtime
                    if (runtime != null) {
                        lateinit var opened: NativePopupMenu<Unit>
                        opened = NativePopupMenu(anchor, ui.textDensity,
                            ui.appearance.typography[NativeTypographyRole.BODY_LARGE], ui.fontResolver,
                            colors(), NativeVerticalScrollState(), runtime.frames, runtime.scope, icons,
                            ui.appearance.modals.anchoredPanel,
                            onDismissRequest = ::closePopup,
                            onTerminal = {
                                if (popup === opened) {
                                    popup = null
                                    expanded = false
                                }
                                opened.close()
                                bind()
                            })
                        popup = opened
                        expanded = true
                        bind()
                        opened.show()
                    }
                }
            })
        bind = {
            val latest = current()
            val options = latest.options.map { it.id }
            acceptState?.invoke(selection in options)
            val label: (String) -> String = { id -> latest.options.find { it.id == id }?.title().orEmpty() }
            dropdown.bindTypography(ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
                ui.appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver)
            dropdown.bind(NativeDropdownContent(latest.title(), selection, options, label), expanded,
                NativeDropdownColors(ui.colors.field, ui.colors.raised, palette.muted, palette.content, ui.colors.border))
            popup?.bindChoices(NativeMenuChoices(selection, options, label), colors()) { id ->
                selection = id
                draftValue = id
                closePopup()
            }
        }
        bind()
        acceptState = showEditor(setting.title(), setting.description(), dropdown, {
            val latest = current()
            val value = latest.options.find { it.id == selection }
            if (value == null) false else {
                commit(latest.copy(value = value))
                true
            }
        }, onDispose = {
            val opened = popup
            popup = null
            opened?.close()
            dropdown.close()
        }, onPalette = bind)
        bind()
    }

    private fun showColor(setting: SettingValue.Color) {
        fun current() = settings.find { it.id == setting.id } as? SettingValue.Color ?: setting
        var selection = if (activeSettingId == setting.id) draftValue?.toIntOrNull() ?: setting.value else setting.value
        activeSettingId = setting.id
        draftValue = selection.toString()
        val choices = ChoiceFlow(context, 48, 8)
        val chips = linkedMapOf<Int, NativeChip>()
        var acceptState: ((Boolean) -> Unit)? = null
        fun bindChoices() {
            val options = current().colors
            chips.keys.filter { it !in options }.forEach { color ->
                chips.remove(color)?.let { chip ->
                    chip.close()
                    choices.removeView(chip)
                }
            }
            options.forEach { color ->
                val chip = chips.getOrPut(color) {
                    colorChip(color, color == selection) {
                        if (color in current().colors) {
                            selection = color
                            draftValue = color.toString()
                            bindChoices()
                        }
                    }
                }
                bindColorChip(chip, color, color == selection)
                if (chip.parent == null) choices.addView(chip)
            }
            options.forEach { color -> choices.bringChildToFront(chips.getValue(color)) }
            acceptState?.invoke(selection in options)
        }
        bindChoices()
        acceptState = showEditor(setting.title(), setting.description(), choices, {
            val latest = current()
            if (selection !in latest.colors) false else {
                commit(latest.copy(value = selection))
                true
            }
        }, onDispose = { chips.values.forEach(NativeChip::close) }, onPalette = ::bindChoices)
        bindChoices()
    }

    private fun colorChip(color: Int, checked: Boolean, action: () -> Unit): NativeChip = choiceChip().apply {
        // NativeChip applies the actual ARGB tint once; an opaque mask avoids multiplying alpha.
        setIcons(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(android.graphics.Color.WHITE) })
        onActivationRequest = { action(); true }
        bindColorChip(this, color, checked)
    }

    private fun bindColorChip(chip: NativeChip, color: Int, checked: Boolean) {
        chip.contentDescription = String.format("#%08X", color)
        chip.applyPalette(palette.copy(content = color))
        chip.bind("", checked)
    }

    private fun showEditor(
        title: String,
        description: String?,
        editor: View,
        onAccept: () -> Boolean,
        onDispose: () -> Unit = {},
        onPalette: () -> Unit = {},
    ): (Boolean) -> Unit {
        disposeEditor?.invoke()
        disposeEditor = null
        activeDialog?.dismiss()
        activeDialog = null
        val closeDescription = context.getString(R.string.core_ui_setting_dialog_button_cancel)
        val glyphImage = ImageView(context).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
        }
        val glyphDescription = NativeActionDescriptionView(context, closeDescription)
        val glyph = FrameLayout(context).apply {
            addView(glyphImage, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(glyphDescription, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
        lateinit var dialog: NativeActionSheet
        fun dismiss() {
            if (activeDialog !== dialog) return
            activeDialog = null
            activeSettingId = null
            draftValue = null
            bindEditorPalette = null
            val dispose = disposeEditor
            disposeEditor = null
            dispose?.invoke()
            dialog.dismiss()
        }
        dialog = NativeActionSheet(this,
            ui.appearance.modals.actionSheetStyle(ui.textDensity, ui.fontResolver, ui.colors),
            title, ::dismiss,
            NativeActionSheetIcon(glyph,
                { cursor, node -> glyphDescription.bindAccessibility(cursor) { node(glyph) } },
                { color -> glyphImage.imageTintList = ColorStateList.valueOf(color) }),
        )
        val descriptionView = description?.let { label(it, 14f, muted = true) }
        val body = EditorInteropFrame(context).apply {
            val column = LinearLayout(context).apply {
                orientation = VERTICAL
                descriptionView?.let(::addView)
                addView(editor, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            addView(column, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        var enabled = true
        val acceptLabel = context.getString(R.string.core_ui_setting_dialog_button_accept)
        val accept = NativeMaterialButtonView(context, ui.appearance.buttons.filled,
            ui.textDensity, ui.fontResolver, onClick = { if (onAccept()) dismiss() })
        val cancel = NativeMaterialButtonView(context, ui.appearance.buttons.neutralText,
            ui.textDensity, ui.fontResolver, onClick = ::dismiss)
        val actions = EditorInteropFrame(context).apply {
            addView(LinearLayout(context).apply {
                gravity = Gravity.END
                addView(NativeButtonTouchTarget(cancel))
                addView(NativeButtonTouchTarget(accept))
            }, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        fun bindPaint() {
            descriptionView?.applyPalette(palette)
            accept.bindTypography(ui.textDensity, ui.fontResolver)
            cancel.bindTypography(ui.textDensity, ui.fontResolver)
            accept.bind(acceptLabel, enabled, ui.colors.buttonPalette)
            cancel.bind(closeDescription, true, ui.colors.buttonPalette)
            onPalette()
        }
        val bodyInput = NativeAndroidInteropNode(body, body.nativeInteropRequests)
        val actionInput = NativeAndroidInteropNode(actions, actions.nativeInteropRequests)
        val content = dialog.contentContext
        dialog.setContent(body, actions, listOf(
            content.hit(body, listOf(bodyInput), minimumTouchTarget = Size.Zero),
            content.hit(actions, listOf(actionInput), minimumTouchTarget = Size.Zero),
        ), scrollable = true)
        disposeEditor = {
            onDispose()
            bodyInput.close()
            actionInput.close()
            accept.close()
            cancel.close()
        }
        bindEditorPalette = ::bindPaint
        activeDialog = dialog
        bindPaint()
        dialog.show()
        return { next ->
            enabled = next
            accept.bind(acceptLabel, enabled, ui.colors.buttonPalette)
        }
    }

}

/** Intrinsic-height wrapping grid, avoiding nested scroll containers for option palettes. */
private class ChoiceFlow(context: Context, private val cellDp: Int, private val gapDp: Int) : ViewGroup(context) {
    private val cell get() = context.settingDp(cellDp)
    private val gap get() = context.settingDp(gapDp)
    private var columns = 1
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        columns = ((width + gap) / (cell + gap)).coerceAtLeast(1)
        for (index in 0 until childCount) getChildAt(index).measure(
            MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY),
        )
        val rows = (childCount + columns - 1) / columns
        val height = if (rows == 0) 0 else rows * cell + (rows - 1) * gap
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(height, heightMeasureSpec))
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (index in 0 until childCount) {
            val logical = (index % columns) * (cell + gap)
            val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - logical - cell else logical
            val y = (index / columns) * (cell + gap)
            getChildAt(index).layout(x, y, x + cell, y + cell)
        }
    }
}

/** Participates in the sheet's shared phase dispatch while preserving Android editor behavior. */
private class EditorInteropFrame(context: Context) : FrameLayout(context), NativeAndroidInteropHost {
    override val nativeInteropRequests = NativeAndroidInteropRequests()
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        nativeInteropRequests.request(disallowIntercept)
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }
}
