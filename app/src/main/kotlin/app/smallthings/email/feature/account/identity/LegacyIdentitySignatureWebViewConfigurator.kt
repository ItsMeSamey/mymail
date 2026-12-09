package app.smallthings.email.legacy.activity.account.identity

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.legacy.message.html.DisplayHtmlFactory
import app.smallthings.email.core.common.mail.html.HtmlSettingsProvider
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.WebViewConfigProvider
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.feature.mail.message.composer.signature.HtmlSignatureSanitizer

internal class LegacyIdentitySignatureWebViewConfigurator(
    private val webViewConfigProvider: WebViewConfigProvider,
    private val displayHtmlFactory: DisplayHtmlFactory,
    private val htmlSettingsProvider: HtmlSettingsProvider,
    private val htmlSignatureSanitizer: HtmlSignatureSanitizer,
) {
    companion object {
        val PREVIEW_DEBOUNCE = 300.milliseconds
    }

    fun buildWebConfig(): WebViewConfig = webViewConfigProvider.createForMessageCompose()

    fun buildSignatureHtmlPreviewText(signature: String?): String? {
        val sanitized = htmlSignatureSanitizer.sanitize(html = signature ?: return null)
        return displayHtmlFactory.create(htmlSettingsProvider.create()).wrapMessageContent(sanitized)
    }

    @OptIn(FlowPreview::class)
    fun configureWebView(
        scope: CoroutineScope,
        lifecycle: Lifecycle,
        webview: NativeMessageBodyView,
        webViewConfig: WebViewConfig = buildWebConfig(),
    ): (String?) -> Unit {
        webview.configure(webViewConfig)
        val signatureHtml = MutableStateFlow<String?>(null)

        scope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                signatureHtml
                    .debounce(PREVIEW_DEBOUNCE)
                    .filterNotNull()
                    .collect { signature ->
                        webview.displaySignature(buildSignatureHtmlPreviewText(signature).orEmpty())
                    }
            }
        }
        return { signature -> signatureHtml.value = signature }
    }
}
