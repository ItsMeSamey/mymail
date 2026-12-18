package app.smallthings.email.compat.feature.launcher

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import app.smallthings.email.compat.feature.launcher.navigation.FeatureLauncherNavHost
import app.smallthings.email.compat.feature.launcher.ui.installLauncherInsets
import app.smallthings.email.legacy.ui.base.BaseActivity

class FeatureLauncherActivity : BaseActivity() {

    private lateinit var navigationHost: app.smallthings.email.core.ui.navigation.NativeNavigationHost

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val host = FeatureLauncherNavHost(this, savedInstanceState?.getBundle("email.navigation"))
        if (host == null) {
            finish()
            return
        }
        navigationHost = host
        navigationHost.installLauncherInsets()
        setContentView(navigationHost)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::navigationHost.isInitialized) {
            outState.putBundle("email.navigation", navigationHost.saveState())
        }
        super.onSaveInstanceState(outState)
    }

    companion object {
        internal const val EXTRA_INITIAL_CLIENT_PROFILE = "initialClientProfile"

        internal fun reviewClientProfile(context: Context, target: FeatureLauncherTarget.AccountClientIdentity, profile: String) {
            context.startActivity(getIntent(context, target).putExtra(EXTRA_INITIAL_CLIENT_PROFILE, profile))
        }

        @JvmStatic
        fun launch(context: Context, target: FeatureLauncherTarget) {
            val intent = getIntent(context, target)
            context.startActivity(intent)
        }

        @JvmStatic
        fun launch(context: Context, target: FeatureLauncherTarget, launcher: ActivityResultLauncher<Intent>) {
            val intent = getIntent(context, target)
            launcher.launch(intent)
        }

        @JvmStatic
        fun getIntent(context: Context, target: FeatureLauncherTarget): Intent {
            return Intent(context, FeatureLauncherActivity::class.java).apply {
                data = target.deepLinkUri
                if (target.flags != null) {
                    flags = target.flags
                }
            }
        }
    }
}
