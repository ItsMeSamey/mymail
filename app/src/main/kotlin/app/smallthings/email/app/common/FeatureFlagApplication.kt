package app.smallthings.email.app.common

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import app.smallthings.email.core.featureflag.provider.context.FeatureFlagContext
import app.smallthings.email.core.featureflag.provider.evaluator.MultiFeatureFlagProviderEvaluator
import org.koin.android.ext.android.inject

private const val TAG = "FeatureFlagApplication"

abstract class FeatureFlagApplication : BaseApplication() {
    protected abstract val appName: String

    /**
     * The build type of the app, `BuildConfig.BUILD_TYPE` from the app module.
     *
     * Don't use the `BuildConfig` of a library module. Libraries only have `debug` and `release`, so the `daily` and
     * `beta` apps would get the `release` feature flags.
     */
    protected abstract val buildType: String
    private val evaluator: MultiFeatureFlagProviderEvaluator by inject()

    private val featureFlagScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main +
            CoroutineExceptionHandler { _, throwable ->
                logger.error(tag = TAG, throwable = throwable) { "[feature-flag] Failed to initialize Feature flags" }
            },
    )

    override fun onCreate() {
        super.onCreate()
        featureFlagScope.launch {
            evaluator.initialize(FeatureFlagContext(appName, featureFlagBuildType(buildType)))
        }
    }
}
