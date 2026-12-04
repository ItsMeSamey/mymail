package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.preference.*
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.legacy.ui.settings.SettingsRowAppearance
import app.smallthings.email.android.R
import org.smallthingz.ui.SettingsActionRow
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.core.ui.theme.api.ReverbChoiceContent
import app.smallthings.email.core.ui.theme.api.ReverbChoiceField
import smallthingz.ui.components.*
import android.widget.TextView
import android.widget.ImageView
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow

/** Preference continues to own persisted values, dependencies, validation and search identity. */
open class ReverbListPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle, defStyleRes: Int = 0,
) : ListPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }
    override fun onBindViewHolder(holder: PreferenceViewHolder) { super.onBindViewHolder(holder); bindNative(holder, this) }
}

open class ReverbDropdownPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = androidx.preference.R.attr.dialogPreferenceStyle,
    defStyleRes: Int = 0,
) : ReverbListPreference(context, attrs, defStyleAttr, defStyleRes) {
    internal var boundChoiceVersion: Any? = null
        set(version) {
            if (field == version) return
            field = version
            notifyChanged()
        }
    internal var onBoundChoice: ((Any, String) -> Unit)? = null
}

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

open class ReverbActionPreference @JvmOverloads constructor(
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
    val content = (container.getChildAt(0) as? ReverbPreferenceContent) ?: ReverbPreferenceContent(
        container.context, holder.itemView,
        if (!forceAction && (preference is ListPreference || preference is TwoStatePreference))
            holder.initialRowAppearance(container.context) else null,
    ).also {
        container.removeAllViews()
        container.addView(it, FrameLayout.LayoutParams(-1, -2))
    }
    content.bind(preference, forceAction, holder.rowBindings()?.dropdowns)
}

/** Adapter-owned. Hold just the current row context until its adapter and view are retired. */
internal class PreferenceRowBindings {
    var dropdowns: ReverbDropdownOwner? = null
    private var context: Context? = null
    private var appearance: SettingsRowAppearance? = null

    fun current(context: Context): ReverbUiEnvironment {
        val cached = appearance
        if (cached != null && this.context === context) {
            cached.refresh(checkColors = true)
            return cached.ui
        }
        this.context = context
        return SettingsRowAppearance(context).also { appearance = it }.ui
    }
}

private fun PreferenceViewHolder.rowBindings(): PreferenceRowBindings? =
    itemView.getTag(R.id.reverb_preference_dropdown_owner) as? PreferenceRowBindings

internal fun PreferenceViewHolder.reverbDropdownOwner(): ReverbDropdownOwner? =
    rowBindings()?.dropdowns

internal fun PreferenceViewHolder.initialRowAppearance(context: Context): ReverbUiEnvironment? =
    rowBindings()?.current(context)

/** Bind a standalone preference holder to its screen-owned dropdown group. */
fun bindReverbDropdownOwner(holder: PreferenceViewHolder, owner: ReverbDropdownOwner) {
    bindReverbDropdownOwner(holder, owner, PreferenceRowBindings())
}

internal fun bindReverbDropdownOwner(
    holder: PreferenceViewHolder, owner: ReverbDropdownOwner?, bindings: PreferenceRowBindings = PreferenceRowBindings(),
) {
    bindings.dropdowns = owner
    holder.itemView.setTag(R.id.reverb_preference_dropdown_owner, bindings)
}

/** Snapshot before the native anchor's detach listener can dismiss its expanded session. */
internal fun PreferenceViewHolder.prepareCachedDropdownDetach() {
    val container = findViewById(R.id.reverb_preference_content) as? FrameLayout
    (container?.getChildAt(0) as? ReverbPreferenceContent)?.prepareCachedDetach()
}

internal fun PreferenceViewHolder.releaseCachedPreferenceDropdown() {
    val container = findViewById(R.id.reverb_preference_content) as? FrameLayout
    (container?.getChildAt(0) as? ReverbPreferenceContent)?.unbind()
    // The adapter shares the binding record with other rows. Drop only this holder's reference.
    itemView.setTag(R.id.reverb_preference_dropdown_owner, null)
    itemView.setOnClickListener(null)
    itemView.isClickable = false
}

