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
import org.smallthingz.ui.NativeDateChoice
import java.lang.ref.WeakReference

/** Mail owns the stored enum, translated entries, validation and accepted writes. */
class PortableDateFormatPreference @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : ListPreference(context,attrs) {
    private var bound: WeakReference<NativeChoiceField>? = null
    init { layoutResource = R.layout.preference_reverb }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false
        holder.itemView.isClickable = false
        holder.itemView.isFocusable = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val field = (container.getChildAt(0) as? NativeChoiceField) ?: NativeChoiceField(
            container.context, NativeDateChoice::open, AppCompatR.attr.isLightTheme,
        ).also {
            container.removeAllViews()
            container.addView(it,FrameLayout.LayoutParams(-1,-2))
        }
        bound?.get()?.takeIf { it !== field }?.close()
        bound = WeakReference(field)
        bindField(field)
    }

    override fun onClick() { bound?.get()?.open() }

    internal fun bindEdges(first: Boolean, last: Boolean) { bound?.get()?.setEdges(first, last) }

    private fun bindField(field: NativeChoiceField) {
        val ids = entryValues.map(CharSequence::toString)
        val labels = entries.map(CharSequence::toString)
        val opening = value
        val selected = ids.indexOf(opening)
        val display = labels.getOrNull(selected) ?: summary?.toString().orEmpty()
        val supported = ids == DATE_IDS && labels.size == ids.size
        field.bind(this,title?.toString().orEmpty(),display,labels,selected,isEnabled && isSelectable && supported) { index ->
            val id = ids.getOrNull(index)
            if (bound?.get() === field && field.isAttachedToWindow && field.isShown && isEnabled && isSelectable &&
                value == opening && entryValues.map(CharSequence::toString) == ids && id != null && id != value &&
                callChangeListener(id) && value == opening) value = id
            if (bound?.get() === field && field.isAttachedToWindow) bindField(field)
        }
    }

    companion object { private val DATE_IDS = listOf("Contextual","Full","ISO") }
}
