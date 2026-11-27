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
import java.lang.ref.WeakReference
import java.util.concurrent.ForkJoinPool

private val providerStartup = ReaderProviderStartup()

/** Start the portions of process-wide WebView startup that WebKit can perform off the UI thread. */
@MainThread
fun prepareReaderWebViewBackgroundTasks(context: Context) {
    providerStartup.requestBackgroundTasks {
        startProvider(context.applicationContext, runUiTasks = false)
    }
}

/** Complete startup at inbox idle, or on reader attachment for a direct open. */
@MainThread
fun prepareWebViewProvider(context: Context, onReady: (() -> Unit)? = null) {
    requestProvider(context, onReady?.let { ready -> { success -> if (success) ready() } })
}

/** The listener must use the owner argument rather than capture the activity. Cancel on main. */
@MainThread
fun <T : Any> observeReaderWebViewProvider(
    context: Context,
    owner: T,
    onComplete: (T, Boolean) -> Unit,
): () -> Unit = requestProvider(context, weakProviderListener(WeakReference(owner), onComplete))

private fun requestProvider(context: Context, callback: ((Boolean) -> Unit)?): () -> Unit {
    if (providerStartup.ready) ReaderOpenQaTrace.markContext("provider-already-ready")
    val application = context.applicationContext
    return providerStartup.request(callback) { finish -> startProvider(application, runUiTasks = true, finish = finish) }
}

private fun startProvider(context: Context, runUiTasks: Boolean, finish: ((Boolean) -> Unit)? = null) {
    val trace = ReaderOpenQaTrace.contextTrace()
    trace?.mark(if (runUiTasks) "provider-start" else "provider-background-start")
    val config = WebViewStartUpConfig.Builder(ForkJoinPool.commonPool())
        .setShouldRunUiThreadStartUpTasks(runUiTasks)
        .build()
    WebViewCompat.startUpWebView(
        context.applicationContext,
        config,
        object : WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException> {
            override fun onResult(result: WebViewStartUpResult) {
                Handler(Looper.getMainLooper()).post {
                    trace?.mark(if (runUiTasks) "provider-ready" else "provider-background-ready")
                    finish?.invoke(true)
                }
            }

            override fun onError(error: WebViewStartupException) {
                Handler(Looper.getMainLooper()).post {
                    trace?.mark(if (runUiTasks) "provider-error" else "provider-background-error")
                    finish?.invoke(false)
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
