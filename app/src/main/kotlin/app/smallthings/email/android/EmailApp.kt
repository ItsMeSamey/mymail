package app.smallthings.email.android

import androidx.lifecycle.ProcessLifecycleOwner
import app.smallthings.email.app.common.FeatureFlagApplication
import org.koin.core.module.Module
import org.smallthingz.ui.NativeWindowBackdrop

class EmailApp : FeatureFlagApplication() {

    private val windowGrain = WindowGrainLifecycle { NativeWindowBackdrop.releaseHiddenGrain() }

    override fun onCreate() {
        super.onCreate()
        ProcessLifecycleOwner.get().lifecycle.addObserver(windowGrain)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        windowGrain.onTrimMemory(level)
    }

    @Deprecated("Legacy Android memory callback")
    override fun onLowMemory() {
        super.onLowMemory()
        windowGrain.releaseIfHidden()
    }

    override fun provideAppModule(): Module = appModule
    override val appName: String = "email"
    override val appVersion: String = BuildConfig.VERSION_NAME
    override val buildType: String = BuildConfig.BUILD_TYPE
}
