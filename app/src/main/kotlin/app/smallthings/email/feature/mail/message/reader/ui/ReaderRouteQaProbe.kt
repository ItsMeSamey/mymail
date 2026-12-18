package app.smallthings.email.legacy.ui.messageview

import androidx.annotation.MainThread
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.android.common.view.ReaderQaObserver

/** Opt-in entry point for the companion instrumentation inside the isolated visual app. */
object ReaderRouteQaProbe {
    @JvmStatic
    @MainThread
    fun observe(observer: ReaderQaObserver?) = ReaderOpenQaTrace.observeForQa(observer)

    @JvmStatic
    @MainThread
    fun select(selection: Any?) = ReaderOpenQaTrace.setSelectionForQa(selection)
}
