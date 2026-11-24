package app.smallthings.email.core.android.common.view

import android.content.Context
import android.webkit.WebView
import androidx.annotation.MainThread
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver
import androidx.webkit.WebViewStartUpConfig
import androidx.webkit.WebViewStartUpResult
import androidx.webkit.WebViewStartupException
import java.util.concurrent.ForkJoinPool

private var providerStartupRequested = false

/** Prepare the provider at inbox idle, or on reader attachment for a direct open. No WebView or page is retained. */
@MainThread
fun prepareWebViewProvider(context: Context) {
    if (providerStartupRequested) return
    providerStartupRequested = true
    val config = WebViewStartUpConfig.Builder(ForkJoinPool.commonPool())
        .setShouldRunUiThreadStartUpTasks(true)
        .build()
    WebViewCompat.startUpWebView(
        context.applicationContext,
        config,
        WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException> { },
    )
}

fun WebView.showInDarkMode() = setupThemeMode(darkTheme = true)
fun WebView.showInLightMode() = setupThemeMode(darkTheme = false)

private fun WebView.setupThemeMode(darkTheme: Boolean) {
    if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
        WebSettingsCompat.setAlgorithmicDarkeningAllowed(
            this.settings,
            darkTheme,
        )
    }
}
