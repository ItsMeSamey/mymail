package app.smallthings.email.legacy.ui.settings.export

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeCircularProgress
import smallthingz.ui.components.NativeFeedbackTone
import smallthingz.ui.components.NativeGroupEdges
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.platform.AndroidUiDispatcher
import smallthingz.ui.runtime.MonotonicFrameClock
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView

/** Presentation only: compatible export, document ownership and selection stay with the view model. */
internal class NativeSettingsExportView(
    context: Context,
    private val dispatch: (SettingsExportContract.Event) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private var ui = context.reverbUiEnvironment()
    private val appearance = ui.appearance
    private val frames = AndroidUiDispatcher.Main
    private val scope = CoroutineScope(SupervisorJob() + frames)
    private val backdrop = appearance.backdrops.attachPage(this, ui.colors)
    private var closed = false
    private var state = SettingsExportContract.State()
    private val holders = mutableListOf<ExportHolder>()
    private val items = ExportAdapter()
    private val list = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        adapter = items
        itemAnimator = null
        clipToPadding = false
        setPaddingRelative(dp(16), dp(16), dp(16), dp(16))
    }
    private val status = paragraph(NativeTypographyRole.BODY_MEDIUM).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val feedbackRecipe = appearance.groupSurfaces.feedback
    private val feedback = feedbackRecipe.create(context).apply {
        setPaddingRelative(dp(16), dp(12), dp(16), dp(12))
        addRow(status, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val progress = NativeCircularProgress(
        context, ui.colors.primary, checkNotNull(frames[MonotonicFrameClock]), scope,
        durationScale = {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        },
    )
    private val export = button(R.string.settings_export_button) { dispatch(SettingsExportContract.Event.OnExportClick) }
    private val share = button(R.string.settings_export_share_button) { dispatch(SettingsExportContract.Event.OnShareClick) }
    private val exportTarget = NativeButtonTouchTarget(export)
    private val shareTarget = NativeButtonTouchTarget(share)

    init {
        orientation = VERTICAL
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(feedback, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(16)
            marginEnd = dp(16)
        })
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
            addView(progress, LayoutParams(dp(24), dp(24)))
            addView(android.widget.Space(context), LayoutParams(0, 1, 1f))
            addView(exportTarget)
            addView(shareTarget)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun render(state: SettingsExportContract.State) {
        if (closed) return
        val enabledChanged = this.state.isSettingsListEnabled != state.isSettingsListEnabled
        val countChanged = this.state.settingsList.size != state.settingsList.size
        this.state = state
        bindAppearance()
        items.submitList(state.settingsList) {
            if (!closed && (enabledChanged || countChanged)) items.notifyItemRangeChanged(0, items.itemCount)
        }
        status.setText(when (state.statusText) {
            StatusText.EXPORT_SUCCESS -> context.getString(R.string.settings_export_success_generic)
            StatusText.PROGRESS -> context.getString(R.string.settings_export_progress_text)
            StatusText.EXPORT_FAILURE -> context.getString(R.string.settings_export_failure)
            StatusText.HIDDEN -> ""
        })
        feedback.visibility = if (state.statusText == StatusText.HIDDEN) GONE else VISIBLE
        progress.visibility = if (state.isProgressVisible) VISIBLE else GONE
        progress.setPresentationActive(state.isProgressVisible)
        shareTarget.visibility = if (!state.isProgressVisible && state.isShareButtonVisible) VISIBLE else GONE
        exportTarget.visibility = if (!state.isProgressVisible && !state.isShareButtonVisible &&
            state.exportButtonState != ButtonState.GONE && state.exportButtonState != ButtonState.INVISIBLE) VISIBLE else GONE
        bindActions()
    }

    /** Rebind retained controls; theme changes do not reset selection, scroll or pending exports. */
    fun bindAppearance() {
        if (closed) return
        ui = context.reverbUiEnvironment()
        ui.appearance.backdrops.bindPage(backdrop, ui.colors)
        status.setTypography(appearance.typography[NativeTypographyRole.BODY_MEDIUM], ui.textDensity, ui.fontResolver)
        val tone = when (state.statusText) {
            StatusText.EXPORT_SUCCESS -> NativeFeedbackTone.SUCCESS
            StatusText.EXPORT_FAILURE -> NativeFeedbackTone.ERROR
            else -> NativeFeedbackTone.INFO
        }
        status.animateTextColor(feedbackRecipe.bind(feedback, ui.colors, tone))
        progress.setColor(ui.colors.primary)
        export.bindTypography(ui.textDensity, ui.fontResolver)
        share.bindTypography(ui.textDensity, ui.fontResolver)
        bindActions()
        holders.forEach { it.bindAppearance() }
    }

    private fun bindActions() {
        export.bind(context.getString(R.string.settings_export_button),
            state.exportButtonState == ButtonState.ENABLED && state.settingsList.any { it.selected },
            ui.colors.buttonPalette)
        share.bind(context.getString(R.string.settings_export_share_button), true, ui.colors.buttonPalette)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun paragraph(role: NativeTypographyRole) = ParagraphView(
        context, appearance.typography[role], ui.textDensity, ui.fontResolver, ui.colors.settingsControls.content,
    )

    private fun button(label: Int, action: () -> Unit) = NativeMaterialButtonView(
        context, appearance.buttons.filled, ui.textDensity, ui.fontResolver, onClick = action,
    ).apply { bind(context.getString(label), true, ui.colors.buttonPalette) }

    override fun close() {
        if (closed) return
        closed = true
        progress.setPresentationActive(false)
        scope.cancel()
        list.adapter = null
        holders.forEach { it.close() }
        holders.clear()
        export.close()
        share.close()
    }

    private inner class ExportAdapter : ListAdapter<SettingsListItem, ExportHolder>(
        object : DiffUtil.ItemCallback<SettingsListItem>() {
            override fun areItemsTheSame(old: SettingsListItem, new: SettingsListItem) = old.stableId == new.stableId
            override fun areContentsTheSame(old: SettingsListItem, new: SettingsListItem) = old == new
        },
    ) {
        override fun getItemViewType(position: Int) = if (getItem(position) is SettingsListItem.Account) 1 else 0
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            ExportHolder(parent.context, viewType == 1).also { holders += it }
        override fun onBindViewHolder(holder: ExportHolder, position: Int) =
            holder.bind(getItem(position), position == 0, position == itemCount - 1)
    }

    private inner class ExportHolder(context: Context, account: Boolean) :
        RecyclerView.ViewHolder(FrameLayout(context)), AutoCloseable {
        private var bound: SettingsListItem? = null
        private val title = paragraph(NativeTypographyRole.BODY_LARGE)
        private val detail = if (account) paragraph(NativeTypographyRole.BODY_MEDIUM) else null
        private val row = NativeToggleRow(
            context, title, detail, NativeMaterialSwitchView(context, ui.colors.switchPalette),
            onChanged = { checked ->
                bound?.takeIf { state.isSettingsListEnabled }?.let {
                    dispatch(SettingsExportContract.Event.OnSettingsItemSelectionChange(it.stableId, checked))
                }
            },
        )
        private val recipe = appearance.groupSurfaces.settingsGroup
        private val group = recipe.create(context).apply {
            addRow(row, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        init {
            (itemView as FrameLayout).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                addView(group, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }

        fun bind(setting: SettingsListItem, first: Boolean, last: Boolean) {
            bound = setting
            title.setText(when (setting) {
                is SettingsListItem.GeneralSettings -> itemView.context.getString(R.string.general_settings_title)
                is SettingsListItem.Account -> setting.displayName
            })
            detail?.setText((setting as? SettingsListItem.Account)?.email.orEmpty())
            row.contentDescription = listOfNotNull(title.getText(), detail?.getText())
                .filter { it.isNotBlank() }.joinToString("\n")
            group.setJoinedEdges(NativeGroupEdges(first, last))
            bindAppearance()
        }

        fun bindAppearance() {
            recipe.bind(group, ui.colors)
            title.setTypography(appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver)
            title.animateTextColor(ui.colors.settingsControls.content)
            detail?.setTypography(appearance.typography[NativeTypographyRole.BODY_MEDIUM], ui.textDensity, ui.fontResolver)
            detail?.animateTextColor(ui.colors.settingsControls.muted)
            bound?.let {
                row.bindToggle(it.selected, state.isSettingsListEnabled, ui.textDensity.density,
                    ui.colors.ink, ui.colors.switchPalette)
            }
        }

        override fun close() {
            row.close()
            bound = null
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
