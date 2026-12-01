package app.smallthings.email.app.common.appConfig

import app.smallthings.email.android.BuildConfig
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider

class AndroidPlatformConfigProvider : PlatformConfigProvider {
    // Reader QA uses release platform settings even though its launcher is debuggable.
    override val isDebug: Boolean = BuildConfig.DEBUG && BuildConfig.BUILD_TYPE != "readerUiQa"
}
