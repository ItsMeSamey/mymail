package app.smallthings.email.legacy.ui.settings.account

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.EditText
import androidx.appcompat.R as AppCompatR
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import androidx.preference.PreferenceDialogFragmentCompat
import app.smallthings.email.android.R as BaseR
import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeErrorColor
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository
import app.smallthings.email.legacy.ui.settings.account.FolderListPreference.Companion.AUTOMATIC_PREFIX
import app.smallthings.email.legacy.ui.settings.account.FolderListPreference.Companion.MANUAL_PREFIX
import app.smallthings.email.legacy.ui.settings.account.FolderListPreference.Companion.PENDING_IMPORTED_FOLDER_VALUE
import app.smallthings.email.piisafe.annotation.PiiSafe
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.fold
import org.smallthingz.ui.MailFormEditor

/** AccountSettingsDataStore remains the only persistence path for accepted names. */
class AccountNameDialogFragment : PreferenceDialogFragmentCompat() {
    private val accountName: AccountNamePreference get() = preference as AccountNamePreference
    private var editor: EditText? = null
    private var acceptedName: String? = null
    private var owner: PortableDialogWindow? = null
    private var disposeContent: (() -> Unit)? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val preference = accountName
        val title = (preference.dialogTitle ?: preference.title).toString()
        val acceptLabel = preference.positiveButtonText?.toString() ?: getString(BaseR.string.okay_action)
        val cancelLabel = preference.negativeButtonText?.toString() ?: getString(BaseR.string.cancel_action)
        val activity = requireActivity()
        val draft = savedInstanceState?.getString(STATE_DRAFT) ?: preference.text.orEmpty()
        val input = EditText(activity).apply {
            id = android.R.id.edit
            preference.configureEditor(this)
            setText(draft)
            setSelection(
                (savedInstanceState?.getInt(STATE_SELECTION_START) ?: draft.length).coerceIn(0, length()),
                (savedInstanceState?.getInt(STATE_SELECTION_END) ?: draft.length).coerceIn(0, length()),
            )
        }
        editor = input
        acceptedName = null
        val field = MailFormEditor(activity, title, input, android.R.style.TextAppearance_Material_Caption,
            android.R.style.TextAppearance_Material_Body1)
        fun valid(): Boolean {
            val error = preference.validationError(input.text)
            field.setError(error)
            return input === editor && preference.isEnabled && error == null
        }
        fun bindAppearance() {
            field.bindPalette(activity.nativeReaderPalette(), activity.nativeErrorColor())
            owner?.setPrimaryEnabled(valid())
        }
        val window = PortableDialogWindow(activity, activity.window, title, "", cancelLabel, acceptLabel, AppCompatR.attr.isLightTheme,
            takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = SheetContentSlots.withWindowActions(field, ::bindAppearance, ::valid),
        ) { decision ->
            val current = dialog
            if (current != null && current === owner?.dialog && decision == SheetDecision.PRIMARY && valid() && acceptedName == null) {
                acceptedName = input.text.toString()
                onClick(current, DialogInterface.BUTTON_POSITIVE)
            }
        }
        owner = window
        window.useEditorBackPriority()
        window.setOwnerResumed(isResumed)
        val dialog = window.dialog
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onClick(dialog, DialogInterface.BUTTON_NEGATIVE)
        val watcher = input.doAfterTextChanged { window.setPrimaryEnabled(valid()) }
        bindAppearance()
        var focusObserver: ViewTreeObserver? = null
        val showKeyboard = object : ViewTreeObserver.OnWindowFocusChangeListener {
            override fun onWindowFocusChanged(focused: Boolean) {
                if (!focused || input !== editor) return
                focusObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
                focusObserver = null
                input.requestFocus()
                ViewCompat.getWindowInsetsController(input)?.show(WindowInsetsCompat.Type.ime())
            }
        }
        input.doOnAttach {
            focusObserver = input.viewTreeObserver.also { it.addOnWindowFocusChangeListener(showKeyboard) }
            if (input.hasWindowFocus()) showKeyboard.onWindowFocusChanged(true) else input.requestFocus()
        }
        disposeContent = {
            focusObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(showKeyboard)
            input.removeTextChangedListener(watcher)
            window.close()
            owner = null
        }
        return dialog
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        editor?.let { input ->
            outState.putString(STATE_DRAFT, input.text.toString())
            outState.putInt(STATE_SELECTION_START, input.selectionStart)
            outState.putInt(STATE_SELECTION_END, input.selectionEnd)
        }
    }

    override fun onDialogClosed(positiveResult: Boolean) {
        val name = acceptedName.takeIf { positiveResult }
        acceptedName = null
        if (name != null && accountName.callChangeListener(name)) accountName.text = name
    }

    override fun onDestroyView() {
        disposeContent?.invoke()
        disposeContent = null
        editor = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        owner?.setOwnerResumed(true)
    }

    override fun onPause() {
        owner?.setOwnerResumed(false)
        super.onPause()
    }

    private companion object {
        const val STATE_DRAFT = "accountNameDraft"
        const val STATE_SELECTION_START = "accountNameSelectionStart"
        const val STATE_SELECTION_END = "accountNameSelectionEnd"
    }
}

