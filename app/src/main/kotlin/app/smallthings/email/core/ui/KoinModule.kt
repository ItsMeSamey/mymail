package app.smallthings.email.legacy.ui

import android.app.Activity
import android.content.Context
import app.smallthings.email.compat.core.ui.nativeui.common.window.FoldableStateObserver
import app.smallthings.email.compat.legacy.message.controller.MessagingControllerMailChecker
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.message.html.DisplayHtmlFactory
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.legacy.ui.share.ShareIntentBuilder
import app.smallthings.email.core.common.mail.html.HtmlSettingsProvider
import app.smallthings.email.core.ui.format.DefaultHtmlSettingsProvider
import org.koin.dsl.module

val uiModule = module {
    factory<HtmlSettingsProvider> { DefaultHtmlSettingsProvider(themeManager = get()) }
    factory { get<DisplayHtmlFactory>().create(get<HtmlSettingsProvider>().create()) }
    single<MessagingControllerMailChecker> { get<MessagingController>() }
    factory { (context: Context) -> SizeFormatter(context.resources) }
    factory { ShareIntentBuilder(resourceProvider = get(), textPartFinder = get(), quoteDateFormatter = get()) }
    factory { (activity: Activity) ->
        FoldableStateObserver(activity = activity, logger = get())
    }
}
