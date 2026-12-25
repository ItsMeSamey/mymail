package app.smallthings.email.core.android.common.resources

import android.content.Context
import androidx.annotation.StringRes
import app.smallthings.email.core.common.resources.StringsResourceManager
import org.koin.android.ext.koin.androidApplication
import org.koin.core.module.Module
import org.koin.dsl.module

internal val resourcesAndroidModule: Module = module {
    single<StringsResourceManager> { AndroidResourceManager(context = androidApplication()) }
}

internal class AndroidResourceManager(
    private val context: Context,
) : StringsResourceManager {
    override fun stringResource(@StringRes resourceId: Int): String = context.resources.getString(resourceId)

    override fun stringResource(@StringRes resourceId: Int, vararg formatArgs: Any?): String =
        context.resources.getString(resourceId, *formatArgs)
}
