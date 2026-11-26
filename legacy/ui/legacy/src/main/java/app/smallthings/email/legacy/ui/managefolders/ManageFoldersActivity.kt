package app.smallthings.email.legacy.ui.managefolders

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.navigation.NavController
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.extensions.findNavController
import app.smallthings.email.legacy.ui.navigation.bindNativeActionBarToNavigation

class ManageFoldersActivity : BaseActivity() {
    private lateinit var navController: NavController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setLayout(R.layout.activity_manage_folders)
        val accountUuid = intent.getStringExtra(EXTRA_ACCOUNT) ?: error("Missing Intent extra '$EXTRA_ACCOUNT'")

        initializeNavController(accountUuid)
        if (savedInstanceState == null && intent.hasExtra(FolderSettingsFragment.EXTRA_FOLDER_ID)) {
            val folderId = intent.getLongExtra(FolderSettingsFragment.EXTRA_FOLDER_ID, 0)
            if (folderId > 0) navController.openFolderSettings(accountUuid, folderId)
        }
    }

    private fun initializeNavController(accountUuid: String) {
        navController = findNavController(R.id.nav_host_fragment)

        val fragmentArguments = Bundle().apply {
            putString(ManageFoldersFragment.EXTRA_ACCOUNT, accountUuid)
        }
        navController.setGraph(R.navigation.navigation_manage_folders, fragmentArguments)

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

        fun folderSettingsIntent(context: Context, accountId: AccountId, folderId: Long): Intent =
            Intent(context, ManageFoldersActivity::class.java)
                .putExtra(EXTRA_ACCOUNT, accountId.toString())
                .putExtra(FolderSettingsFragment.EXTRA_FOLDER_ID, folderId)

        @JvmStatic
        fun launch(activity: Activity, accountId: AccountId) {
            val intent = Intent(activity, ManageFoldersActivity::class.java).apply {
                putExtra(EXTRA_ACCOUNT, accountId.toString())
            }
            activity.startActivity(intent)
        }
    }
}
