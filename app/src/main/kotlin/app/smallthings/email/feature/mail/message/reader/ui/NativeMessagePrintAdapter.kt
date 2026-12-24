package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.view.ReaderImageResolver
import app.smallthings.email.legacy.view.ExtendedMessageDocument
import app.smallthings.email.legacy.view.ExtendedMessageView
import app.smallthings.email.core.android.webkit.WebViewConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Print and display use the same inert HTML and image consent policy. */
internal class NativeMessagePrintAdapter(
    private val context: Context,
    private val name: String,
    private val html: String,
    private val attachments: AttachmentResolver?,
    private val remote: ReaderImageResolver?,
) : PrintDocumentAdapter() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var layoutJob: Job? = null
    private var extendedView: ExtendedMessageView? = null
    private var extendedPrinter: PrintDocumentAdapter? = null

    override fun onLayout(oldAttributes: PrintAttributes?, newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal, callback: LayoutResultCallback, extras: Bundle?) {
        layoutJob?.cancel()
        extendedPrinter?.let {
            it.onLayout(oldAttributes, newAttributes, cancellationSignal, callback, extras)
            return
        }
        extendedView?.retireDocument()
        extendedView = null
        val job = scope.launch {
            try {
                val document = withContext(Dispatchers.Default) {
                    ExtendedMessageDocument.prepare(html) { ensureActive() }
                }
                ensureActive()
                if (cancellationSignal.isCanceled) throw CancellationException()
                suspendCancellableCoroutine<Unit> { ready ->
                    val view = ExtendedMessageView(context, document, WebViewConfig(false, true, 100),
                        attachments, remote, remote != null, {}, {}, forPrint = true) { error ->
                        if (ready.isActive) {
                            if (error == null) ready.resume(Unit) else ready.resumeWithException(error)
                        }
                    }
                    extendedView = view
                    ready.invokeOnCancellation {
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            if (extendedView === view && extendedPrinter == null) {
                                extendedView = null
                                view.retireDocument()
                            }
                        }
                    }
                    view.loadDocument()
                }
                ensureActive()
                if (cancellationSignal.isCanceled) throw CancellationException()
                val printer = checkNotNull(extendedView).createPrintDocumentAdapter(name)
                extendedPrinter = printer
                printer.onStart()
                printer.onLayout(oldAttributes, newAttributes, cancellationSignal, callback, extras)
            } catch (_: CancellationException) {
                callback.onLayoutCancelled()
            } catch (failure: Exception) {
                callback.onLayoutFailed(failure.localizedMessage)
            }
        }
        layoutJob = job
        cancellationSignal.setOnCancelListener { job.cancel() }
    }

    override fun onWrite(pages: Array<out PageRange>, destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal, callback: WriteResultCallback) {
        extendedPrinter?.let {
            it.onWrite(pages, destination, cancellationSignal, callback)
            return
        }
        if (cancellationSignal.isCanceled) callback.onWriteCancelled() else callback.onWriteFailed(null)
    }

    override fun onFinish() {
        scope.cancel()
        remote?.retire()
        extendedPrinter?.onFinish()
        extendedPrinter = null
        extendedView?.retireDocument()
        extendedView = null
        super.onFinish()
    }
}