internal fun bindNativePreferenceEdges(holder: PreferenceViewHolder, first: Boolean, last: Boolean) {
    val container = holder.findViewById(R.id.reverb_preference_content) as? FrameLayout ?: return
    (container.getChildAt(0) as? ReverbPanelContent)?.bindEdges(first, last)
}

/** Keep the panel's one trailing gap outside the animated header and rows. */
internal fun bindDisclosureHeaderEdges(holder: PreferenceViewHolder, first: Boolean, last: Boolean, joined: Boolean) {
    val header = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
    (header.getChildAt(0) as? ReverbPreferenceContent)?.bindEdges(
        first, last && !joined, appendGap = last, gapOwner = holder.itemView,
    )
}

internal class ReverbPreferenceContent(
    context: Context,
    private val preferenceView: View,
    initial: ReverbUiEnvironment?,
) : FrameLayout(context), ReverbPanelContent {
    private val appearance by lazy(LazyThreadSafetyMode.NONE) { SettingsRowAppearance(context, initial) }
    private val ui get() = appearance.ui
    private var retainForNextDetach = false
    private var returning = false
    private var preference: Preference? = null
    private var currentKind: String? = null
    private var actionOnly = false
    private var firstEdge = true
    private var lastEdge = true
    private var appendGap = true
    private var gapOwner: View? = null
    private var group: NativeGroupLayout? = null
    private var action: SettingsActionRow? = null
    private var toggle: SettingsToggleRow? = null
    private var toggleTitle: TextView? = null
    private var toggleSummary: TextView? = null
    private var toggleIcon: ImageView? = null
    private var dropdownOwner: ReverbDropdownOwner? = null
    private var dropdown: ReverbChoiceField<PreferenceChoice>? = null
    private var dropdownContent: ReverbChoiceContent<PreferenceChoice>? = null

    init { filterTouchesWhenObscured = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun bind(next: Preference, forceAction: Boolean, nextOwner: ReverbDropdownOwner?, forceAppearance: Boolean = false) {
        val changedOwner = preference !== next || dropdownOwner !== nextOwner
        if (changedOwner) retainForNextDetach = false
        preference = next
        actionOnly = forceAction
        dropdownOwner = nextOwner
        val choice = (next as? ListPreference)?.takeUnless { forceAction }
        dropdownContent = choice?.takeIf {
            nextOwner != null && it.isEnabled && it.isSelectable
        }?.dropdownContent()
        val kind = when {
            forceAction -> "action"
            next is TwoStatePreference -> "toggle"
            dropdownContent != null -> "dropdown"
            choice != null -> "read_only"
            else -> "action"
        }
        val mounted = group != null || action != null
        val rebuild = changedOwner || currentKind != kind || !mounted
        val portable = kind == "action" || kind == "read_only"
        val changedAppearance = !portable && (forceAppearance || mounted) && appearance.refresh(checkColors = true)
        if (changedAppearance) nextOwner?.bindTheme()
        if (rebuild) {
            if (mounted) retire()
            currentKind = kind
            create(kind)
        }
        // A newly created dropdown is bound by the field constructor.
        paint(appearanceChanged = rebuild || changedAppearance || (portable && forceAppearance), rebindDropdown = !rebuild)
    }

    fun isBoundTo(field: Preference) = preference === field

    override fun bindEdges(first: Boolean, last: Boolean) = bindEdges(first, last, appendGap = last)

    fun bindEdges(first: Boolean, last: Boolean, appendGap: Boolean, gapOwner: View? = null) {
        if (firstEdge == first && lastEdge == last && this.appendGap == appendGap && this.gapOwner === gapOwner) return
        firstEdge = first
        lastEdge = last
        this.appendGap = appendGap
        this.gapOwner = gapOwner
        bindPanel()
    }

    private fun dispatchPreferenceClick() {
        if (!isAttachedToWindow || !isShown || preference?.isEnabled != true) return
        // AndroidX installed this listener during onBindViewHolder; it owns the complete guarded click pipeline.
        // The native control already emits click feedback, so do not call the parent's performClick().
        preferenceView.callOnClick()
    }

    private fun create(kind: String) {
        if (kind == "action" || kind == "read_only") {
            val row = SettingsActionRow(context, AppCompatR.attr.isLightTheme)
            action = row
            addView(row, LayoutParams(-1, -2))
            return
        }
        val container = ui.appearance.groupSurfaces.settingsGroup.create(context)
        group = container
        val control: View = when (kind) {
            "toggle" -> {
                val title = toggleLabel(16f, 24f, .5f).also { toggleTitle = it }
                val summary = toggleLabel(12f, 16f, .4f).also { toggleSummary = it }
                SettingsToggleRow(context, title, summary, SettingsSwitchMark(context, darkTheme = ui.darkTheme)) {
                    dispatchPreferenceClick()
                    paint()
                }.also { toggle = it }
            }
            "dropdown" -> {
                checkNotNull(dropdownOwner).field(context, checkNotNull(dropdownContent), onSelected = ::selectChoice)
                    .also { dropdown = it }.view
            }
            else -> error("Unexpected preference kind $kind")
        }
        control.filterTouchesWhenObscured = true
        container.addRow(control, NativeGroupLayout.LayoutParams(-1, -2))
        addView(container, LayoutParams(-1, -2))
    }

    private fun toggleLabel(sizeSp: Float, lineHeightSp: Float, trackingSp: Float): TextView =
        object : TextView(context) {
            init {
                letterSpacing = trackingSp / sizeSp
                includeFontPadding = false
                updateMetrics()
            }

            private fun updateMetrics() {
                val metrics = NativeSurfaceMaterial.textMetrics(context, sizeSp, lineHeightSp)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, metrics.sizePx)
                setLineSpacing(metrics.lineHeightPxF - paint.getFontMetricsInt(null), 1f)
            }

            override fun onConfigurationChanged(newConfig: Configuration) {
                super.onConfigurationChanged(newConfig)
                updateMetrics()
            }
        }

    private fun bindSwitch(selected: TwoStatePreference) {
        val row = toggle ?: return
        toggleTitle?.apply {
            text = selected.title
            setTextColor(NativeSurfaceMaterial.color(context, ui.darkTheme, NativeSurfaceMaterial.NEUTRAL_INK))
        }
        toggleSummary?.apply {
            text = selected.summary
            visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
            setTextColor(NativeSurfaceMaterial.color(context, ui.darkTheme, NativeSurfaceMaterial.MUTED_INK))
        }
        val drawable = selected.icon
        if (drawable == null) {
            row.setLeadingView(null)
            toggleIcon = null
        } else {
            val icon = toggleIcon ?: ImageView(context).also { toggleIcon = it; row.setLeadingView(it) }
            icon.setImageDrawable(drawable)
        }
        row.bindToggle(selected.isChecked, selected.isEnabled && selected.isSelectable, ui.darkTheme, ui.textDensity.density)
    }

    private fun bindPanel() {
        val row = action
        if (row == null && group == null) return
        val side = row?.sectionSideInset ?: (ui.appearance.settingsSelectors.retentionSection.sideInsetDp * ui.textDensity.density).toInt()
        val gap = if (!appendGap) 0 else row?.sectionGap ?: (ui.appearance.settingsSelectors.retentionSection.stackedGapDp * ui.textDensity.density).toInt()
        val outside = gapOwner
        setPaddingRelative(side, 0, side, if (outside == null) gap else 0)
        outside?.setPaddingRelative(outside.paddingStart, outside.paddingTop, outside.paddingEnd, gap)
        row?.setEdges(firstEdge, lastEdge)
        group?.let {
            it.setJoinedEdges(NativeGroupEdges(firstEdge, lastEdge))
            it.setJoinedSeparatorColor(ui.colors.border)
        }
    }

    private fun paint(appearanceChanged: Boolean = false, rebindDropdown: Boolean = true) {
        val selected = preference ?: return
        if (appearanceChanged) {
            group?.let { ui.appearance.groupSurfaces.settingsGroup.bind(it, ui.colors) }
            bindPanel()
            action?.refreshMaterial()
        }
        isEnabled = selected.isEnabled
        if (selected is TwoStatePreference) bindSwitch(selected)
        action?.apply {
            when (currentKind) {
                "read_only" -> {
                    bind(selected.title ?: "", detail = selected.summary ?: (selected as ListPreference).entry,
                        icon = selected.icon)
                }
                else -> bind(selected.title ?: "", detail = selected.summary, icon = selected.icon,
                    onClick = if (selected.isSelectable) ({
                        if (this@apply === action && preference === selected) dispatchPreferenceClick()
                    }) else null)
            }
            isEnabled = selected.isEnabled
        }
        if (selected is ListPreference && !actionOnly) {
            dropdown?.apply {
                if (rebindDropdown) bind(checkNotNull(dropdownContent))
                enabled = selected.isEnabled && selected.isSelectable
            }
        }
    }

    private fun selectChoice(choice: PreferenceChoice) {
        val selected = preference as? ListPreference ?: return
        val id = choice.id ?: return
        if (!isAttachedToWindow || !isShown || !selected.isEnabled || !selected.isSelectable ||
            selected.entryValues.none { it.toString() == id }
        ) return
        val onBoundChoice = (selected as? ReverbDropdownPreference)?.onBoundChoice
        val openingVersion = choice.version
        if (openingVersion != null) {
            // A versioned option cannot become an ordinary preference write after its owner is retired.
            if (onBoundChoice != null && selected.callChangeListener(id)) onBoundChoice(openingVersion, id)
        } else if (onBoundChoice == null && id != selected.value &&
            dropdownContent?.selected?.id == selected.value && selected.callChangeListener(id)
        ) {
            // An owner update can reach the preference before RecyclerView rebinds its open field.
            selected.value = id
        }
        if (isAttachedToWindow && preference === selected) bind(selected, actionOnly, dropdownOwner)
    }

    private data class PreferenceChoice(val id: String?, val label: String, val version: Any?)

    private fun ListPreference.dropdownContent(): ReverbChoiceContent<PreferenceChoice>? {
        val preference = this as? ReverbDropdownPreference
        val version = preference?.boundChoiceVersion
        if (preference?.onBoundChoice != null && version == null) return null
        val options = entryValues.zip(entries) { id, label -> PreferenceChoice(id.toString(), label.toString(), version) }
            .distinctBy(PreferenceChoice::id)
        if (options.isEmpty()) return null
        val current = options.find { it.id == value }
        if (options.size == 1 && current != null) return null
        // Represent an unknown stored value without substituting or persisting another typed option.
        val selected = current ?: PreferenceChoice(
            value,
            summary?.toString()?.takeIf(String::isNotBlank) ?: context.getString(androidx.preference.R.string.not_set),
            version,
        )
        return ReverbChoiceContent(title?.toString().orEmpty(), selected, options, PreferenceChoice::label)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        retainForNextDetach = false
        if (returning) {
            returning = false
            preference?.let { bind(it, actionOnly, dropdownOwner, forceAppearance = true) }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        preference?.let { bind(it, actionOnly, dropdownOwner, forceAppearance = true) }
    }

    fun prepareCachedDetach() {
        retainForNextDetach = dropdown != null && dropdownOwner?.isExpanded == false
    }

    override fun onDetachedFromWindow() {
        returning = true
        // An expanded screen group may own this field or a sibling. Retiring only this
        // field closes its own session. Closed, same-owner cached fields retain text measurements.
        if (dropdown != null && (!retainForNextDetach || dropdownOwner?.isExpanded != false)) retire()
        retainForNextDetach = false
        super.onDetachedFromWindow()
    }

    /** Release only this field's input and popup while its measured pixels finish a clipped exit. */
    fun retireDropdownForExit() {
        preference = null
        dropdownOwner = null
        dropdownContent = null
        currentKind = null
        dropdown?.close()
        dropdown = null
    }

    fun unbind() {
        retainForNextDetach = false
        returning = false
        preference = null
        dropdownOwner = null
        dropdownContent = null
        currentKind = null
        retire()
    }

    private fun retire() {
        dropdown?.close()
        toggle?.close()
        dropdown = null
        toggle = null
        toggleTitle = null
        toggleSummary = null
        toggleIcon = null
        action = null; group = null
        removeAllViews()
    }
}
