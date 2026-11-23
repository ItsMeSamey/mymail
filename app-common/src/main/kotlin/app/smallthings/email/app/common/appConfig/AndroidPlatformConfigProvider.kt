package app.smallthings.email.app.common.appConfig

import app.smallthings.email.app.common.BuildConfig
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider

class AndroidPlatformConfigProvider : PlatformConfigProvider {
    override val isDebug: Boolean = BuildConfig.DEBUG
}
