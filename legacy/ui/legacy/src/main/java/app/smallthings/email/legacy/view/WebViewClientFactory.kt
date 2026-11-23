package app.smallthings.email.legacy.view

import android.webkit.WebViewClient
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.view.MessageWebView.OnPageFinishedListener
import org.koin.core.parameter.parametersOf
import org.koin.java.KoinJavaComponent.getKoin

internal class WebViewClientFactory {
    fun create(
        attachmentResolver: AttachmentResolver?,
        onPageFinishedListener: OnPageFinishedListener?,
    ): WebViewClient {
        return getKoin().get(LegacyMailWebViewClient::class) { parametersOf(attachmentResolver, onPageFinishedListener) }
    }
}
