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
import app.smallthings.email.backend.MailNativeLibrary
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
                dispatch(Input.FOLDER_RESULT) {
                    selectedFolderId = result.folderId
                    selectedFolderDisplayName = result.folderDisplayName
                }
            }
        }

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var content: WidgetConfigurationView? = null
    private var validationNotice: NativeNotice? = null
    private var selectedAccountId: AccountId? = null
    private var selectedAccountName: String? = null
    private var selectedFolderId: Long? = null
    private var selectedFolderDisplayName: String? = null

    // JNI v1 exchanges only the draft projection, event and platform observations.
    private enum class Input { ACCOUNT, ACCOUNT_RESULT, TOGGLE, FOLDER, FOLDER_RESULT, RESTORE, DONE, SAVED, LEGACY_RESTORE }
    private enum class Effect {
        IGNORE, BIND, ACCEPT_ACCOUNT, ACCEPT_FOLDER, LAUNCH_ACCOUNT, LAUNCH_FOLDER,
        NEED_ACCOUNT, NEED_FOLDER, SAVE, FINISH, SAVE_ERROR,
    }

    private var draft = 0
    private val folderCountEnabled get() = draft and 4 != 0
    private val regular get() = draft and 2 != 0

    private external fun transitionV1(state: Int, input: Int, a: Boolean, b: Boolean, c: Boolean): Int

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
            onAccountRequest = { dispatch(Input.ACCOUNT) },
            onFolderCountRequest = { dispatch(Input.TOGGLE, it) },
            onFolderRequest = { dispatch(Input.FOLDER) },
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
                        val exists = regular && accountManager.findById(checkNotNull(selectedAccountId)) != null
                        dispatch(Input.DONE, exists)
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
        val folderName = state.getString(STATE_SELECTED_FOLDER_DISPLAY_NAME)
        val input = if (state.containsKey(STATE_FOLDER_COUNT_ENABLED)) Input.RESTORE else Input.LEGACY_RESTORE
        val enabled = state.getBoolean(STATE_FOLDER_COUNT_ENABLED, folderId != null)
        dispatch(input, enabled, folderId != null, folderName != null) {
            selectedFolderId = folderId
            selectedFolderDisplayName = folderName
        }
    }

    private fun handleChooseAccount(accountId: AccountId) {
        val unified = accountId == UnifiedAccountId
        val account = if (unified) null else accountManager.findById(accountId)
        dispatch(Input.ACCOUNT_RESULT, unified, account != null, accountId == selectedAccountId) {
            selectedAccountId = accountId
            selectedAccountName = account?.profile?.name
        }
    }

    private fun dispatch(input: Input, a: Boolean = false, b: Boolean = false, c: Boolean = false, accept: () -> Unit = {}) {
        MailNativeLibrary.load()
        val plan = transitionV1(draft, input.ordinal, a, b, c)
        val effect = Effect.entries[plan ushr 4]
        val before = draft
        draft = plan and 15
        if (draft == 0) {
            selectedAccountId = null
            selectedAccountName = null
        }
        if (draft and 8 == 0) {
            selectedFolderId = null
            selectedFolderDisplayName = null
        }
        when (effect) {
            Effect.IGNORE -> Unit
            Effect.BIND -> bindContent()
            Effect.ACCEPT_ACCOUNT, Effect.ACCEPT_FOLDER -> { accept(); bindContent() }
            Effect.LAUNCH_ACCOUNT -> chooseAccountLauncher.launch(Unit)
            Effect.LAUNCH_FOLDER -> chooseFolderLauncher.launch(
                ChooseFolderResultContract.Input(accountId = checkNotNull(selectedAccountId)),
            )
            Effect.NEED_ACCOUNT -> {
                if (before != draft) bindContent()
                showError(R.string.unread_widget_account_not_selected)
            }
            Effect.NEED_FOLDER -> showError(R.string.unread_widget_folder_not_selected)
            Effect.SAVE -> save()
            Effect.FINISH -> finishWidget()
            Effect.SAVE_ERROR -> showError(R.string.unread_widget_save_error)
        }
    }

    private fun bindContent() {
        content?.bind(
            accountSummary = if (draft and 1 != 0) {
                getString(R.string.unread_widget_unified_inbox_account_summary)
            } else {
                selectedAccountName ?: getString(R.string.unread_widget_account_summary)
            },
            canChooseFolder = regular,
            folderCountEnabled = folderCountEnabled,
            folderSummary = selectedFolderDisplayName ?: getString(R.string.unread_widget_folder_summary),
        )
    }

    private fun showError(message: Int) {
        validationNotice?.dismiss()
        content?.let { validationNotice = NativeNotice.make(it, message, NativeNotice.LENGTH_LONG).also(NativeNotice::show) }
    }

    private fun save() {
        val configuration = UnreadWidgetConfiguration(appWidgetId, checkNotNull(selectedAccountId), selectedFolderId)
        val saved = try {
            repository.saveWidgetConfiguration(configuration)
            true
        } catch (_: UnsupportedUnreadWidgetFormatException) {
            false
        }
        dispatch(Input.SAVED, saved)
    }

    private fun finishWidget() {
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
            if (!closed && folderCountEnabled) onFolderRequest?.invoke()
        }
        folder.isEnabled = folderCountEnabled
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
