package app.smallthings.email.legacy.ui.settings.general

import android.os.Handler
import android.os.Looper
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.legacy.ui.settings.account.AccountAvatarPreference
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import app.smallthings.email.legacy.ui.settings.account.FolderAssignmentsPreference

/** One binding owner per preference screen. General sheets refresh from the
 * current host; account route ownership is checked at interaction time. */
@Suppress("RestrictedApi")
internal class SettingsPanels(
    private val screen: PreferenceScreen,
    private val dropdowns: () -> ReverbDropdownOwner?,
    private val accountOwner: (() -> Boolean)? = null,
    private val refreshSheet: ((Handler) -> Unit)? = null,
) : PreferenceGroupAdapter(screen) {
    private val bindings = PreferenceRowBindings()
    private val edges = Any()
    private val handler = Handler(Looper.getMainLooper())
    private var pending = false

    init {
        registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = schedule()
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = schedule()
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = schedule()
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = schedule()
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                if (payload !== edges) refreshSheet?.invoke(handler)
            }
        })
    }

    private fun schedule() {
        if (pending) return
        pending = true
        handler.post {
            pending = false
            if (itemCount > 0) notifyItemRangeChanged(0, itemCount, edges)
        }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int) {
        val before = getItem(position)
        if (before is PortableChoicePreference) {
            if (accountOwner != null) before.ownsRoute = accountOwner
            holder.itemView.setTag(R.id.reverb_preference_dropdown_owner, null)
        } else {
            bindReverbDropdownOwner(holder, dropdowns(), bindings)
        }
        super.onBindViewHolder(holder, position)
        // Account binds the captured preference. General re-reads after
        // binding because a Preference can synchronously update its group.
        val current = (if (accountOwner != null) before else getItem(position)) ?: return
        if (current is PreferenceScreen) bindNative(holder, current)
        bindEdges(holder, position)
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === edges }) bindEdges(holder, position)
        else super.onBindViewHolder(holder, position, payloads)
    }

    private fun Preference.opensPage() = this is PreferenceScreen || key == "notification_actions_settings"

    private fun bindEdges(holder: PreferenceViewHolder, position: Int) {
        val current = getItem(position) ?: return
        val account = accountOwner != null
        if (account && current is AccountAvatarPreference) return
        fun joined(other: Preference?): Boolean {
            if (other == null || other.parent !== current.parent) return false
            return if (account) {
                (other.layoutResource == R.layout.preference_reverb || other is FolderAssignmentsPreference) &&
                    other !is PreferenceCategory && other !is AccountAvatarPreference
            } else {
                other.opensPage() == current.opensPage() && other.layoutResource == R.layout.preference_reverb &&
                    other !is PreferenceCategory && other !is StorageUsagePreference && other !is MessageListPreviewPreference
            }
        }
        val previous = if (position > 0) getItem(position - 1) else null
        val next = if (position + 1 < itemCount) getItem(position + 1) else null
        val first = !joined(previous)
        val last = !joined(next)
        when {
            account && current is FolderAssignmentsPreference -> current.bindEdges(first, last)
            current is PortableChoicePreference -> current.bindEdges(first, last)
            else -> bindNativePreferenceEdges(holder, first, last)
        }
    }

    override fun onViewRecycled(holder: PreferenceViewHolder) {
        if (accountOwner != null && screen.key == AccountSettingsFragment.PREFERENCE_FOLDERS) {
            screen.findPreference<FolderAssignmentsPreference>("folder_assignments")?.release(holder)
        }
        super.onViewRecycled(holder)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        if (accountOwner != null) {
            handler.removeCallbacksAndMessages(null)
            pending = false
        }
        super.onDetachedFromRecyclerView(recyclerView)
    }
}
