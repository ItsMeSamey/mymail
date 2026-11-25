package app.smallthings.email.core.android.common.view

import android.content.Context
import android.os.Handler
import android.os.Looper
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
private var providerReady = false
private var pendingReady: (() -> Unit)? = null

/** Prepare the provider at inbox idle, or on reader attachment for a direct open. No WebView or page is retained. */
@MainThread
fun prepareWebViewProvider(context: Context, onReady: (() -> Unit)? = null) {
    if (providerReady) {
        ReaderOpenQaTrace.markContext("provider-already-ready")
        onReady?.invoke()
        return
    }
    if (onReady != null) pendingReady = onReady
    if (providerStartupRequested) return
    providerStartupRequested = true
    val trace = ReaderOpenQaTrace.contextTrace()
    trace?.mark("provider-start")
    val config = WebViewStartUpConfig.Builder(ForkJoinPool.commonPool())
        .setShouldRunUiThreadStartUpTasks(true)
        .build()
    WebViewCompat.startUpWebView(
        context.applicationContext,
        config,
        object : WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException> {
            override fun onResult(result: WebViewStartUpResult) {
                Handler(Looper.getMainLooper()).post {
                    providerReady = true
                    trace?.mark("provider-ready")
                    val callback = pendingReady
                    pendingReady = null
                    callback?.invoke()
                }
            }

            override fun onError(error: WebViewStartupException) {
                Handler(Looper.getMainLooper()).post {
                    providerStartupRequested = false
                    trace?.mark("provider-error")
                    pendingReady = null
                }
            }
        },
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
