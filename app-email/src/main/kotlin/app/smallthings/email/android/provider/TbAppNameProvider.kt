package app.smallthings.email.android.provider

import android.content.Context
import app.smallthings.email.legacy.preferences.FilePrefixProvider
import app.smallthings.email.android.R
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.common.provider.BrandNameProvider

internal class TbAppNameProvider(
    context: Context,
) : AppNameProvider, BrandNameProvider, FilePrefixProvider {
    override val appName: String by lazy {
        context.getString(R.string.app_name)
    }

    override val brandName: String by lazy {
        context.getString(R.string.brand_name)
    }

    override val filePrefix: String = "email"
}
