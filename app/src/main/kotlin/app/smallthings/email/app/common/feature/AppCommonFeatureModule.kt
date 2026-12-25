package app.smallthings.email.app.common.feature

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.app.common.feature.account.appCommonFeatureAccountModule
import app.smallthings.email.app.common.feature.mail.appCommonFeatureMailModule
import app.smallthings.email.compat.feature.launcher.di.featureLauncherModule
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.feature.account.avatar.di.featureAccountAvatarModule
import app.smallthings.email.feature.mail.message.composer.internal.featureMessageComposerModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.dsl.module

internal val appCommonFeatureModule = module {
    includes(appCommonFeatureMailModule)
    includes(appCommonFeatureAccountModule)
    includes(featureAccountAvatarModule)
    includes(featureLauncherModule)
    includes(featureMessageComposerModule)
}

internal class LoggerLifecycleObserver(private val debugLogging: DebugLogConfigurator) : DefaultLifecycleObserver {
    override fun onStop(owner: LifecycleOwner) {
        super.onStop(owner)
        debugLogging.recordingFlush()?.let { flush ->
            owner.lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    flush()
                }
            }
        }
    }
}
