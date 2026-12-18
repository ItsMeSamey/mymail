package app.smallthings.email.legacy.ui.settings.general

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.R as AppCompatR
import androidx.fragment.app.Fragment
import kotlin.math.roundToInt
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.android.R
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.SettingsActionRow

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
