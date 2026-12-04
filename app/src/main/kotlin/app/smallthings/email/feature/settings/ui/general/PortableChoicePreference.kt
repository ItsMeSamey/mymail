package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.R as AppCompatR
import androidx.preference.ListPreference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import org.smallthingz.ui.NativeChoiceField
import org.smallthingz.ui.NativeMailChoice
import java.lang.ref.WeakReference

/** Mail owns the stored enum, translated entries, validation and accepted writes. */
class PortableChoicePreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ListPreference(context, attrs) {
    private var bound: WeakReference<NativeChoiceField>? = null
    private var snapshot = Any()
    private var stableIds = emptyList<String>()
    internal var boundChoiceVersion: Any? = null
        set(version) {
            if (field === version) return
            field = version
            snapshot = Any()
            notifyChanged()
        }
    internal var ownsRoute: () -> Boolean = { true }
    internal var onBoundChoice: ((Any, String) -> Unit)? = null

    init {
        layoutResource = R.layout.preference_reverb
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.isClickable = false
        holder.itemView.isFocusable = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val field = (container.getChildAt(0) as? NativeChoiceField) ?: NativeChoiceField(
            container.context, NativeMailChoice::open, AppCompatR.attr.isLightTheme,
        ).also {
            container.removeAllViews()
            container.addView(it, FrameLayout.LayoutParams(-1, -2))
        }
        bound?.get()?.takeIf { it !== field && it.isBoundTo(snapshot) }?.close()
        bound = WeakReference(field)
        bindField(field)
    }

    private val currentField: NativeChoiceField?
        get() = bound?.get()?.takeIf { it.isBoundTo(snapshot) }

    internal val isExpanded: Boolean get() = currentField?.isExpanded == true

    override fun onClick() {
        currentField?.open()
    }

    internal fun bindEdges(first: Boolean, last: Boolean) {
        currentField?.setEdges(first, last)
    }

    private fun bindField(field: NativeChoiceField) {
        val ids = entryValues.orEmpty().map(CharSequence::toString)
        val labels = entries.orEmpty().map(CharSequence::toString)
        val version = boundChoiceVersion
        val opening = value
        val selected = ids.indexOf(opening)
        val display = labels.getOrNull(selected) ?: summary?.toString()?.takeIf(String::isNotBlank)
            ?: context.getString(androidx.preference.R.string.not_set)
        if (ids != stableIds) {
            stableIds = ids
            snapshot = Any()
        }
        val supported = ids.isNotEmpty() && ids.size <= 65535 && ids.distinct().size == ids.size && labels.size == ids.size
        val owner = snapshot
        fun allowsInput() = currentField === field && owner === snapshot && isShown && isEnabled && isSelectable && ownsRoute()
        field.ownerAllowsInput = ::allowsInput
        field.bind(
            owner, title?.toString().orEmpty(), display, labels, selected,
            isShown && isEnabled && isSelectable && supported && (onBoundChoice == null || version != null),
        ) { index ->
            val id = ids.getOrNull(index)
            fun openingIsCurrent() = allowsInput() && field.isAttachedToWindow && field.isShown && value == opening &&
                entryValues.orEmpty().map(CharSequence::toString) == ids && entries.orEmpty().map(CharSequence::toString) == labels
            if (id != null && id != opening && openingIsCurrent() && callChangeListener(id) && openingIsCurrent()) {
                if (version != null) onBoundChoice?.invoke(version, id)
                else if (onBoundChoice == null) value = id
            }
            if (currentField === field && field.isAttachedToWindow) bindField(field)
        }
    }
}
