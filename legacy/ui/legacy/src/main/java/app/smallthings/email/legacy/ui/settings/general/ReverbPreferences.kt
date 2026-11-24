package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.preference.*
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import app.smallthings.email.core.ui.theme.api.nativeExpandMoreIcon
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.components.*
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.style.TextOverflow
import smallthingz.ui.text.view.ParagraphView

/** Preference continues to own persisted values, dependencies, validation and search identity. */
open class ReverbListPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle, defStyleRes: Int = 0,
) : ListPreference(context, attrs, defStyleAttr, defStyleRes) {
    internal var isChoiceSheetOpen: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyChanged()
            }
        }
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) { super.onBindViewHolder(holder); bindNative(holder, this) }
}

class ReverbDropdownPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle,
    defStyleRes: Int = 0,
) : ReverbListPreference(context, attrs, defStyleAttr, defStyleRes)

open class ReverbCheckBoxPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.checkBoxPreferenceStyle, defStyleRes: Int = 0,
) : CheckBoxPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) { super.onBindViewHolder(holder); bindNative(holder, this) }
}

class ReverbDependentCheckBoxPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.checkBoxPreferenceStyle,
    defStyleRes: Int = 0,
) : ReverbCheckBoxPreference(context, attrs, defStyleAttr, defStyleRes) {
    override fun onDependencyChanged(dependency: Preference, disableDependent: Boolean) {
        super.onDependencyChanged(dependency, disableDependent)
        isVisible = !disableDependent
    }
}

class ReverbSwitchPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.switchPreferenceCompatStyle, defStyleRes: Int = 0,
) : SwitchPreferenceCompat(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) { super.onBindViewHolder(holder); bindNative(holder, this) }
}

class ReverbMultiSelectPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle, defStyleRes: Int = 0,
) : MultiSelectListPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) { super.onBindViewHolder(holder); bindNative(holder, this) }
}

class ReverbActionPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.preferenceStyle, defStyleRes: Int = 0,
) : Preference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) { super.onBindViewHolder(holder); bindNative(holder, this) }
}

internal fun bindNative(holder: PreferenceViewHolder, preference: Preference, forceAction: Boolean = false) {
    holder.isDividerAllowedAbove = false
    holder.isDividerAllowedBelow = false
    holder.itemView.isClickable = false
    holder.itemView.isFocusable = false
    holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
    val content = (container.getChildAt(0) as? ReverbPreferenceContent) ?: ReverbPreferenceContent(container.context, holder.itemView).also {
        container.removeAllViews()
        container.addView(it, FrameLayout.LayoutParams(-1, -2))
    }
    content.bind(preference, forceAction)
}

internal fun bindNativePreferenceEdges(holder: PreferenceViewHolder, first: Boolean, last: Boolean) {
    val container = holder.findViewById(R.id.reverb_preference_content) as? FrameLayout ?: return
    (container.getChildAt(0) as? ReverbPanelContent)?.bindEdges(first, last)
}

