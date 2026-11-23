package app.smallthings.email.app.common

import android.os.Bundle
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.legacy.ui.base.BaseActivity
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import app.smallthings.email.app.common.startup.StartupRouter
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider
import app.smallthings.email.core.featureflag.provider.evaluator.MultiFeatureFlagProviderEvaluator
import org.koin.android.ext.android.inject

private const val TAG = "MainActivity"

class MainActivity : BaseActivity() {

    private val startupRouter: StartupRouter by inject()
    private val featureFlagProvider: MultiFeatureFlagProviderEvaluator by inject()
    private val logger: Logger by inject()
    private var ready = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        featureFlagProvider
            .state
            .onEach { state ->
                logger.verbose(TAG) { "[feature-flag][${featureFlagProvider.metadata.name}] state = $state" }
                if (state == CatalogFeatureFlagProvider.State.Resolved) {
                    ready = true
                    startupRouter.routeToNextScreen(this@MainActivity)
                    finish()
                }
            }
            .launchIn(lifecycleScope)

        splashScreen.setKeepOnScreenCondition {
            logger.verbose(TAG) { "[feature-flag] keep on screen; ready = $ready" }
            !ready
        }
    }
}
