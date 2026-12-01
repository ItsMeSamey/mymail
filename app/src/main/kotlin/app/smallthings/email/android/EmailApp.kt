package app.smallthings.email.android

import app.smallthings.email.app.common.FeatureFlagApplication
import org.koin.core.module.Module
import smallthingz.ui.graphics.NoiseUiLifecycle

class EmailApp : FeatureFlagApplication() {

    override fun onCreate() {
        super.onCreate()
        NoiseUiLifecycle.install(this)
    }

    override fun provideAppModule(): Module = appModule
    override val appName: String = "email"
    override val appVersion: String = BuildConfig.VERSION_NAME
    override val buildType: String = BuildConfig.BUILD_TYPE
}