class AccountSettingsViewModel(
    private val accountManager: LegacyAccountManager,
    private val remoteFolderQueryRepository: RemoteFolderQueryRepository,
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    val accounts = accountManager.observeAll().asLiveData()
    private var accountId: AccountId? = null
    private var accountObservation: Job? = null
    private var accountLiveData = MutableLiveData<LegacyAccount?>()
    private val folderState = MutableStateFlow<RemoteFolderLoadState>(RemoteFolderLoadState.Loading)
    private val folders = folderState.asStateFlow()
    private var folderAccountId: AccountId? = null
    private var folderLoad: Job? = null

    fun getAccount(accountId: AccountId): LiveData<LegacyAccount?> {
        if (this.accountId != accountId) {
            this.accountId = accountId
            accountObservation?.cancel()
            val requestedAccount = MutableLiveData<LegacyAccount?>()
            accountLiveData = requestedAccount
            accountObservation = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                accountManager.observeById(accountId).collect { account ->
                    requestedAccount.value = account
                }
            }
        }

        return accountLiveData
    }

    /**
     * Returns the cached [LegacyAccount] if possible. Otherwise does a blocking load because
     * `PreferenceFragmentCompat` doesn't support asynchronous preference loading.
     */
    fun getAccountBlocking(accountId: AccountId): LegacyAccount {
        return accountLiveData.value?.takeIf { it.id == accountId }
            ?: accountManager.findById(accountId)
            ?: error("Account $accountId not found")
    }

    internal fun openFolders(accountId: AccountId): StateFlow<RemoteFolderLoadState> {
        folderLoad?.cancel()
        folderAccountId = accountId
        loadFolders(accountId)
        return folders
    }

    internal fun retryFolders(accountId: AccountId) {
        if (folderAccountId == accountId && folderState.value == RemoteFolderLoadState.Failed) {
            loadFolders(accountId)
        }
    }

    private fun loadFolders(accountId: AccountId) {
        folderState.value = RemoteFolderLoadState.Loading
        folderLoad = viewModelScope.launch {
            val nextState = withContext(backgroundDispatcher) {
                try {
                    remoteFolderQueryRepository.getAllByAccountId(accountId).fold(
                        onSuccess = { folders ->
                            val sorted = folders.sortedWith(
                                compareByDescending<RemoteFolder> { it.type == FolderType.INBOX }
                                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                            )
                            val automatic = FolderRoleBackend.preview(sorted) { it.type }
                            RemoteFolderLoadState.Loaded(RemoteFolderInfo(sorted, automatic))
                        },
                        onFailure = { RemoteFolderLoadState.Failed },
                    )
                } catch (_: MessagingException) {
                    RemoteFolderLoadState.Failed
                }
            }
            if (folderAccountId == accountId) folderState.value = nextState
        }
    }

}

