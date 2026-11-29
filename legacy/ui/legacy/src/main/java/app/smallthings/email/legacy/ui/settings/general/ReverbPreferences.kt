package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.preference.*
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.legacy.ui.settings.SettingsRowAppearance
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.common.DropdownField
import smallthingz.ui.components.*
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView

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
    val content = (container.getChildAt(0) as? ReverbPreferenceContent) ?: ReverbPreferenceContent(
        container.context, holder.itemView, holder.initialRowAppearance(container.context),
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

private class ReverbPreferenceContent(
    context: Context,
    private val preferenceView: View,
    initial: ReverbUiEnvironment?,
) : FrameLayout(context), ReverbPanelContent {
    private val appearance = SettingsRowAppearance(context, initial)
    private val ui get() = appearance.ui
    private var retainForNextDetach = false
    private var returning = false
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
    private var dropdownOwner: ReverbDropdownOwner? = null
    private var dropdown: DropdownField<PreferenceChoice>? = null
    private var dropdownContent: DropdownContent<PreferenceChoice>? = null

    init { filterTouchesWhenObscured = true; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun bind(next: Preference, forceAction: Boolean, nextOwner: ReverbDropdownOwner?, forceAppearance: Boolean = false) {
        val changedOwner = preference !== next || dropdownOwner !== nextOwner
        if (changedOwner) retainForNextDetach = false
        preference = next
        actionOnly = forceAction
        dropdownOwner = nextOwner
        val choice = (next as? ListPreference)?.takeUnless { forceAction }
        val useDropdown = choice?.useDropdown() == true
        dropdownContent = choice?.takeIf {
            useDropdown && nextOwner != null && it.isEnabled && it.isSelectable
        }?.dropdownContent()
        val kind = when {
            forceAction -> "action"
            next is TwoStatePreference -> if (next.summary.isNullOrEmpty()) "toggle" else "toggle_detail"
            dropdownContent != null -> "dropdown"
            choice != null && !useDropdown -> "segments"
            choice != null -> "read_only"
            else -> "action"
        }
        val rebuild = changedOwner || currentKind != kind || group == null
        val changedAppearance = (forceAppearance || group != null) && appearance.refresh(checkColors = true)
        if (changedAppearance) nextOwner?.bindTheme(ui)
        if (rebuild) {
            if (group != null) retire()
            currentKind = kind
            create(kind)
        }
        // A newly created dropdown is bound by the field constructor.
        paint(appearanceChanged = rebuild || changedAppearance, rebindDropdown = !rebuild)
    }

    override fun bindEdges(first: Boolean, last: Boolean) {
        val next = NativeGroupEdges(first, last)
        if (edges != next) {
            edges = next
            bindPanel()
        }
    }

    private fun dispatchPreferenceClick() {
        if (!isAttachedToWindow || !isShown || preference?.isEnabled != true) return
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
                checkNotNull(dropdownOwner).field(context, checkNotNull(dropdownContent), onSelected = ::selectChoice)
                    .also { dropdown = it }.view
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

    private fun paint(appearanceChanged: Boolean = false, rebindDropdown: Boolean = true) {
        val selected = preference ?: return
        if (appearanceChanged) {
            group?.let { ui.appearance.groupSurfaces.settingsGroup.bind(it, ui.colors) }
            bindPanel()
            title?.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver)
            title?.animateTextColor(ui.colors.ink)
            detail?.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM], ui.textDensity, ui.fontResolver)
            detail?.animateTextColor(ui.colors.muted)
            action?.applyPalette(ui.colors.settingsControls)
        }
        isEnabled = selected.isEnabled
        title?.apply {
            setText(selected.title?.toString().orEmpty())
        }
        detail?.apply {
            setText(selected.summary?.toString().orEmpty())
            visibility = if (selected.summary.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        if (selected is TwoStatePreference) toggle?.bindToggle(selected.isChecked, selected.isEnabled,
            ui.textDensity.density, ui.colors.ink, ui.colors.switchPalette)
        action?.apply {
            when (currentKind) {
                "segments" -> bind(selected.title ?: "", icon = selected.icon)
                "read_only" -> {
                    bind(selected.title ?: "", detail = selected.summary ?: (selected as ListPreference).entry,
                        icon = selected.icon)
                }
                else -> bind(selected.title ?: "", detail = selected.summary, icon = selected.icon) {
                    if (this@apply === action && preference === selected) dispatchPreferenceClick()
                }
            }
            isEnabled = selected.isEnabled
        }
        if (selected is ListPreference && !actionOnly) {
            segments?.apply {
                val choices = selected.entryValues.zip(selected.entries) { id, label ->
                    NativeChoice(id.toString(), label.toString())
                }
                isEnabled = selected.isEnabled
                bind(choices, selected.value, ui.colors.settingsControls, ui.textDensity.density)
            }
            dropdown?.apply {
                if (rebindDropdown) bind(checkNotNull(dropdownContent))
                view.isEnabled = selected.isEnabled && selected.isSelectable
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

    private fun ListPreference.useDropdown(): Boolean =
        this is ReverbDropdownPreference || entryValues.size !in 2..4 ||
            entryValues.none { it.toString() == value } ||
            key == "post_remove_navigation" || key == "post_mark_as_unread_navigation"

    private data class PreferenceChoice(val id: String?, val label: String, val version: Any?)

    private fun ListPreference.dropdownContent(): DropdownContent<PreferenceChoice>? {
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
        return DropdownContent(title?.toString().orEmpty(), selected, options, PreferenceChoice::label)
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
        target?.close()
        dropdown?.close()
        toggle?.close()
        target = null; segments = null; dropdown = null; toggle = null
        title = null; detail = null; action = null; group = null
        removeAllViews()
    }
}
