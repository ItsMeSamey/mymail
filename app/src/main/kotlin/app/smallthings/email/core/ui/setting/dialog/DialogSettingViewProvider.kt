package app.smallthings.email.core.ui.setting.dialog


import app.smallthings.email.android.R

import android.content.Context
import android.widget.EditText
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.RadioButton
import android.view.WindowManager
import org.smallthingz.ui.ToolbarIconAction
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.core.ui.dialog.NativeSheetEdge
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeErrorColor
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.settingsGroupBackground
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
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import org.smallthingz.ui.SettingsToggleRow
import app.smallthings.email.core.ui.theme.api.ReverbChoiceContent
import app.smallthings.email.core.ui.setting.component.settingDp
import org.smallthingz.ui.SettingsSwitchMark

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
    private val radioSemantics = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = RadioButton::class.java.name
            info.isCheckable = true
            info.isChecked = host.isSelected
        }
    }

    private val light = AppCompatR.attr.isLightTheme
    private var palette = context.nativeReaderPalette()
    private val backButton = NativeToolbarBackAction(context, context.getString(R.string.core_ui_setting_dialog_navigate_back))
    private var activeDialog: PortableDialogWindow? = null
    private val dropdowns = ReverbDropdownOwner(this) { !retired && activeDialog == null }
    private var disposeEditor: (() -> Unit)? = null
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
    private val toolbar = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(backButton, LayoutParams(context.settingDp(48), context.settingDp(48)))
        addView(heading, LayoutParams(0, -2, 1f))
        addView(actionRow)
    }
    private val items = LinearLayout(context).apply { orientation = VERTICAL }
    private class BoundContent(val view: View, val bind: (Setting) -> Unit)
    private class BoundRow(val kind: Class<*>, val container: FrameLayout, val content: BoundContent)
    private val rows = linkedMapOf<String, BoundRow>()
    private val groups = linkedMapOf<String, LinearLayout>()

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
                activeDialog?.let { it.dialog.dismiss(); it.close() }
                activeDialog = null
                activeSettingId = null
                draftValue = null
            }
        }
        this.settings = settings
        this.onChange = onChange
        this.onBack = onBack
        palette = context.nativeReaderPalette()
        background = context.nativePageBackground()
        dropdowns.bindTheme()
        backButton.bind(onBack = onBack)
        activeDialog?.rebindEnvironment()
        if (titleView.text.toString() != title) titleView.setLabel(title)
        if (subtitleView.text.toString() != subtitle.orEmpty()) subtitleView.setLabel(subtitle.orEmpty())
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
                    val group = groups.getOrPut(key) { LinearLayout(context).apply { orientation = VERTICAL; clipToOutline = true } }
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
            group.background = settingsGroupBackground(context, light)
            members.forEachIndexed { index, child ->
                (child.getChildAt(0) as? SettingsActionRow)?.setEdges(index == 0, index == members.lastIndex)
                if (child.parent !== group || group.indexOfChild(child) != index) {
                    (child.parent as? ViewGroup)?.removeView(child)
                    group.addView(child, index, LayoutParams(-1, -2))
                }
            }
            for (index in group.childCount - 1 downTo 0) {
                if (group.getChildAt(index) !in members) group.removeViewAt(index)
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
            val inset = child in groups.values || child in customPlacements
            val side = if (inset) {
                context.settingDp(16)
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
        // Old versions saved a pending Select sheet. Its draft was never committed.
        if (settings.find { it.id == activeSettingId } is SettingValue.Select) {
            activeSettingId = null
            draftValue = null
        }
        val expectedId = activeSettingId
        val expectedType = settings.find { it.id == expectedId }?.javaClass
        if (expectedId != null && expectedType != null) post {
            if (!isAttachedToWindow || retired || activeSettingId != expectedId || activeDialog != null) return@post
            val current = settings.find { it.id == expectedId && it.javaClass == expectedType } ?: return@post
            when (current) {
                is SettingValue.Text -> showText(current)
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
        dropdowns.close()
        rows.values.forEach { retireContent(it.content.view) }
        disposeEditor?.invoke()
        disposeEditor = null
        activeDialog?.let { it.dialog.dismiss(); it.close() }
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

    private fun label(text: CharSequence, size: Float = 16f, muted: Boolean = false, weight: Int = 400): NativeSettingsLabel =
        NativeSettingsLabel(context, if (muted) NativeSettingsLabel.Role.ACTION_DETAIL else NativeSettingsLabel.Role.ACTION_TITLE, light).apply {
            setLabel(text)
            if (size >= 22f) textSize = size
            if (weight >= 500) typeface = android.graphics.Typeface.create(typeface, 500, false)
        }

    private fun row() = SettingsActionRow(context, light)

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
                view.setLabel(it.title())
                view.setTextColor(it.color() ?: palette.primary)
            }
        }
        is SettingDecoration.SectionDivider -> {
            // The marker separates recipe groups; the groups own their perimeter and row dividers.
            binding(setting, View(context)) {}
        }
        is SettingValue.Text -> {
            var current = setting
            val view = row()
            binding(setting, view) {
                current = it
                view.bind(caption = current.title(), detail = current.value, icon = current.icon(),
                    onClick = { showText(current, view) })
                view.isEnabled = current.enabled
                view.alpha = if (current.enabled) 1f else 0.4f
            }
        }
        is SettingValue.ActionText -> {
            var current = setting
            val view = row()
            binding(setting, view) {
                current = it
                view.bind(caption = current.title(), detail = current.value.ifEmpty { current.description().orEmpty() },
                    icon = current.icon(), onClick = { current.onClick() })
            }
        }
        is SettingValue.Select -> selectContent(setting)
        is SettingValue.Color -> {
            val initial = setting
            var current: SettingValue.Color = initial
            val view = row()
            // The row owns the action and accessible label; the swatch is passive content.
            val swatch = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(initial.value) }
            val preview = ImageView(context).apply {
                setImageDrawable(swatch)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            view.setAccessory(preview, FrameLayout.LayoutParams(context.settingDp(24), context.settingDp(24)))
            binding(setting, view) {
                current = it
                view.bind(caption = current.title(), detail = current.description(), icon = current.icon(),
                    onClick = { showColor(current, view) })
                swatch.setColor(current.value)
            }
        }
        is SettingValue.Switch -> switchContent(setting)
        is SettingValue.IconList -> iconContent(setting)
        is SettingValue.SegmentedButton<*> -> {
            val content = SegmentRow()
            binding(setting, content, content::bind)
        }
    }

    private fun switchContent(initial: SettingValue.Switch): BoundContent {
        var current = initial
        val container = FrameLayout(context)
        var row: SettingsToggleRow? = null
        var title: NativeSettingsLabel? = null
        var summary: NativeSettingsLabel? = null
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
                val control = SettingsSwitchMark(context, current.value, current.enabled, darkTheme = context.nativeThemeIsDark())
                row = SettingsToggleRow(context, titleNode, summaryNode, control, onChanged = { checked ->
                    if (current.enabled) onChange(current.copy(value = checked))
                }).also { next ->
                    container.addView(next, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                }
            }
            checkNotNull(title).setLabel(current.title())
            summary?.setLabel(description.orEmpty())
            val bound = checkNotNull(row)
            bound.bindToggle(current.value, current.enabled, context.nativeThemeIsDark(), resources.displayMetrics.density)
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
        val buttons = linkedMapOf<String, ToolbarIconAction>()
        return binding(initial, content) {
            current = it
            content.bind(current.title(), current.description())
            val ids = current.icons.map { option -> option.id }.toSet()
            buttons.keys.filter { key -> key !in ids }.forEach { choices.removeView(buttons.remove(it)) }
            current.icons.forEach { option ->
                val button = buttons.getOrPut(option.id) {
                    ToolbarIconAction(context, null, option.id, light).also {
                        it.accessibilityDelegate = radioSemantics
                        choices.addView(it)
                    }
                }
                button.isSelected = option.id == current.value.id
                button.bindGlyph(option.icon(), 24f)
                button.bindInk(current.color)
                button.background = if (button.isSelected) GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(palette.outlineVariant)
                } else null
                button.bindAction(true) {
                    current.icons.find { it.id == option.id }?.let { latest -> onChange(current.copy(value = latest)) }
                }
                choices.bringChildToFront(button)
            }
        }
    }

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
            titleView.setLabel(title)
            descriptionView.setLabel(description.orEmpty())
            descriptionView.visibility = if (description == null) GONE else VISIBLE
        }
    }

    private inner class SegmentRow : LinearLayout(context) {
        private val heading = row()
        private val options = LinearLayout(context)
        private val buttons = linkedMapOf<String, MaterialActionButton>()
        init {
            orientation = VERTICAL
            addView(heading)
            addView(options)
        }

        @Suppress("UNCHECKED_CAST")
        fun bind(setting: SettingValue.SegmentedButton<*>) {
            val current = setting as SettingValue.SegmentedButton<Any?>
            heading.bind(current.title(), current.description(), null)
            val ids = current.options.map { it.id }
            buttons.keys.filter { it !in ids }.forEach { key ->
                buttons.remove(key)?.let { button -> button.close(); options.removeView(button) }
            }
            current.options.forEach { option ->
                val selected = option.id == current.value.id
                val role = if (selected) MaterialActionButton.Role.FILLED else MaterialActionButton.Role.TONAL
                var button = buttons[option.id]
                if (button == null || button.role != role) {
                    val hadFocus = button?.hasFocus() == true
                    val hadAccessibilityFocus = button?.isAccessibilityFocused == true
                    button?.let { it.close(); options.removeView(it) }
                    button = MaterialActionButton(context, role) {}
                    button.accessibilityDelegate = radioSemantics
                    buttons[option.id] = button
                    options.addView(button, LayoutParams(0, -2, 1f))
                    if (hadFocus) button.requestFocus()
                    if (hadAccessibilityFocus) button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
                }
                button.isSelected = selected
                button.bind(option.title(), true, context.nativeThemeIsDark()) { onChange(current.copy(value = option)) }
                options.bringChildToFront(button)
            }
        }
    }

    private fun showText(setting: SettingValue.Text, trigger: View? = null) {
        fun currentSetting(): SettingValue.Text = settings.find { it.id == setting.id } as? SettingValue.Text ?: setting
        val initialValue = if (activeSettingId == setting.id) draftValue ?: setting.value else setting.value
        activeSettingId = setting.id
        draftValue = initialValue
        val input = EditText(context).apply { id = View.generateViewId() }
        val field = MailFormEditor(context, setting.title(), input, android.R.style.TextAppearance_Material_Caption,
            android.R.style.TextAppearance_Material_Body1)
        field.setSupportingText(setting.description())
        input.apply {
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
        accept = showEditor(setting.title(), null, field, {
            val current = currentSetting()
            val transformed = current.transform(input.text.toString())
            val failure = current.validate(transformed)
            field.setError(failure)
            current.enabled && failure == null
        }, onAccept = {
            val latest = currentSetting()
            val value = latest.transform(input.text.toString())
            if (latest.enabled && latest.validate(value) == null) commit(latest.copy(value = value))
        }, onDispose = { input.removeCallbacks(validation) },
            onPalette = { field.bindPalette(context.nativeReaderPalette(), context.nativeErrorColor()) }, trigger = trigger)
        input.post(validation)
        input.post {
            if (!input.isAttachedToWindow || activeSettingId != setting.id) return@post
            input.requestFocus()
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun selectContent(initial: SettingValue.Select): BoundContent {
        fun content(setting: SettingValue.Select): ReverbChoiceContent<String> {
            val ids = setting.options.map { it.id }.distinct()
            return ReverbChoiceContent(setting.title(), setting.value.id, ids) { id ->
                setting.options.firstOrNull { it.id == id }?.title() ?: setting.value.title()
            }
        }
        val field = dropdowns.field(context, content(initial)) { id ->
            val current = settings.find { it.id == initial.id } as? SettingValue.Select
            val option = current?.options?.find { it.id == id }
            if (current != null && option != null && current.value.id != id) commit(current.copy(value = option))
        }
        val column = object : LinearLayout(context), AutoCloseable {
            override fun close() = field.close()
        }.apply { orientation = VERTICAL }
        val face = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val icon = ImageView(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        face.addView(icon, LayoutParams(context.settingDp(24), context.settingDp(24)).apply {
            marginStart = context.settingDp(16)
        })
        face.addView(field.view, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        column.addView(face)
        val readOnly = row()
        column.addView(readOnly)
        val detail = label("", 14f, muted = true).apply {
            setPaddingRelative(context.settingDp(16), 0, context.settingDp(16), context.settingDp(8))
        }
        column.addView(detail)
        return binding(initial, column) { current ->
            val next = content(current)
            field.bind(next)
            val editable = next.options.any { it != next.selected }
            face.visibility = if (editable) VISIBLE else GONE
            readOnly.visibility = if (editable) GONE else VISIBLE
            val drawable = current.icon()
            icon.setImageDrawable(drawable)
            icon.setColorFilter(palette.onSurfaceVariant)
            icon.visibility = if (drawable == null) GONE else VISIBLE
            readOnly.bind(current.title(), current.value.title(), drawable)
            val description = current.description()
            detail.setLabel(description.orEmpty())
            detail.visibility = if (description.isNullOrEmpty()) GONE else VISIBLE
        }
    }

    private fun showColor(setting: SettingValue.Color, trigger: View? = null) {
        fun current() = settings.find { it.id == setting.id } as? SettingValue.Color ?: setting
        var selection = if (activeSettingId == setting.id) draftValue?.toIntOrNull() ?: setting.value else setting.value
        activeSettingId = setting.id
        draftValue = selection.toString()
        val choices = LinearLayout(context).apply { orientation = VERTICAL }
        val rows = linkedMapOf<Int, SettingsActionRow>()
        var acceptState: ((Boolean) -> Unit)? = null
        fun bindChoices() {
            val colors = current().colors
            rows.keys.filter { it !in colors }.forEach { choices.removeView(rows.remove(it)) }
            colors.forEachIndexed { index, color ->
                val row = rows.getOrPut(color) { row().also { it.accessibilityDelegate = radioSemantics; choices.addView(it) } }
                val name = String.format("#%08X", color)
                val swatch = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
                row.isSelected = selection == color
                row.bind(name, null, swatch) {
                    if (activeDialog?.acceptsContentAction() == true && color in current().colors) {
                        selection = color
                        draftValue = color.toString()
                        bindChoices()
                    }
                }
                row.setEdges(index == 0, index == colors.lastIndex)
                choices.bringChildToFront(row)
            }
            acceptState?.invoke(selection in colors)
        }
        bindChoices()
        acceptState = showEditor(setting.title(), setting.description(), choices, {
            val latest = current()
            selection in latest.colors
        }, onAccept = {
            val latest = current()
            if (selection in latest.colors) commit(latest.copy(value = selection))
        }, onPalette = ::bindChoices, trigger = trigger)
        bindChoices()
    }

    private fun showEditor(
        title: String,
        description: String?,
        editor: View,
        validate: () -> Boolean,
        onAccept: () -> Unit,
        onDispose: () -> Unit = {},
        onPalette: () -> Unit = {},
        trigger: View? = null,
    ): (Boolean) -> Unit {
        disposeEditor?.invoke()
        disposeEditor = null
        activeDialog?.let { it.dialog.dismiss(); it.close() }
        activeDialog = null
        val activity = requireNotNull(context.findActivity())
        val lifecycle = (activity as LifecycleOwner).lifecycle
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            description?.let { addView(label(it, 14f, muted = true)) }
            addView(editor, LayoutParams(-1, -2))
        }
        lateinit var window: PortableDialogWindow
        val observer = LifecycleEventObserver { _, event ->
            window.setOwnerResumed(event.targetState.isAtLeast(Lifecycle.State.RESUMED))
        }
        window = PortableDialogWindow(context, activity.window, title, "",
            context.getString(R.string.core_ui_setting_dialog_button_cancel),
            context.getString(R.string.core_ui_setting_dialog_button_accept), light,
            edge = NativeSheetEdge.fromTrigger(trigger),
            takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = SheetContentSlots.withWindowActions(body, onPalette) {
                activeDialog === window && validate()
            },
        ) { decision ->
            if (activeDialog === window) {
                activeDialog = null
                activeSettingId = null
                draftValue = null
                disposeEditor?.invoke()
                disposeEditor = null
                if (decision == SheetDecision.PRIMARY) onAccept()
            }
        }
        window.useEditorBackPriority()
        activeDialog = window
        disposeEditor = {
            lifecycle.removeObserver(observer)
            onDispose()
        }
        lifecycle.addObserver(observer)
        window.setOwnerResumed(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            window.dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        window.dialog.show()
        return window::setPrimaryEnabled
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