internal sealed interface RemoteFolderLoadState {
    data object Loading : RemoteFolderLoadState
    data object Failed : RemoteFolderLoadState
    @PiiSafe.HasPii
    data class Loaded(val info: RemoteFolderInfo) : RemoteFolderLoadState
}

@PiiSafe.HasPii
data class RemoteFolderInfo(
    @get:PiiSafe.Hide
    val folders: List<RemoteFolder>,
    @get:PiiSafe.Hide
    val automaticSpecialFolders: Map<FolderType, RemoteFolder?>,
)

/** Keep the selected assignment while search temporarily hides the editor. */
internal class FolderAssignments(private val canAssign: Boolean, expanded: Boolean, role: Role) {
    enum class Role { Archive, Drafts, Sent, Spam, Trash }
    enum class Load { Loading, Failed, Ready, Empty, NoMatches }
    enum class Status {
        Hidden, BothFailed, ChoicesFailed, ListFailed, Loading, Empty, NoMatches;

        fun retryChoices() = this == BothFailed || this == ChoicesFailed
        fun retryList() = this == BothFailed || this == ListFailed
    }
    enum class Summary { Hidden, Pending, None, Entry, Automatic, AutomaticFolder, Unavailable }

    var shown = true
    var expanded = canAssign && expanded
        private set
    var role = role
        private set
    val disclosureVisible get() = shown && canAssign
    val editing get() = shown && expanded
    private var choices = Load.Loading
    private var list = Load.Ready

    fun load(choices: Load, list: Load) {
        this.choices = choices
        this.list = list
    }

    fun toggle() {
        if (disclosureVisible) expanded = !expanded
    }

    fun selectRole(role: Role) {
        if (editing) this.role = role
    }

    val status: Status
        get() = when {
            shown && choices == Load.Failed && list == Load.Failed -> Status.BothFailed
            shown && choices == Load.Failed -> Status.ChoicesFailed
            list == Load.Failed -> Status.ListFailed
            (shown && choices == Load.Loading) || list == Load.Loading -> Status.Loading
            list == Load.Empty -> Status.Empty
            list == Load.NoMatches -> Status.NoMatches
            else -> Status.Hidden
        }

    class Options(ids: LongArray, loaded: Boolean, special: Boolean, automatic: Long?, stored: String?, enabled: Boolean) {
        companion object {
            const val AUTOMATIC = -2
            const val NONE = -1
        }

        private val offset = if (special) 2 else 1
        val size = if (loaded) ids.size + offset else 0
        fun source(row: Int) = row - offset

        val selected: Int
        val summary: Summary
        val summaryFolder: Int

        init {
            val key = stored.orEmpty()
            val suffix = key.substringAfter('|', "")
            // Match canonical persisted IDs only. A stale ID must not select a replacement.
            val id = suffix.toLongOrNull()?.takeIf { it.toString() == suffix }
            val auto = key.startsWith(AUTOMATIC_PREFIX) && (suffix.isEmpty() || id != null)
            val index = if (loaded && id != null) ids.lastIndexOf(id) else -1
            summaryFolder = if (auto) index else -1
            selected = when {
                !loaded -> -1
                auto && special && id == automatic -> 0
                key == MANUAL_PREFIX -> offset - 1
                key.startsWith(MANUAL_PREFIX) && index >= 0 -> offset + index
                else -> -1
            }
            summary = when {
                key.isEmpty() -> Summary.Hidden
                key == PENDING_IMPORTED_FOLDER_VALUE -> Summary.Pending
                key == MANUAL_PREFIX -> Summary.None
                selected >= 0 -> Summary.Entry
                summaryFolder >= 0 -> Summary.AutomaticFolder
                auto -> Summary.Automatic
                enabled -> Summary.Unavailable
                else -> Summary.Hidden
            }
        }
    }
}
