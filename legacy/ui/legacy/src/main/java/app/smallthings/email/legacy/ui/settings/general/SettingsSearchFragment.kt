package app.smallthings.email.legacy.ui.settings.general

import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.fragment.app.Fragment
import kotlin.math.roundToInt
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView

/** Search chrome belongs to the native toolbar; this fragment owns only retained native results. */
class SettingsSearchFragment : Fragment() {
    private var group: NativeGroupLayout? = null
    private var empty: ParagraphView? = null
    private val rows = linkedMapOf<String, NativeSettingsRow>()
    private val owner get() = requireActivity() as GeneralSettingsActivity

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val context = requireContext()
        val ui = context.reverbUiEnvironment()
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        group = ui.appearance.groupSurfaces.settingsGroup.create(context).also {
            ui.appearance.groupSurfaces.settingsGroup.bind(it, ui.colors)
            body.addView(it, LinearLayout.LayoutParams(-1, -2))
        }
        empty = ParagraphView(context, ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM],
            ui.textDensity, ui.fontResolver, ui.colors.muted).also {
            it.setText(getString(R.string.preference_search_no_results))
            it.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            body.addView(it, LinearLayout.LayoutParams(-1, -2))
        }
        return ScrollView(context).apply {
            isFillViewport = true
            background = ui.appearance.backdrops.pageBackground(ui.colors)
            addView(body, ViewGroup.LayoutParams(-1, -2))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) = refresh()

    internal fun refresh() {
        val group = group ?: return
        val ui = requireContext().reverbUiEnvironment()
        ui.appearance.groupSurfaces.settingsGroup.bind(group, ui.colors)
        view?.apply {
            background = ui.appearance.backdrops.pageBackground(ui.colors)
            val section = ui.appearance.settingsSelectors.retentionSection
            val side = (section.sideInsetDp * ui.textDensity.density).roundToInt()
            val gap = (section.stackedGapDp * ui.textDensity.density).roundToInt()
            setPaddingRelative(side, gap, side, gap)
        }
        empty?.apply {
            setTypography(ui.appearance.typography[NativeTypographyRole.BODY_MEDIUM], ui.textDensity, ui.fontResolver)
            setTextColor(ui.colors.muted)
        }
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
            rows.remove(key)?.let { it.bind(title = "", onClick = null); group.removeRow(it) }
        }
        presentations.forEachIndexed { index, result ->
            val row = rows.getOrPut(result.id) {
                NativeSettingsRow(requireContext(), ui.colors.settingsControls).also { group.addRow(it, NativeGroupLayout.LayoutParams(-1, -2)) }
            }
            row.applyPalette(ui.colors.settingsControls)
            row.bind(title = result.title, detail = result.detail, onClick = result.open)
            (row.layoutParams as NativeGroupLayout.LayoutParams).dividerTop = index != 0
            (row.parent as ViewGroup).bringChildToFront(row)
        }
        group.requestLayout()
        group.visibility = if (presentations.isEmpty()) View.GONE else View.VISIBLE
        empty?.visibility = if (query.isNotEmpty() && presentations.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refresh()
    }

    override fun onDestroyView() {
        rows.values.forEach { it.bind(title = "", onClick = null) }
        rows.clear()
        group = null
        empty = null
        super.onDestroyView()
    }

    private data class Result(val id: String, val title: String, val detail: String?, val open: () -> Unit)
}
