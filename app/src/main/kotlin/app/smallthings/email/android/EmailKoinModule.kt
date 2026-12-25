package app.smallthings.email.android

import android.content.ComponentCallbacks2
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.android.auth.TbOAuthConfigurationFactory
import app.smallthings.email.android.dev.developmentModuleAdditions
import app.smallthings.email.android.feature.featureModule
import app.smallthings.email.android.provider.providerModule
import app.smallthings.email.android.widget.provider.MessageListWidgetProvider
import app.smallthings.email.android.widget.provider.UnreadWidgetProvider
import app.smallthings.email.android.widget.widgetModule
import app.smallthings.email.app.common.appCommonModule
import app.smallthings.email.compat.feature.widget.shortcut.LauncherShortcutActivity
import app.smallthings.email.core.common.oauth.OAuthConfigurationFactory
import app.smallthings.email.core.featureflag.inject.featureFlagModule
import app.smallthings.email.legacy.AppConfig
import app.smallthings.email.legacy.DefaultAppConfig
import app.smallthings.email.legacy.activity.MessageCompose
import org.koin.core.qualifier.named
import org.koin.dsl.module

val appModule = module {
    includes(featureFlagModule)
    includes(appCommonModule)

    includes(widgetModule)
    includes(featureModule)
    includes(providerModule)

    single(named("ClientInfoAppName")) { BuildConfig.CLIENT_INFO_APP_NAME }
    single(named("ClientInfoAppVersion")) { BuildConfig.VERSION_NAME }
    single<AppConfig> { appConfig }
    single<OAuthConfigurationFactory> { TbOAuthConfigurationFactory() }

    developmentModuleAdditions()
}

val appConfig = DefaultAppConfig(
    componentsToDisable = listOf(
        MessageCompose::class.java,
        LauncherShortcutActivity::class.java,
        UnreadWidgetProvider::class.java,
        MessageListWidgetProvider::class.java,
    ),
)

/** Share the page grain across visible windows and quick returns to Mail. */
internal class WindowGrainLifecycle(private val releaseGrain: () -> Unit) : DefaultLifecycleObserver {
    private val main = Handler(Looper.getMainLooper())
    private val releaseAfterGrace = Runnable { releaseIfHidden() }
    private var pending = false

    override fun onStart(owner: LifecycleOwner) {
        main.removeCallbacks(releaseAfterGrace)
        pending = false
    }

    override fun onStop(owner: LifecycleOwner) {
        pending = true
        main.postDelayed(releaseAfterGrace, 10_000)
    }

    fun onTrimMemory(level: Int) {
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            releaseIfHidden()
        }
    }

    fun releaseIfHidden() {
        if (!pending) return
        main.removeCallbacks(releaseAfterGrace)
        pending = false
        releaseGrain()
    }
}
