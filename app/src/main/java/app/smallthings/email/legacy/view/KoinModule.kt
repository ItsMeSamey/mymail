package app.smallthings.email.legacy.view

import android.app.Application
import app.smallthings.email.legacy.helper.ReplyToParser
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.message.LegacyReplyActionStrategy
import app.smallthings.email.legacy.ui.helper.RelativeDateTimeFormatter
import app.smallthings.email.legacy.view.MessageWebView.OnPageFinishedListener
import kotlin.time.ExperimentalTime
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.mail.message.reader.api.strategy.ReplyActionStrategy
import org.koin.dsl.module

// The application context is not available to every Android process during attachBaseContext.
fun initializeReaderImageStore(application: Application) {
    ReaderImageStore.from(application)
}

val viewModule = module {
    single { ReaderImageStore(context = get(), settings = { get() }) }
    single { WebViewConfigProvider(themeManager = get(), generalSettingsManager = get()) }
    factory {
        @OptIn(ExperimentalTime::class)
        RelativeDateTimeFormatter(context = get(), clock = get())
    }
    factory { ReplyToParser() }
    factory<ReplyActionStrategy<LegacyAccount, Message>> {
        LegacyReplyActionStrategy(
            replyRoParser = get(),
        )
    }
    factory { (attachmentResolver: AttachmentResolver?, onPageFinishedListener: OnPageFinishedListener?) ->
        LegacyMailWebViewClient(clipboardManager = get(), attachmentResolver, onPageFinishedListener)
    }
    factory { WebViewClientFactory() }
    factory { UserInputEmailAddressParser() }
}
