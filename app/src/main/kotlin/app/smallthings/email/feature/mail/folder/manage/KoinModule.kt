package app.smallthings.email.legacy.ui.managefolders

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import androidx.lifecycle.switchMap
import androidx.navigation.NavController
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.ui.folder.DisplayFolderRepository
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.display.MailDisplayFolder
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.extensions.findNavController
import app.smallthings.email.legacy.ui.navigation.bindNativeActionBarToNavigation
import app.smallthings.email.piisafe.annotation.PiiSafe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module

val manageFoldersUiModule = module {
    viewModel { ManageFoldersViewModel(folderRepository = get()) }
    single {
        FolderSettingsWriter(
            repository = get(),
            stores = get(),
            appScope = get(named("AppCoroutineScope")),
        )
    }
    viewModel {
        FolderSettingsViewModel(
            folderSettingsWriter = get(),
            messagingController = get(),
        )
    }
}

class ManageFoldersActivity : BaseActivity() {
    private lateinit var navController: NavController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setLayout(R.layout.activity_manage_folders)
        val accountUuid = intent.getStringExtra(EXTRA_ACCOUNT) ?: error("Missing Intent extra '$EXTRA_ACCOUNT'")

        initializeNavController(accountUuid)
        if (!intent.getBooleanExtra(EXTRA_SINGLE_FOLDER, false) && savedInstanceState == null && intent.hasExtra(FolderSettingsFragment.EXTRA_FOLDER_ID)) {
            val folderId = intent.getLongExtra(FolderSettingsFragment.EXTRA_FOLDER_ID, 0)
            if (folderId > 0) navController.openFolderSettings(accountUuid, folderId)
        }
    }

    private fun initializeNavController(accountUuid: String) {
        navController = findNavController(R.id.nav_host_fragment)

        val fragmentArguments = Bundle().apply {
            putString(ManageFoldersFragment.EXTRA_ACCOUNT, accountUuid)
        }
        val graph = navController.navInflater.inflate(R.navigation.navigation_manage_folders)
        if (intent.getBooleanExtra(EXTRA_SINGLE_FOLDER, false)) {
            graph.setStartDestination(R.id.folderSettingsScreen)
            fragmentArguments.putLong(FolderSettingsFragment.EXTRA_FOLDER_ID,
                intent.getLongExtra(FolderSettingsFragment.EXTRA_FOLDER_ID, 0))
        }
        navController.setGraph(graph, fragmentArguments)

        bindNativeActionBarToNavigation(navController)
    }

    override fun onSupportNavigateUp(): Boolean {
        return navController.navigateUp() || super.onSupportNavigateUp() || finishActivity()
    }

    private fun finishActivity(): Boolean {
        finish()
        return true
    }

    companion object {
        private const val EXTRA_ACCOUNT = "account"

        private const val EXTRA_SINGLE_FOLDER = "singleFolder"

        fun folderSettingsIntent(context: Context, accountId: AccountId, folderId: Long, singleFolder: Boolean = false): Intent =
            Intent(context, ManageFoldersActivity::class.java)
                .putExtra(EXTRA_ACCOUNT, accountId.toString())
                .putExtra(FolderSettingsFragment.EXTRA_FOLDER_ID, folderId)
                .putExtra(EXTRA_SINGLE_FOLDER, singleFolder)

        @JvmStatic
        fun launch(activity: Activity, accountId: AccountId) {
            val intent = Intent(activity, ManageFoldersActivity::class.java).apply {
                putExtra(EXTRA_ACCOUNT, accountId.toString())
            }
            activity.startActivity(intent)
        }
    }
}

internal sealed interface DisplayFolderLoad {
    data object Loading : DisplayFolderLoad
    data object Failed : DisplayFolderLoad
    @PiiSafe.HasPii
    data class Loaded(@get:PiiSafe.Hide val folders: List<MailDisplayFolder>) : DisplayFolderLoad
}

class ManageFoldersViewModel(
    private val folderRepository: DisplayFolderRepository,
) : ViewModel() {
    private val load = MutableLiveData(Unit)

    internal fun getFolders(accountId: AccountId): LiveData<DisplayFolderLoad> = load.switchMap {
        folderRepository.getDisplayFoldersFlow(accountId, includeHiddenFolders = true)
            .map<List<MailDisplayFolder>, DisplayFolderLoad> { DisplayFolderLoad.Loaded(it) }
            .onStart { emit(DisplayFolderLoad.Loading) }
            .catch { failure ->
                if (failure !is Exception || failure is CancellationException) throw failure
                emit(DisplayFolderLoad.Failed)
            }
            .asLiveData()
    }

    internal fun retryFolders() {
        load.value = Unit
    }
}
