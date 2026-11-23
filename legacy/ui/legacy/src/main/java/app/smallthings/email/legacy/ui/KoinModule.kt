package app.smallthings.email.legacy.ui

import android.app.Activity
import android.content.Context
import app.smallthings.email.compat.core.ui.nativeui.common.window.FoldableStateObserver
import app.smallthings.email.compat.legacy.message.controller.MessagingControllerMailChecker
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.ui.helper.DisplayHtmlUiFactory
import app.smallthings.email.legacy.ui.helper.SizeFormatter
import app.smallthings.email.legacy.ui.messagelist.LegacyMessageListFragment
import app.smallthings.email.legacy.ui.messagelist.MessageListFragmentBridgeContract
import app.smallthings.email.legacy.ui.messageview.LinkTextHandler
import app.smallthings.email.legacy.ui.share.ShareIntentBuilder
import app.smallthings.email.core.common.inject.getList
import org.koin.core.qualifier.named
import org.koin.dsl.module

val uiModule = module {
    factory {
        DisplayHtmlUiFactory(
            cssClassNameProvider = get(),
            cssStyleProviders = getList(),
            messageReaderHtmlSettingsProvider = get(),
            messageComposerHtmlSettingsProvider = get(),
        )
    }
    single<MessagingControllerMailChecker> { get<MessagingController>() }
    factory(named("MessageView")) { get<DisplayHtmlUiFactory>().createForMessageView() }
    factory { (context: Context) -> SizeFormatter(context.resources) }
    factory { ShareIntentBuilder(resourceProvider = get(), textPartFinder = get(), quoteDateFormatter = get()) }
    factory { LinkTextHandler(context = get(), clipboardManager = get()) }
    factory { (activity: Activity) ->
        FoldableStateObserver(activity = activity, logger = get())
    }
    factory<MessageListFragmentBridgeContract.Factory> { LegacyMessageListFragment.Factory }
}
