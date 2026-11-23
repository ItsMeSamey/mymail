package app.smallthings.email.legacy.message.html

import app.smallthings.email.core.common.inject.getList
import org.koin.dsl.module

val htmlModule = module {
    factory {
        HtmlProcessorFactory(
            featureFlagProvider = get(),
            cssClassNameProvider = get(),
            displayHtmlFactory = get(),
        )
    }
    factory {
        DisplayHtmlFactory(
            cssClassNameProvider = get(),
            cssStyleProviders = getList(),
        )
    }
}
