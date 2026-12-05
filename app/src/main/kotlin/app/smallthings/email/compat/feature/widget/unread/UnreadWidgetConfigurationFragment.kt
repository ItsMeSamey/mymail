package app.smallthings.email.compat.feature.widget.unread

import app.smallthings.email.android.R

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.VisibleForTesting
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.nativeui.NativeNotice
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.UnifiedAccountId
import app.smallthings.email.legacy.ui.choosefolder.ChooseFolderActivity
import app.smallthings.email.legacy.ui.choosefolder.ChooseFolderResultContract
import org.koin.android.ext.android.inject
import androidx.appcompat.R as AppCompatR
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow

@Suppress("TooManyFunctions")
class UnreadWidgetConfigurationFragment : Fragment() {
    private val accountManager: LegacyAccountManager by inject()
    private val repository: UnreadWidgetRepository by inject()
    private val unreadWidgetUpdater: UnreadWidgetUpdater by inject()

    private val chooseAccountLauncher: ActivityResultLauncher<Unit> =
        registerForActivityResult(UnreadWidgetChooseAccountResultContract()) { accountId ->
            accountId?.let(::handleChooseAccount)
        }
    private val chooseFolderLauncher: ActivityResultLauncher<ChooseFolderResultContract.Input> =
        registerForActivityResult(ChooseFolderResultContract(action = ChooseFolderActivity.Action.CHOOSE)) { result ->
            if (result != null) {
                handleChooseFolder(result.folderId, result.folderDisplayName)
            }
        }

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var content: WidgetConfigurationView? = null
    private var validationNotice: NativeNotice? = null
    private var selectedAccountId: AccountId? = null
    private var selectedAccountName: String? = null
    private var folderCountEnabled = false
    private var selectedFolderId: Long? = null
    private var selectedFolderDisplayName: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appWidgetId = requireArguments()
            .getInt(ARGUMENT_APP_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            .takeIf { it != AppWidgetManager.INVALID_APPWIDGET_ID }
            ?: error("Missing argument '$ARGUMENT_APP_WIDGET_ID'")
        savedInstanceState?.let(::restoreInstanceState)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        WidgetConfigurationView(
            requireContext(),
            onAccountRequest = { chooseAccountLauncher.launch(Unit) },
            onFolderCountRequest = { enabled ->
                if (hasRegularAccount()) {
                    folderCountEnabled = enabled
                    clearFolder()
                    bindContent()
                }
            },
            onFolderRequest = {
                selectedAccountId?.takeIf { hasRegularAccount() && folderCountEnabled }?.let { accountId ->
                    chooseFolderLauncher.launch(ChooseFolderResultContract.Input(accountId = accountId))
                }
            },
        ).also { content = it; bindContent() }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menuInflater.inflate(R.menu.unread_widget_option, menu)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
                    R.id.done -> {
                        if (validateWidget()) updateWidgetAndExit()
                        true
                    }
                    else -> false
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED,
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        selectedAccountId?.let { outState.putString(STATE_SELECTED_ACCOUNT_UUID, it.toString()) }
        outState.putBoolean(STATE_FOLDER_COUNT_ENABLED, folderCountEnabled)
        selectedFolderId?.let { outState.putLong(STATE_SELECTED_FOLDER_ID, it) }
        outState.putString(STATE_SELECTED_FOLDER_DISPLAY_NAME, selectedFolderDisplayName)
    }

    override fun onDestroyView() {
        validationNotice?.dismiss()
        validationNotice = null
        content?.close()
        content = null
        super.onDestroyView()
    }

    @VisibleForTesting
    internal fun restoreInstanceState(state: Bundle) {
        state.getString(STATE_SELECTED_ACCOUNT_UUID)?.let { handleChooseAccount(AccountIdFactory.of(it)) }
        val folderId = if (state.containsKey(STATE_SELECTED_FOLDER_ID)) state.getLong(STATE_SELECTED_FOLDER_ID) else null
        folderCountEnabled = hasRegularAccount() && state.getBoolean(STATE_FOLDER_COUNT_ENABLED, folderId != null)
        val folderName = state.getString(STATE_SELECTED_FOLDER_DISPLAY_NAME)
        if (folderCountEnabled && folderId != null && folderName != null) handleChooseFolder(folderId, folderName)
    }

    private fun handleChooseAccount(accountId: AccountId) {
        val account = if (accountId == UnifiedAccountId) null else accountManager.findById(accountId)
        if (accountId != UnifiedAccountId && account == null) {
            clearAccountSelection()
            bindContent()
            return
        }
        if (accountId == selectedAccountId) return

        selectedAccountId = accountId
        selectedAccountName = account?.profile?.name
        clearFolder()
        if (accountId == UnifiedAccountId) folderCountEnabled = false
        bindContent()
    }

    private fun clearAccountSelection() {
        selectedAccountId = null
        selectedAccountName = null
        folderCountEnabled = false
        clearFolder()
    }

    private fun handleChooseFolder(folderId: Long, folderDisplayName: String) {
        if (!hasRegularAccount() || !folderCountEnabled) return
        selectedFolderId = folderId
        selectedFolderDisplayName = folderDisplayName
        bindContent()
    }

    private fun hasRegularAccount(): Boolean = selectedAccountId != null && selectedAccountId != UnifiedAccountId

    private fun clearFolder() {
        selectedFolderId = null
        selectedFolderDisplayName = null
    }

    private fun bindContent() {
        content?.bind(
            accountSummary = if (selectedAccountId == UnifiedAccountId) {
                getString(R.string.unread_widget_unified_inbox_account_summary)
            } else {
                selectedAccountName ?: getString(R.string.unread_widget_account_summary)
            },
            canChooseFolder = hasRegularAccount(),
            folderCountEnabled = folderCountEnabled,
            folderSummary = selectedFolderDisplayName ?: getString(R.string.unread_widget_folder_summary),
        )
    }

