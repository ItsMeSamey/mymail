package app.smallthings.email.legacy.ui.settings.export

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.R as AppCompatR
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.android.common.activity.CreateDocumentResultContract
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.theme.api.mailCircularProgress
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.core.ui.theme.api.nativeProgressInk
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow
import org.smallthingz.ui.settingsGroupBackground

enum class ButtonState {
    DISABLED,
    ENABLED,
    INVISIBLE,
    GONE,
}

/** Presentation only: compatible export, document ownership and selection stay with the view model. */
internal class NativeSettingsExportView(
    context: Context,
    private val dispatch: (SettingsExportContract.Event) -> Unit,
) : LinearLayout(context), AutoCloseable {
    private var dark = context.nativeThemeIsDark()
    private var paragraphColors = context.mailParagraphColors()
    private val backdrop = context.nativePageBackground(dark)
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
    private val status = paragraph(MailParagraphRole.BODY_MEDIUM).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val feedbackBackdrop = NativeWindowBackdrop.foreground(0, dark)
    private val feedback = LinearLayout(context).apply {
        background = feedbackBackdrop
        setPaddingRelative(dp(16), dp(12), dp(16), dp(12))
        addView(status, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val progress = context.mailCircularProgress()
    private val export = button(R.string.settings_export_button) { dispatch(SettingsExportContract.Event.OnExportClick) }
    private val share = button(R.string.settings_export_share_button) { dispatch(SettingsExportContract.Event.OnShareClick) }

    init {
        orientation = VERTICAL
        background = backdrop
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
            addView(export)
            addView(share)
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
        status.setPlainText(when (state.statusText) {
            StatusText.EXPORT_SUCCESS -> context.getString(R.string.settings_export_success_generic)
            StatusText.PROGRESS -> context.getString(R.string.settings_export_progress_text)
            StatusText.EXPORT_FAILURE -> context.getString(R.string.settings_export_failure)
            StatusText.HIDDEN -> ""
        })
        feedback.visibility = if (state.statusText == StatusText.HIDDEN) GONE else VISIBLE
        progress.visibility = if (state.isProgressVisible) VISIBLE else GONE
        progress.setPresentationActive(state.isProgressVisible)
        share.visibility = if (!state.isProgressVisible && state.isShareButtonVisible) VISIBLE else GONE
        export.visibility = if (!state.isProgressVisible && !state.isShareButtonVisible &&
            state.exportButtonState != ButtonState.GONE && state.exportButtonState != ButtonState.INVISIBLE) VISIBLE else GONE
        bindActions()
    }

    /** Rebind retained controls; theme changes do not reset selection, scroll or pending exports. */
    fun bindAppearance() {
        if (closed) return
        dark = context.nativeThemeIsDark()
        paragraphColors = context.mailParagraphColors()
        backdrop.bind(NativeSurfaceMaterial.pageColor(context, dark), dark)
        val (fill, ink) = when (state.statusText) {
            StatusText.EXPORT_SUCCESS -> paragraphColors.primaryContainer to paragraphColors.onPrimaryContainer
            StatusText.EXPORT_FAILURE -> paragraphColors.errorContainer to paragraphColors.onErrorContainer
            else -> paragraphColors.surfaceContainer to paragraphColors.onSurface
        }
        feedbackBackdrop.bind(fill, dark)
        status.animateTextColor(ink)
        progress.setColor(context.nativeProgressInk())
        bindActions()
        holders.forEach { it.bindAppearance() }
    }

    private fun bindActions() {
        export.bind(context.getString(R.string.settings_export_button),
            state.exportButtonState == ButtonState.ENABLED && state.settingsList.any { it.selected },
            dark)
        share.bind(context.getString(R.string.settings_export_share_button), true, dark)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun paragraph(role: MailParagraphRole) = MailParagraph(
        context, role, paragraphColors.onSurface,
    )

    private fun button(label: Int, action: () -> Unit) = MaterialActionButton(
        context, MaterialActionButton.Role.FILLED, action,
    ).apply { bind(context.getString(label), true, dark) }

    override fun close() {
        if (closed) return
        closed = true
        progress.setPresentationActive(false)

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
        private val title = paragraph(MailParagraphRole.BODY_LARGE)
        private val detail = if (account) paragraph(MailParagraphRole.BODY_MEDIUM) else null
        private val row = SettingsToggleRow(
            context, title, detail, SettingsSwitchMark(context, darkTheme = dark),
            onChanged = { checked ->
                bound?.takeIf { state.isSettingsListEnabled }?.let {
                    dispatch(SettingsExportContract.Event.OnSettingsItemSelectionChange(it.stableId, checked))
                }
            },
        )
        private var first = true
        private var last = true

        init {
            (itemView as FrameLayout).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }

        fun bind(setting: SettingsListItem, first: Boolean, last: Boolean) {
            row.bindInputOwner(setting.stableId)
            bound = setting
            title.setPlainText(when (setting) {
                is SettingsListItem.GeneralSettings -> itemView.context.getString(R.string.general_settings_title)
                is SettingsListItem.Account -> setting.displayName
            })
            detail?.setPlainText((setting as? SettingsListItem.Account)?.email.orEmpty())
            row.contentDescription = listOfNotNull(title.getText(), detail?.getText())
                .filter { it.isNotBlank() }.joinToString("\n")
            this.first = first
            this.last = last
            bindAppearance()
        }

        fun bindAppearance() {
            itemView.background = settingsGroupBackground(itemView.context, AppCompatR.attr.isLightTheme, first, last)
            title.animateTextColor(paragraphColors.onSurface)
            detail?.animateTextColor(paragraphColors.onSurfaceVariant)
            bound?.let {
                row.bindToggle(it.selected, state.isSettingsListEnabled, dark, resources.displayMetrics.density)
            }
        }

        override fun close() {
            row.close()
            bound = null
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}

interface SettingsExportContract {

    interface ViewModel :
        UnidirectionalViewModel<State,Event,Effect>

    data class State(
        val settingsList: List<SettingsListItem> = emptyList(),
        val isSettingsListEnabled: Boolean = true,
        val exportButtonState: ButtonState = ButtonState.ENABLED,
        val isShareButtonVisible: Boolean = false,
        val isProgressVisible: Boolean = false,
        val statusText: StatusText = StatusText.HIDDEN,
    )

    sealed interface Event {
        data class OnSettingsItemSelectionChange(
            val itemId: String,
            val isSelected: Boolean,
        ) : Event

        data object OnExportClick : Event

        data object OnShareClick : Event

        data class OnDocumentPicked(
            val contentUri: Uri,
        ) : Event

        data object OnDocumentPickCanceled : Event
    }

    sealed interface Effect {
        data class PickDocument(
            val fileNameSuggestion: String,
            val mimeType: String,
        ) : Effect

        data class ShareDocument(
            val contentUri: Uri,
            val mimeType: String,
        ) : Effect
    }
}

class SettingsExportFragment : Fragment() {
    private val viewModel: SettingsExportViewModel by viewModel()
    private var screen: NativeSettingsExportView? = null

    private val createDocumentLauncher: ActivityResultLauncher<CreateDocumentResultContract.Input> =
        registerForActivityResult(CreateDocumentResultContract()) { contentUri ->
            viewModel.event(
                if (contentUri != null) SettingsExportContract.Event.OnDocumentPicked(contentUri)
                else SettingsExportContract.Event.OnDocumentPickCanceled,
            )
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        NativeSettingsExportView(requireContext(), viewModel::event).also { screen = it }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        if (savedInstanceState != null) viewModel.initializeFromSavedState(savedInstanceState)
        screen?.render(viewModel.state.value)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    viewModel.collectEffects { effect ->
                        when (effect) {
                            is SettingsExportContract.Effect.PickDocument -> launchDocumentPicker(effect)
                            is SettingsExportContract.Effect.ShareDocument ->
                                shareDocument(effect.contentUri, effect.mimeType)
                        }
                    }
                }
                launch { viewModel.state.collect { screen?.render(it) } }
            }
        }
    }

    private fun launchDocumentPicker(effect: SettingsExportContract.Effect.PickDocument) {
        try {
            createDocumentLauncher.launch(
                CreateDocumentResultContract.Input(title = effect.fileNameSuggestion, mimeType = effect.mimeType),
            )
            viewModel.onDocumentPickerLaunched()
        } catch (_: ActivityNotFoundException) {
            viewModel.onDocumentPickerUnavailable()
        }
    }

    private fun shareDocument(contentUri: Uri, mimeType: String) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, null))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        viewModel.saveInstanceState(outState)
    }

    override fun onDestroyView() {
        screen?.close()
        screen = null
        super.onDestroyView()
    }
}

sealed interface SettingsListItem {

    val stableId: String
    val selected: Boolean

    data class GeneralSettings(
        override val selected: Boolean = true,
    ) : SettingsListItem {
        override val stableId = "general"
    }

    data class Account(
        val accountNumber: Int,
        val displayName: String,
        val email: String,
        override val selected: Boolean = true,
    ) : SettingsListItem {
        override val stableId = accountNumber.toString()
    }
}

enum class StatusText {
    HIDDEN,
    PROGRESS,
    EXPORT_SUCCESS,
    EXPORT_FAILURE,
}
