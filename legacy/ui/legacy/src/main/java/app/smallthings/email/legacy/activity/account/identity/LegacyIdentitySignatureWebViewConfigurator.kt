package app.smallthings.email.legacy.activity.account.identity

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.legacy.ui.helper.DisplayHtmlUiFactory
import app.smallthings.email.legacy.view.MessageWebView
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
import app.smallthings.email.feature.mail.message.composer.signature.configureForSignaturePreview

internal class LegacyIdentitySignatureWebViewConfigurator(
    private val webViewConfigProvider: WebViewConfigProvider,
    private val displayHtmlUiFactory: DisplayHtmlUiFactory,
    private val htmlSignatureSanitizer: HtmlSignatureSanitizer,
) {
    companion object {
        val PREVIEW_DEBOUNCE = 300.milliseconds
    }

    fun buildWebConfig(): WebViewConfig = webViewConfigProvider.createForMessageCompose()

    fun buildSignatureHtmlPreviewText(signature: String?): String? {
        val sanitized = htmlSignatureSanitizer.sanitize(html = signature ?: return null)
        return displayHtmlUiFactory.createForMessageCompose().wrapMessageContent(sanitized)
    }

    @OptIn(FlowPreview::class)
    fun configureWebView(
        scope: CoroutineScope,
        lifecycle: Lifecycle,
        webview: MessageWebView,
        webViewConfig: WebViewConfig = buildWebConfig(),
    ): (String?) -> Unit {
        webview.configureForSignaturePreview(webViewConfig)
        val signatureHtml = MutableStateFlow<String?>(null)

        scope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                signatureHtml
                    .debounce(PREVIEW_DEBOUNCE)
                    .filterNotNull()
                    .collect { signature ->
                        webview.displayHtmlContentWithInlineAttachments(
                            htmlText = buildSignatureHtmlPreviewText(signature).orEmpty(),
                            attachmentResolver = null,
                            onPageFinishedListener = {},
                        )
                    }
            }
        }
        return { signature -> signatureHtml.value = signature }
    }
}
