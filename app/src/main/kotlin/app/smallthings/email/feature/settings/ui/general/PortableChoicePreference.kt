package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import java.lang.ref.WeakReference

/** Mail owns the stored enum, translated entries, validation and accepted writes. */
class PortableChoicePreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ReverbDropdownPreference(context, attrs) {
    private var bound: WeakReference<ReverbPreferenceContent>? = null
    internal var ownsRoute: () -> Boolean = { true }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        // Standalone preference adapters have no screen-level dropdown group.
        if (holder.reverbDropdownOwner() == null) {
            val owner = ReverbDropdownOwner(holder.itemView) {
                (container.getChildAt(0) as? ReverbPreferenceContent)?.allowsPortableInput() == true
            }
            bindReverbDropdownOwner(holder, owner, PreferenceRowBindings(holderOwned = true))
        }
        super.onBindViewHolder(holder)
        val row = container.getChildAt(0) as ReverbPreferenceContent
        currentRow?.takeUnless { it === row }?.retireDropdownForExit()
        bound = WeakReference(row)
    }

    private val currentRow: ReverbPreferenceContent?
        get() = bound?.get()?.takeIf { it.isBoundTo(this) }

    internal val isExpanded: Boolean get() = currentRow?.isDropdownExpanded == true

    override fun onClick() {
        currentRow?.takeIf { it.allowsPortableInput() }?.openDropdown()
    }

    internal fun bindEdges(first: Boolean, last: Boolean) {
        currentRow?.bindEdges(first, last)
    }
}