private class ReverbPreferenceContent(
    context: Context,
    private val preferenceView: View,
) : FrameLayout(context), ReverbPanelContent {
    private var ui = context.reverbUiEnvironment()
    private var preference: Preference? = null
    private var currentKind: String? = null
    private var actionOnly = false
    private var edges = NativeGroupEdges(first = true, last = true)
    private var group: NativeGroupLayout? = null
    private var action: NativeSettingsRow? = null
    private var toggle: NativeToggleRow? = null
    private var title: ParagraphView? = null
    private var detail: ParagraphView? = null
    private var segments: NativeSegmentedControl? = null
    private var target: ReverbSegmentedTouchTarget? = null
    private var dropdown: NativeDropdown<String>? = null
    private var dropdownPopup: ReverbPreferenceDropdown? = null

    init { filterTouchesWhenObscured = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun bind(next: Preference, forceAction: Boolean = false) {
        if (preference !== next || !next.isEnabled) closeDropdown()
        preference = next
        actionOnly = forceAction
        val kind = when {
            forceAction -> "action"
            next is TwoStatePreference -> if (next.summary.isNullOrEmpty()) "toggle" else "toggle_detail"
            next is ReverbDropdownPreference -> "dropdown"
            // These contextual navigation choices need a full row rather than a compact accessory.
            next is ListPreference && (
                next.key == "post_remove_navigation" || next.key == "post_mark_as_unread_navigation"
            ) -> "dropdown"
            next is ListPreference && next.entryValues.size in 2..4 -> "segments"
            next is ListPreference && next.entryValues.size > 4 -> "dropdown"
            else -> "action"
        }
        if (currentKind != kind || group == null) { retire(); currentKind = kind; create(kind) }
        paint()
    }

    override fun bindEdges(first: Boolean, last: Boolean) {
        val next = NativeGroupEdges(first, last)
        if (edges != next) {
            edges = next
            bindPanel()
        }
    }

    private fun dispatchPreferenceClick() {
        if (preference?.isEnabled != true) return
        // AndroidX installed this listener during onBindViewHolder; it owns the complete guarded click pipeline.
        // The native control already emits click feedback, so do not call the parent's performClick().
        preferenceView.callOnClick()
    }

    private fun create(kind: String) {
        val container = ui.appearance.groupSurfaces.settingsGroup.create(context)
        group = container
        val control: View = when (kind) {
            "toggle", "toggle_detail" -> {
                val label = ParagraphView(context, ui.appearance.typography[NativeTypographyRole.BODY_LARGE],
                    ui.textDensity, ui.fontResolver, ui.colors.ink).also { title = it }
                val summary = if (kind == "toggle_detail") {
                    ParagraphView(context, ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
                        ui.textDensity, ui.fontResolver, ui.colors.muted).also { detail = it }
                } else null
                NativeToggleRow(context, label, summary, NativeMaterialSwitchView(context, ui.colors.switchPalette),
                    onChanged = {
                        // The Preference owns toggle order, change veto and specialized click listeners.
                        dispatchPreferenceClick()
                        paint()
                    }).also { toggle = it }
            }
            "dropdown" -> {
                val label = ParagraphView(context, ui.appearance.typography[NativeTypographyRole.BODY_SMALL],
                    ui.textDensity, ui.fontResolver, ui.colors.muted).apply {
                    setTextLayout(softWrap = true, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val value = ParagraphView(context, ui.appearance.typography[NativeTypographyRole.BODY_LARGE],
                    ui.textDensity, ui.fontResolver, ui.colors.ink).apply {
                    setTextLayout(softWrap = true, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val arrow = ImageView(context).apply { setImageDrawable(context.nativeExpandMoreIcon()) }
                NativeDropdown<String>(context, label, value,
                    NativeDropdownIcon(arrow) { arrow.setColorFilter(it) }, dropdownColors(), inputRoot = { rootView },
                    onBinding = { _, _ -> },
                    open = { anchor, _ ->
                        val selected = preference
                        if (selected is ReverbDropdownPreference) showDropdown(anchor, selected)
                        else dispatchPreferenceClick()
                    },
                ).also { dropdown = it }
            }
            else -> NativeSettingsRow(context, ui.colors.settingsControls).also { row ->
                action = row
                if (kind == "segments") {
                    val selector = ui.appearance.settingsSelectors.createSegmentedControl(
                        context, ui.colors.settingsControls, ui.textDensity.density,
                        inputAllowed = { isAttachedToWindow && isEnabled && preference?.isEnabled == true },
                    ).also { segments = it }
                    selector.onSelectionRequest = { id ->
                        val selected = preference as? ListPreference
                        val admitted = selected != null && selected.isEnabled &&
                            selected.entryValues.any { it.toString() == id } && selected.callChangeListener(id)
                        if (admitted) selected!!.value = id
                        paint()
                        admitted
                    }
                    target = ReverbSegmentedTouchTarget(context, selector) { preference?.isEnabled == true }
                    row.setAccessory(target)
                }
            }
        }
        control.filterTouchesWhenObscured = true
        container.addRow(control, NativeGroupLayout.LayoutParams(-1, -2))
        addView(container, LayoutParams(-1, -2))
    }

    private fun bindPanel() {
        val layout = ui.appearance.settingsSelectors.retentionSection
        val side = (layout.sideInsetDp * ui.textDensity.density).toInt()
        setPaddingRelative(side, 0, side, if (edges.last) (layout.stackedGapDp * ui.textDensity.density).toInt() else 0)
        group?.let {
            it.setJoinedEdges(edges)
            it.setJoinedSeparatorColor(ui.colors.border)
        }
    }

    private fun paint() {
        val selected = preference ?: return
        group?.let { ui.appearance.groupSurfaces.settingsGroup.bind(it, ui.colors) }
        bindPanel()
        isEnabled = selected.isEnabled
        title?.apply {
            setText(selected.title?.toString().orEmpty())
            setTypography(ui.appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver)
            animateTextColor(ui.colors.ink)
        }
        detail?.apply {
            setText(selected.summary?.toString().orEmpty())
            visibility = if (selected.summary.isNullOrEmpty()) View.GONE else View.VISIBLE
            setTypography(ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM], ui.textDensity, ui.fontResolver)
            animateTextColor(ui.colors.muted)
        }
        if (selected is TwoStatePreference) toggle?.bindToggle(selected.isChecked, selected.isEnabled,
            ui.textDensity.density, ui.colors.ink, ui.colors.switchPalette)
        action?.apply {
            applyPalette(ui.colors.settingsControls)
            isEnabled = selected.isEnabled
            if (segments == null) bind(selected.title ?: "", detail = selected.summary, icon = selected.icon) {
                dispatchPreferenceClick()
            } else bind(selected.title ?: "", icon = selected.icon)
        }
        if (selected is ListPreference && !actionOnly) {
            val ids = selected.entryValues.map(CharSequence::toString)
            val labels = selected.entries.map(CharSequence::toString)
            val current = selected.value?.takeIf { it in ids } ?: ids.firstOrNull()
            if (current != null) {
                segments?.apply {
                    isEnabled = selected.isEnabled
                    bind(ids.mapIndexed { index, id -> NativeChoice(id, labels[index]) },
                        current, ui.colors.settingsControls, ui.textDensity.density)
                }
                dropdown?.apply {
                    bindTypography(ui.appearance.typography[NativeTypographyRole.BODY_SMALL],
                        ui.appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver)
                    bindDescription(selected.title)
                    val expanded = dropdownPopup != null ||
                        (selected as? ReverbListPreference)?.isChoiceSheetOpen == true
                    bind(NativeDropdownContent(selected.title?.toString().orEmpty(), current, ids) { labels[ids.indexOf(it)] },
                        expanded = expanded, palette = dropdownColors())
                    // NativeDropdown.bind publishes its activation state; dependency state wins last.
                    isEnabled = selected.isEnabled
                }
            }
        }
    }

    private fun showDropdown(anchor: View, selected: ReverbDropdownPreference) {
        if (!selected.isEnabled || !selected.isSelectable || !anchor.isAttachedToWindow ||
            !anchor.isShown || dropdownPopup != null
        ) return
        val opened = ReverbPreferenceDropdown(anchor, selected, ui) { closed ->
            if (dropdownPopup === closed) {
                dropdownPopup = null
                paint()
            }
        }
        dropdownPopup = opened
        paint()
        opened.show()
    }

    private fun closeDropdown() {
        val opened = dropdownPopup
        dropdownPopup = null
        opened?.close()
    }

    private fun dropdownColors(): NativeDropdownColors = ui.colors.let {
        NativeDropdownColors(it.field, it.raised, it.muted, it.ink, it.border)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (group == null) {
            ui = context.reverbUiEnvironment()
            preference?.let { bind(it, actionOnly) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        closeDropdown()
        ui = context.reverbUiEnvironment()
        paint()
    }

    override fun onDetachedFromWindow() { retire(); super.onDetachedFromWindow() }
    private fun retire() {
        closeDropdown()
        target?.close()
        dropdown?.close()
        toggle?.close()
        target = null; segments = null; dropdown = null; toggle = null
        title = null; detail = null; action = null; group = null
        removeAllViews()
    }
}
