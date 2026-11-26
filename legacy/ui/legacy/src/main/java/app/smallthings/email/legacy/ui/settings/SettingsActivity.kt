package app.smallthings.email.legacy.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.navigation.NavController
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.extensions.findNavController
import app.smallthings.email.legacy.ui.navigation.bindNativeActionBarToNavigation

class SettingsActivity : BaseActivity() {
    private lateinit var navController: NavController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setLayout(R.layout.activity_settings)

        initializeActionBar()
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
    }
}
