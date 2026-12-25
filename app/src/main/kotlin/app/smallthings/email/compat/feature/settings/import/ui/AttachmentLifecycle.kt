package app.smallthings.email.compat.feature.settings.import.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.android.R as BaseR
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.theme.api.mailCircularProgress
import app.smallthings.email.core.ui.theme.api.nativeProgressInk
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeWindowBackdrop
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow
import org.smallthingz.ui.settingsGroupBackground

/** Keeps setup and cleanup paired when a native navigation route retains and reattaches its view. */
internal fun View.observeAttachmentLifecycle(onAttached: () -> Unit, onDetached: () -> Unit) {
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = onAttached()
        override fun onViewDetachedFromWindow(view: View) = onDetached()
    })
    if (isAttachedToWindow) onAttached()
}

internal object GoogleOAuthHelper {
    fun isGoogle(hostname: String): Boolean {
        return hostname.lowercase().endsWith(".gmail.com") ||
            hostname.lowercase().endsWith(".googlemail.com")
    }
}

/** Retained presentation; the existing view model remains authoritative for import and activation. */
internal class NativeSettingsImportView(
    context: Context,
    private val pickDocument: () -> Unit,
    private val importSelected: () -> Unit,
    private val closeImport: () -> Unit,
    private val selectItem: (Int) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private var paragraphColors = context.mailParagraphColors()
    private val backdrop = NativeWindowBackdrop(0, context.importDark)
    private val retainedHolders = mutableListOf<ItemHolder>()
    private var rows: List<SettingsListItem> = emptyList()
    private var listEnabled = true
    private var currentModel: SettingsImportUiModel? = null
    private var retired = false

    private val pick = button(R.string.settings_import_pick_document_button, false, pickDocument)
    private val apply: MaterialActionButton = button(R.string.settings_import_button, true, importSelected)
    private val finish = button(BaseR.string.okay_action, true, closeImport)
    private val loading = progress().apply { id = R.id.settings_import_loading_progress_bar }
    private val importing = progress().apply { id = R.id.settings_import_import_progress_bar }
    private val status = paragraph("", MailParagraphRole.BODY_MEDIUM).apply {
        id = R.id.settings_import_status_text
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val adapter = ItemsAdapter()
    private val feedbackBackdrop = NativeWindowBackdrop.foreground(0, context.importDark)
    private val feedback = LinearLayout(context).apply {
        background = feedbackBackdrop
        setPaddingRelative(dp(16), dp(12), dp(16), dp(12))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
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
        background = backdrop
        pick.id = R.id.settings_import_pick_document_button
        apply.id = R.id.settings_import_import_button
        finish.id = R.id.settings_import_close_button
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(12), dp(16), 0)
            addView(pick)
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
                addView(apply)
                addView(finish)
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun render(model: SettingsImportUiModel) {
        if (retired) return
        currentModel = model
        pick.isVisible = model.isPickDocumentButtonVisible
        pick.bind(context.getString(R.string.settings_import_pick_document_button), model.isPickDocumentButtonEnabled, context.importDark)
        loading.isVisible = model.isLoadingProgressVisible
        importing.isVisible = model.isImportProgressVisible
        apply.visibility = buttonVisibility(model.importButton)
        apply.bind(context.getString(R.string.settings_import_button), model.importButton == ButtonState.ENABLED, context.importDark)
        finish.visibility = buttonVisibility(model.closeButton)
        finish.bind(context.getString(if (model.closeButtonLabel == CloseButtonLabel.OK) BaseR.string.okay_action
            else R.string.settings_import_later_button), model.closeButton == ButtonState.ENABLED, context.importDark)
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
        val colors = NativeSemanticPalette.resolve(context, context.importDark)
        val (fill, ink) = when (model.statusText) {
            StatusText.IMPORT_READ_FAILURE, StatusText.IMPORT_PARTIAL_FAILURE, StatusText.IMPORT_FAILURE ->
                colors.errorContainer to colors.onErrorContainer
            StatusText.IMPORT_SUCCESS -> colors.primaryContainer to colors.onPrimaryContainer
            else -> colors.surfaceContainer to colors.onSurface
        }
        feedbackBackdrop.bind(fill, context.importDark)
        status.animateTextColor(ink)
        status.setPlainText(message?.let(context::getString).orEmpty())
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
        paragraphColors = context.mailParagraphColors()
        backdrop.bind(NativeReaderPalette.resolve(context, context.importDark).background, context.importDark)
        loading.setColor(context.nativeProgressInk())
        importing.setColor(context.nativeProgressInk())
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
        listOf(pick, apply, finish).forEach { it.close() }
        loading.setPresentationActive(false)
        importing.setPresentationActive(false)
    }

    private fun button(label: Int, filled: Boolean, action: () -> Unit): MaterialActionButton = MaterialActionButton(
        context, if (filled) MaterialActionButton.Role.FILLED else MaterialActionButton.Role.NEUTRAL_TEXT,
        action,
    ).apply { bind(context.getString(label), true, context.importDark) }

    private fun progress() = context.mailCircularProgress()

    private fun paragraph(text: String, role: MailParagraphRole) = MailParagraph(
        context, role, paragraphColors.onSurface,
    ).apply { setPlainText(text) }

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
            holder.bind(rows[position], position == 0, position == rows.lastIndex)
    }

    private inner class ItemHolder : RecyclerView.ViewHolder(LinearLayout(context)), AutoCloseable {
        private val group = itemView as LinearLayout
        private val label = paragraph("", MailParagraphRole.BODY_LARGE)
        private val toggle = SettingsToggleRow(context, label, null,
            SettingsSwitchMark(context, darkTheme = context.importDark), onChanged = {
                activate()
            })
        private val result = SettingsActionRow(context, AppCompatR.attr.isLightTheme)
        init {
            group.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            group.addView(toggle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            group.addView(result, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        private fun activate() {
            val position = list.getChildAdapterPosition(itemView)
            if (position != RecyclerView.NO_POSITION && listEnabled && rows.getOrNull(position)?.enabled == true) {
                selectItem(position)
            }
        }
        fun bind(item: SettingsListItem, first: Boolean, last: Boolean) {
            toggle.bindInputOwner(if (item is SettingsListItem.Account) item.accountIndex.toLong() + 1L else 0L)
            val title = when (item) {
                is SettingsListItem.GeneralSettings -> context.getString(R.string.settings_import_general_settings_item)
                is SettingsListItem.Account -> item.displayName
            }
            result.setEdges(first, last)
            toggle.background = settingsGroupBackground(context, AppCompatR.attr.isLightTheme)
            label.setPlainText(title)
            label.animateTextColor(paragraphColors.onSurface)
            val selecting = item.importStatus == ImportStatus.NOT_AVAILABLE
            toggle.isVisible = selecting
            toggle.bindToggle(item.selected, item.enabled && listEnabled, context.importDark, resources.displayMetrics.density)
            result.isVisible = !selecting
            val detail = when (item.importStatus) {
                ImportStatus.IMPORT_SUCCESS -> R.string.settings_import_status_success
                ImportStatus.IMPORT_SUCCESS_PASSWORD_REQUIRED -> R.string.settings_import_status_password_required
                ImportStatus.IMPORT_SUCCESS_AUTHORIZATION_REQUIRED -> R.string.settings_import_status_log_in_required
                ImportStatus.NOT_SELECTED -> R.string.settings_import_status_not_imported
                ImportStatus.IMPORT_FAILURE -> R.string.settings_import_status_error
                ImportStatus.NOT_AVAILABLE -> null
            }
            result.bind(title, detail?.let(context::getString), null,
                onClick = if (item.enabled && listEnabled) ::activate else null)
        }
        override fun close() {
            toggle.close()
            result.bind("", null, null)
        }
    }

    private fun buttonVisibility(state: ButtonState) = when (state) {
        ButtonState.GONE -> GONE
        ButtonState.INVISIBLE -> INVISIBLE
        ButtonState.DISABLED, ButtonState.ENABLED -> VISIBLE
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}

internal data class PasswordPromptResult(
    val accountUuid: String,
    val incomingServerPassword: String?,
    val outgoingServerPassword: String?,
) {
    fun asIntent() = Intent().apply {
        putExtra(EXTRA_ACCOUNT_UUID, accountUuid)
        putExtra(EXTRA_INCOMING_SERVER_PASSWORD, incomingServerPassword)
        putExtra(EXTRA_OUTGOING_SERVER_PASSWORD, outgoingServerPassword)
    }

    companion object {
        private const val EXTRA_ACCOUNT_UUID = "accountUuid"
        private const val EXTRA_INCOMING_SERVER_PASSWORD = "incomingServerPassword"
        private const val EXTRA_OUTGOING_SERVER_PASSWORD = "outgoingServerPassword"

        fun fromIntent(intent: Intent): PasswordPromptResult {
            val accountUuid = intent.getStringExtra(EXTRA_ACCOUNT_UUID) ?: error("Missing account UUID")
            val incomingServerPassword = intent.getStringExtra(EXTRA_INCOMING_SERVER_PASSWORD)
            val outgoingServerPassword = intent.getStringExtra(EXTRA_OUTGOING_SERVER_PASSWORD)

            return PasswordPromptResult(accountUuid, incomingServerPassword, outgoingServerPassword)
        }
    }
}
