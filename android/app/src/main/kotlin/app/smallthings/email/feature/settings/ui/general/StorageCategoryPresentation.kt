package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.R as AppCompatR
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceScreen
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.core.preference.network.NetworkSettingKey
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.legacy.ui.settings.account.AccountAvatarPreference
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import app.smallthings.email.legacy.ui.settings.account.FolderAssignmentsPreference
import java.text.NumberFormat
import kotlin.math.roundToInt
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.SettingsActionRow

internal val StorageCategory.titleRes: Int get() = when (this) {
    StorageCategory.APP_CODE -> R.string.storage_app_code
    StorageCategory.MAIL_DATABASES -> R.string.email_storage_mail_database
    StorageCategory.ATTACHMENTS -> R.string.email_storage_attachments
    StorageCategory.OFFLINE_MESSAGES -> R.string.storage_offline_messages
    StorageCategory.RENDERED_MESSAGES -> R.string.storage_rendered_messages
    StorageCategory.REMOTE_IMAGES -> R.string.email_storage_remote_images
    StorageCategory.OTHER_CACHE -> R.string.storage_other_cache
    StorageCategory.OTHER_DATA -> R.string.storage_other_data
}
internal val StorageCategory.targetsCopies: Boolean
    get() = this == StorageCategory.ATTACHMENTS || this == StorageCategory.OFFLINE_MESSAGES
internal val StorageCategory.warningOnly: Boolean
    get() = this == StorageCategory.APP_CODE || this == StorageCategory.MAIL_DATABASES || this == StorageCategory.OTHER_DATA
internal val StorageCategory.policyLabel: Int get() = when {
    warningOnly -> R.string.storage_warning_label
    targetsCopies -> R.string.storage_target_label
    this == StorageCategory.OTHER_CACHE -> R.string.storage_preview_target_label
    else -> R.string.storage_image_cap_label
}
internal val StorageCategory.policyKey: String get() = when (this) {
    StorageCategory.REMOTE_IMAGES -> NetworkSettingKey.RemoteImageCacheSizeMiB.value
    StorageCategory.OTHER_CACHE -> StorageLimitKey.EXPIRED_PREVIEWS.key
    else -> StorageLimitKey.valueOf(name).key
}
internal fun StorageCategory.choices(context: Context): List<Int> = if (this == StorageCategory.REMOTE_IMAGES) {
    context.resources.getStringArray(R.array.remote_image_cache_size_values).map(String::toInt)
} else {
    StorageLimits.CHOICES_MIB
}
internal fun Context.storageSize(bytes: Long?): String {
    if (bytes == null) return getString(R.string.email_storage_unavailable)
    val units = listOf(R.string.storage_bytes, R.string.storage_kib, R.string.storage_mib_size,
        R.string.storage_gib, R.string.storage_tib)
    var size = bytes.toDouble()
    var unit = 0
    while (size >= 1024 && unit < units.lastIndex) {
        size /= 1024
        unit++
    }
    val number = NumberFormat.getNumberInstance(resources.configuration.locales[0]).apply {
        maximumFractionDigits = if (unit == 0) 0 else 1
    }.format(size)
    return getString(units[unit], number)
}

internal fun Context.limitLabel(value: Int): String =
    if (value == 0) getString(R.string.storage_off) else getString(R.string.storage_mib, value)
internal fun Context.storagePolicy(category: StorageCategory, mib: Int, bytes: Long?): String {
    val label = limitLabel(mib)
    return when {
        category == StorageCategory.OTHER_CACHE -> getString(R.string.storage_preview_target_at, label)
        category == StorageCategory.RENDERED_MESSAGES && mib == 0 -> getString(R.string.storage_off)
        !category.warningOnly && !category.targetsCopies -> getString(R.string.storage_limit_at, label)
        category.targetsCopies && mib == 0 -> getString(R.string.storage_target_off)
        category.targetsCopies -> getString(R.string.storage_target_at, label)
        mib == 0 -> getString(R.string.storage_warning_off)
        bytes != null && bytes > mib * 1_048_576L -> getString(R.string.storage_warning_exceeded, label)
        else -> getString(R.string.storage_warning_at, label)
    }
}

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
        if (before is PortableChoicePreference && accountOwner != null) before.ownsRoute = accountOwner
        bindReverbDropdownOwner(holder, dropdowns(), bindings)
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

/** Search chrome belongs to the native toolbar; this fragment owns only retained native results. */
class SettingsSearchFragment : Fragment() {
    private var group: LinearLayout? = null
    private var empty: NativeSettingsLabel? = null
    private val rows = linkedMapOf<String, SettingsActionRow>()
    private val owner get() = requireActivity() as GeneralSettingsActivity

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val context = requireContext()
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        group = LinearLayout(context).also {
            it.orientation = LinearLayout.VERTICAL
            body.addView(it, LinearLayout.LayoutParams(-1, -2))
        }
        empty = NativeSettingsLabel(context, NativeSettingsLabel.Role.EMPTY_STATE, AppCompatR.attr.isLightTheme).also {
            it.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            body.addView(it, LinearLayout.LayoutParams(-1, -2))
        }
        return ScrollView(context).apply {
            isFillViewport = true
            addView(body, ViewGroup.LayoutParams(-1, -2))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        updateAppearance(view)
        refresh()
    }

    private fun updateAppearance(view: View) {
        with(view) {
            background = context.nativePageBackground()
            val density = resources.displayMetrics.density
            val side = (16 * density).roundToInt()
            val gap = (8 * density).roundToInt()
            setPaddingRelative(side, gap, side, gap)
        }
        empty?.setLabel(getString(R.string.preference_search_no_results))
    }

    internal fun refresh() {
        val group = group ?: return
        val query = owner.settingsSearchQuery
        val presentations = if (query.isEmpty()) {
            owner.visibleSearchHistory().map { term ->
                Result("history:$term", term, null) { owner.useSearchHistory(term) }
            }.let { history ->
                if (history.isEmpty()) history else history + Result("clear", getString(R.string.settings_search_clear_history), null) {
                    owner.clearSearchHistory()
                }
            }
        } else owner.searchSettings(query).map { item ->
            Result("setting:" + item.key, item.title,
                listOfNotNull(item.summary, item.breadcrumbs.takeIf(String::isNotEmpty)).joinToString("\n").ifEmpty { null },
            ) { owner.openSettingsSearchResult(item.key, item.screen) }
        }
        val ids = presentations.map { it.id }.toSet()
        rows.keys.filter { it !in ids }.forEach { key ->
            rows.remove(key)?.let {
                it.bind("", null, null)
                group.removeView(it)
            }
        }
        val orderedRows = presentations.mapIndexed { index, result ->
            val row = rows.getOrPut(result.id) {
                SettingsActionRow(requireContext(), AppCompatR.attr.isLightTheme).also { group.addView(it) }
            }
            row.bind(result.title, result.detail, null, result.open)
            row.setEdges(index == 0, index == presentations.lastIndex)
            row
        }
        if (orderedRows.indices.any { group.getChildAt(it) !== orderedRows[it] }) {
            orderedRows.forEach(group::bringChildToFront)
        }
        group.visibility = if (presentations.isEmpty()) View.GONE else View.VISIBLE
        empty?.visibility = if (query.isNotEmpty() && presentations.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        view?.let(::updateAppearance)
        refresh()
    }

    override fun onDestroyView() {
        rows.values.forEach { it.bind("", null, null) }
        rows.clear()
        group = null
        empty = null
        super.onDestroyView()
    }

    private data class Result(val id: String, val title: String, val detail: String?, val open: () -> Unit)
}
