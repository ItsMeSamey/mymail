package app.smallthings.email.legacy.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.navigation.NavController
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.extensions.findNavController
import app.smallthings.email.legacy.ui.navigation.bindNativeActionBarToNavigation

class SettingsActivity : BaseActivity() {
    private lateinit var navController: NavController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setLayout(R.layout.activity_settings)

        initializeActionBar()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (!intent.getBooleanExtra(REVEAL_LANGUAGE, false)) return
        intent.removeExtra(REVEAL_LANGUAGE)
        navController.popBackStack(R.id.settingsListScreen, false)
        navController.getBackStackEntry(R.id.settingsListScreen).savedStateHandle[REVEAL_LANGUAGE] = true
    }

    private fun initializeActionBar() {
        navController = findNavController(R.id.nav_host_fragment)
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
        @JvmStatic
        fun launch(activity: Activity) {
            activity.startActivity(getIntent(activity))
        }

        internal fun getIntent(context: Context): Intent = Intent(context, SettingsActivity::class.java)

        internal const val REVEAL_LANGUAGE = "reveal_language"

        internal fun getLanguageIntent(context: Context): Intent = getIntent(context)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(REVEAL_LANGUAGE, true)
    }
}