    private fun validateWidget(): Boolean {
        selectedAccountId?.takeIf { it != UnifiedAccountId }?.let { accountId ->
            if (accountManager.findById(accountId) == null) {
                clearAccountSelection()
                bindContent()
            }
        }
        val error = when {
            selectedAccountId == null -> R.string.unread_widget_account_not_selected
            folderCountEnabled && selectedFolderId == null -> R.string.unread_widget_folder_not_selected
            else -> return true
        }
        showError(error)
        return false
    }

    private fun showError(message: Int) {
        validationNotice?.dismiss()
        content?.let { validationNotice = NativeNotice.make(it, message, NativeNotice.LENGTH_LONG).also(NativeNotice::show) }
    }

    private fun updateWidgetAndExit() {
        val accountId = selectedAccountId ?: return
        val configuration = UnreadWidgetConfiguration(appWidgetId, accountId, selectedFolderId)
        try {
            repository.saveWidgetConfiguration(configuration)
        } catch (_: UnsupportedUnreadWidgetFormatException) {
            showError(R.string.unread_widget_save_error)
            return
        }
        unreadWidgetUpdater.update(appWidgetId)
        requireActivity().apply {
            setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
            finish()
        }
    }

    companion object {
        private const val ARGUMENT_APP_WIDGET_ID = "app_widget_id"
        private const val STATE_SELECTED_ACCOUNT_UUID = "app.smallthings.email.legacy.widget.unread.selectedAccountUuid"
        private const val STATE_SELECTED_FOLDER_ID = "app.smallthings.email.legacy.widget.unread.selectedFolderId"
        private const val STATE_SELECTED_FOLDER_DISPLAY_NAME = "app.smallthings.email.legacy.widget.unread.selectedFolderDisplayName"
        private const val STATE_FOLDER_COUNT_ENABLED = "app.smallthings.email.widget.unread.folderCountEnabled"

        fun create(appWidgetId: Int) = UnreadWidgetConfigurationFragment().apply {
            arguments = Bundle().apply { putInt(ARGUMENT_APP_WIDGET_ID, appWidgetId) }
        }
    }
}

/** One retained set of controls; palette updates never replace the draft selection or row callbacks. */
internal class WidgetConfigurationView(
    context: Context,
    private var onAccountRequest: (() -> Unit)?,
    private var onFolderCountRequest: ((Boolean) -> Unit)?,
    private var onFolderRequest: (() -> Unit)?,
) : ScrollView(context), AutoCloseable {
    private val dark get() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    private val backdrop = NativeWindowBackdrop(0, dark)
    private val group = MailFormGroup(context)
    private val account = SettingsActionRow(context, AppCompatR.attr.isLightTheme)
    private val folder = SettingsActionRow(context, AppCompatR.attr.isLightTheme)
    private val toggleTitle = NativeRichTextView(context).apply { setTextAppearance(R.style.TextAppearance_Email_BodyLarge) }
    private val toggleDetail = NativeRichTextView(context).apply { setTextAppearance(R.style.TextAppearance_Email_BodyMedium) }
    private val toggle = SettingsToggleRow(
        context, toggleTitle, toggleDetail, SettingsSwitchMark(context, darkTheme = dark),
        onChanged = { value -> if (!closed && canChooseFolder) onFolderCountRequest?.invoke(value) },
    )
    private var closed = false
    private var accountSummary: String = ""
    private var folderSummary: String = ""
    private var canChooseFolder = false
    private var folderCountEnabled = false

    init {
        clipToPadding = false
        isSaveEnabled = false
        background = backdrop
        account.setEdges(true, false)
        folder.setEdges(false, true)
        listOf(account, toggle, folder).forEach { row ->
            row.filterTouchesWhenObscured = true
            group.addView(row, android.widget.LinearLayout.LayoutParams(-1, -2))
        }
        addView(group, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun bind(accountSummary: String, canChooseFolder: Boolean, folderCountEnabled: Boolean, folderSummary: String) {
        if (closed) return
        this.accountSummary = accountSummary
        this.canChooseFolder = canChooseFolder
        this.folderCountEnabled = folderCountEnabled
        this.folderSummary = folderSummary
        bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun bindAppearance() {
        if (closed) return
        val palette = NativeReaderPalette.resolve(context, dark)
        val side = account.sectionSideInset
        val gap = account.sectionGap
        setPaddingRelative(side, gap, side, gap)
        backdrop.bind(palette.background, dark)
        group.bindPalette(palette, dark)
        account.bind(context.getString(R.string.unread_widget_account_title), accountSummary, null) {
            if (!closed) onAccountRequest?.invoke()
        }
        toggleTitle.text = context.getString(R.string.unread_widget_folder_enabled_title)
        toggleDetail.text = context.getString(R.string.unread_widget_folder_enabled_summary)
        toggleTitle.setTextColor(palette.onSurface)
        toggleDetail.setTextColor(palette.onSurfaceVariant)
        toggle.bindToggle(folderCountEnabled, canChooseFolder, dark, resources.displayMetrics.density)
        folder.bind(context.getString(R.string.unread_widget_folder_title), folderSummary, null) {
            if (!closed && canChooseFolder && folderCountEnabled) onFolderRequest?.invoke()
        }
        folder.isEnabled = canChooseFolder && folderCountEnabled
    }

    override fun close() {
        if (closed) return
        closed = true
        onAccountRequest = null
        onFolderCountRequest = null
        onFolderRequest = null
        toggle.close()
    }
}
