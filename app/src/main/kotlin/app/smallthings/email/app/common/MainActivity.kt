package app.smallthings.email.app.common

import android.os.Bundle
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.legacy.ui.base.BaseActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import app.smallthings.email.app.common.startup.StartupRouter
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider
import app.smallthings.email.core.featureflag.provider.evaluator.MultiFeatureFlagProviderEvaluator
import org.koin.android.ext.android.inject

class MainActivity : BaseActivity() {

    private val startupRouter: StartupRouter by inject()
    private val featureFlagProvider: MultiFeatureFlagProviderEvaluator by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        var ready = false
        splashScreen.setKeepOnScreenCondition { !ready }
        lifecycleScope.launch {
            featureFlagProvider.state.first { it == CatalogFeatureFlagProvider.State.Resolved }
            ready = true
            startupRouter.routeToNextScreen(this@MainActivity)
            finish()
        }
    }
}
