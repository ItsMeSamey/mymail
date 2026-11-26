package app.smallthings.email.compat.feature.settings.import.ui

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.compat.feature.settings.importing.R
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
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
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.platform.AndroidUiDispatcher
import smallthingz.ui.runtime.MonotonicFrameClock
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import app.smallthings.email.legacy.ui.base.R as BaseR

/** Retained presentation; the existing view model remains authoritative for import and activation. */
internal class NativeSettingsImportView(
    context: Context,
    private val pickDocument: () -> Unit,
    private val scanQrCode: () -> Unit,
    private val importSelected: () -> Unit,
    private val closeImport: () -> Unit,
    private val selectItem: (Int) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private var ui = context.reverbUiEnvironment()
    private val appearance = ui.appearance
    private val frames = AndroidUiDispatcher.Main
    private val scope = CoroutineScope(SupervisorJob() + frames)
    private val backdrop = appearance.backdrops.attachPage(this, ui.colors)
    private val retainedHolders = mutableListOf<ItemHolder>()
    private var rows: List<SettingsListItem> = emptyList()
    private var listEnabled = true
    private var currentModel: SettingsImportUiModel? = null
    private var retired = false

    private val pick = button(R.string.settings_import_pick_document_button, false, pickDocument)
    private val scan = button(R.string.settings_import_scan_qr_code_button, false, scanQrCode)
    private val apply: NativeMaterialButtonView = button(R.string.settings_import_button, true, importSelected)
    private val finish = button(BaseR.string.okay_action, true, closeImport)
    private val pickTarget = NativeButtonTouchTarget(pick)
    private val scanTarget = NativeButtonTouchTarget(scan)
    private val applyTarget = NativeButtonTouchTarget(apply)
    private val finishTarget = NativeButtonTouchTarget(finish)
    private val loading = progress().apply { id = R.id.settings_import_loading_progress_bar }
    private val importing = progress().apply { id = R.id.settings_import_import_progress_bar }
    private val status = paragraph("", NativeTypographyRole.BODY_MEDIUM).apply {
        id = R.id.settings_import_status_text
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val adapter = ItemsAdapter()
    private val feedbackRecipe = appearance.groupSurfaces.feedback
    private val feedback = feedbackRecipe.create(context).apply {
        setPaddingRelative(dp(16), dp(12), dp(16), dp(12))
        addRow(status, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val list = RecyclerView(context).apply {
        id = R.id.settings_import_list
        layoutManager = LinearLayoutManager(context)
        adapter = this@NativeSettingsImportView.adapter
        itemAnimator = null
        clipToPadding = false
        setPadding(dp(16), dp(8), dp(16), dp(8))
    }

    init {
        orientation = VERTICAL
        pick.id = R.id.settings_import_pick_document_button
        scan.id = R.id.settings_import_scan_qr_code_button
        apply.id = R.id.settings_import_import_button
        finish.id = R.id.settings_import_close_button
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(12), dp(16), 0)
            addView(pickTarget)
            addView(scanTarget)
            addView(loading, LayoutParams(dp(32), dp(32)))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(feedback, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(LinearLayout(context).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                addView(importing, LayoutParams(dp(32), dp(32)))
                addView(applyTarget)
                addView(finishTarget)
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun render(model: SettingsImportUiModel) {
        if (retired) return
        currentModel = model
        pickTarget.isVisible = model.isPickDocumentButtonVisible
        scanTarget.isVisible = model.isScanQrCodeButtonVisible
        pick.bind(context.getString(R.string.settings_import_pick_document_button), model.isPickDocumentButtonEnabled, ui.colors.buttonPalette)
        scan.bind(context.getString(R.string.settings_import_scan_qr_code_button), model.isScanQrCodeButtonEnabled, ui.colors.buttonPalette)
        loading.isVisible = model.isLoadingProgressVisible
        importing.isVisible = model.isImportProgressVisible
        applyTarget.visibility = buttonVisibility(model.importButton)
        apply.bind(context.getString(R.string.settings_import_button), model.importButton == ButtonState.ENABLED, ui.colors.buttonPalette)
        finishTarget.visibility = buttonVisibility(model.closeButton)
        finish.bind(context.getString(if (model.closeButtonLabel == CloseButtonLabel.OK) BaseR.string.okay_action
            else R.string.settings_import_later_button), model.closeButton == ButtonState.ENABLED, ui.colors.buttonPalette)
        val message = when (model.statusText) {
            StatusText.IMPORTING_PROGRESS -> R.string.settings_importing
            StatusText.IMPORT_SUCCESS -> R.string.settings_import_success_generic
            StatusText.IMPORT_SUCCESS_PASSWORD_REQUIRED -> R.string.settings_import_password_required
            StatusText.IMPORT_SUCCESS_AUTHORIZATION_REQUIRED -> R.string.settings_import_authorization_required
            StatusText.IMPORT_SUCCESS_PASSWORD_AND_AUTHORIZATION_REQUIRED -> R.string.settings_import_authorization_and_password_required
            StatusText.IMPORT_READ_FAILURE -> R.string.settings_import_read_failure
            StatusText.IMPORT_PARTIAL_FAILURE -> R.string.settings_import_partial_failure
            StatusText.IMPORT_FAILURE -> R.string.settings_import_failure
            StatusText.PASSWORD_SAVE_FAILURE -> R.string.settings_import_password_save_failure
            StatusText.IMPORT_INTERRUPTED -> R.string.settings_import_interrupted
            StatusText.HIDDEN -> null
        }
        feedback.isVisible = message != null
        val tone = when (model.statusText) {
            StatusText.IMPORT_READ_FAILURE, StatusText.IMPORT_PARTIAL_FAILURE, StatusText.IMPORT_FAILURE -> NativeFeedbackTone.ERROR
            StatusText.IMPORT_SUCCESS -> NativeFeedbackTone.SUCCESS
            else -> NativeFeedbackTone.INFO
        }
        status.animateTextColor(feedbackRecipe.bind(feedback, ui.colors, tone))
        status.setText(message?.let(context::getString).orEmpty())
        // Keep footer actions anchored when there are no selection rows yet.
        list.visibility = if (model.isSettingsListVisible) VISIBLE else INVISIBLE
        list.isEnabled = model.isSettingsListEnabled
        listEnabled = model.isSettingsListEnabled
        rows = model.settingsList.toList()
        adapter.notifyDataSetChanged()
    }

    /** Palette/metrics changes update retained rows and controls, never import state. */
    fun rebindAppearance() {
        if (retired) return
        ui = context.reverbUiEnvironment()
        ui.appearance.backdrops.bindPage(backdrop, ui.colors)
        status.setTypography(appearance.typography[NativeTypographyRole.BODY_MEDIUM], ui.textDensity, ui.fontResolver)
        loading.setColor(ui.colors.primary)
        importing.setColor(ui.colors.primary)
        listOf(pick, scan, apply, finish).forEach { it.bindTypography(ui.textDensity, ui.fontResolver) }
        currentModel?.let(::render)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindAppearance()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        rebindAppearance()
    }

    override fun close() {
        if (retired) return
        retired = true
        currentModel = null
        list.adapter = null
        retainedHolders.forEach(ItemHolder::close)
        retainedHolders.clear()
        listOf(pick, scan, apply, finish).forEach { it.close() }
        loading.setPresentationActive(false)
        importing.setPresentationActive(false)
        scope.cancel()
    }

    private fun button(label: Int, filled: Boolean, action: () -> Unit): NativeMaterialButtonView = NativeMaterialButtonView(
        context, if (filled) appearance.buttons.filled else appearance.buttons.neutralText,
        ui.textDensity, ui.fontResolver, onClick = action,
    ).apply { bind(context.getString(label), true, ui.colors.buttonPalette) }

    private fun progress() = NativeCircularProgress(context, ui.colors.primary,
        checkNotNull(frames[MonotonicFrameClock]), scope,
        { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) })

    private fun paragraph(text: String, role: NativeTypographyRole) = ParagraphView(
        context, appearance.typography[role], ui.textDensity, ui.fontResolver, ui.colors.onSurface,
    ).apply { setText(text) }

    private inner class ItemsAdapter : RecyclerView.Adapter<ItemHolder>() {
        init { setHasStableIds(true) }
        override fun getItemCount() = rows.size
        override fun getItemId(position: Int) = when (val item = rows[position]) {
            is SettingsListItem.GeneralSettings -> 0L
            is SettingsListItem.Account -> item.accountIndex.toLong() + 1L
        }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            ItemHolder().also { retainedHolders += it }
        override fun onBindViewHolder(holder: ItemHolder, position: Int) =
            holder.bind(rows[position], NativeGroupEdges(position == 0, position == rows.lastIndex))
    }

    private inner class ItemHolder : RecyclerView.ViewHolder(appearance.groupSurfaces.settingsGroup.create(context)), AutoCloseable {
        private val group = itemView as NativeGroupLayout
        private val label = paragraph("", NativeTypographyRole.BODY_LARGE)
        private val toggle = NativeToggleRow(context, label, null,
            NativeMaterialSwitchView(context, ui.colors.switchPalette), onChanged = {
                activate()
            })
        private val result = NativeSettingsRow(context, ui.colors.settingsControls)
        init {
            group.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            group.addRow(toggle, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            group.addRow(result, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        private fun activate() {
            val position = list.getChildAdapterPosition(itemView)
            if (position != RecyclerView.NO_POSITION && listEnabled && rows.getOrNull(position)?.enabled == true) {
                selectItem(position)
            }
        }
        fun bind(item: SettingsListItem, edges: NativeGroupEdges) {
            val title = when (item) {
                is SettingsListItem.GeneralSettings -> context.getString(R.string.settings_import_general_settings_item)
                is SettingsListItem.Account -> item.displayName
            }
            appearance.groupSurfaces.settingsGroup.bind(group, ui.colors)
            group.setJoinedEdges(edges)
            label.setText(title)
            label.setTypography(appearance.typography[NativeTypographyRole.BODY_LARGE], ui.textDensity, ui.fontResolver)
            label.animateTextColor(ui.colors.settingsControls.content)
            val selecting = item.importStatus == ImportStatus.NOT_AVAILABLE
            toggle.isVisible = selecting
            toggle.bindToggle(item.selected, item.enabled && listEnabled, ui.textDensity.density, ui.colors.ink, ui.colors.switchPalette)
            result.isVisible = !selecting
            result.applyPalette(ui.colors.settingsControls)
            val detail = when (item.importStatus) {
                ImportStatus.IMPORT_SUCCESS -> R.string.settings_import_status_success
                ImportStatus.IMPORT_SUCCESS_PASSWORD_REQUIRED -> R.string.settings_import_status_password_required
                ImportStatus.IMPORT_SUCCESS_AUTHORIZATION_REQUIRED -> R.string.settings_import_status_log_in_required
                ImportStatus.NOT_SELECTED -> R.string.settings_import_status_not_imported
                ImportStatus.IMPORT_FAILURE -> R.string.settings_import_status_error
                ImportStatus.NOT_AVAILABLE -> null
            }
            result.bind(title, detail = detail?.let(context::getString),
                onClick = if (item.enabled && listEnabled) ::activate else null)
        }
        override fun close() {
            toggle.close()
            result.bind("")
        }
    }

    private fun buttonVisibility(state: ButtonState) = when (state) {
        ButtonState.GONE -> GONE
        ButtonState.INVISIBLE -> INVISIBLE
        ButtonState.DISABLED, ButtonState.ENABLED -> VISIBLE
    }
    private fun dp(value: Int) = (value * ui.textDensity.density + 0.5f).toInt()
}
