package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.pdf.PrintedPdfDocument
import android.view.View.MeasureSpec
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.view.ReaderImageResolver
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.smallthingz.blitz.EmailHtmlView
import org.smallthingz.blitz.MessageBodyView
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Print uses CSS pixels at 96 dpi. PrintedPdfDocument exposes its content box in points. */
internal class NativeMessagePrintAdapter(
    private val context: Context,
    private val name: String,
    private val html: String,
    private val attachments: AttachmentResolver?,
    private val remote: ReaderImageResolver?,
) : PrintDocumentAdapter() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var layoutJob: Job? = null
    private var sheet: Sheet? = null
    private class Sheet(val attributes: PrintAttributes, val view: EmailHtmlView, val scale: Float,
        val height: Int, val pages: Int)

    override fun onLayout(oldAttributes: PrintAttributes?, newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal, callback: LayoutResultCallback, extras: Bundle?) {
        layoutJob?.cancel()
        sheet = null
        val job = scope.launch {
            try {
                val bounds = PrintedPdfDocument(context, newAttributes).useDocument { it.pageContentRect }
                require(bounds.width() > 0 && bounds.height() > 0)
                val scale = 72f / (96f * context.resources.displayMetrics.density)
                val width = (bounds.width() / scale).roundToInt().coerceAtLeast(1)
                val height = (bounds.height() / scale).toInt().coerceAtLeast(1)
                val content = runInterruptible(Dispatchers.IO) {
                    MessageBodyView.prepareForPrint(context, html, width, height, { src ->
                        Uri.parse(src).schemeSpecificPart?.let { attachments?.getAttachmentUriForContentId(it) }
                            ?.let { context.contentResolver.openInputStream(it) }
                    }, remote?.let { MessageBodyView.ImageProvider(it::openNativePicture) })
                }
                ensureActive()
                if (cancellationSignal.isCanceled) throw CancellationException()
                val view = EmailHtmlView(context).apply {
                    content.applyTo(this)
                    measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
                    layout(0, 0, measuredWidth, measuredHeight)
                }
                val count = ceil(view.height.toDouble() / height).toInt().coerceAtLeast(1)
                sheet = Sheet(newAttributes, view, scale, height, count)
                callback.onLayoutFinished(PrintDocumentInfo.Builder(name).setPageCount(count)
                    .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), newAttributes != oldAttributes)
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
        val layout = sheet ?: return callback.onWriteFailed(null)
        val job = scope.launch {
            try {
                val ranges = mutableListOf<PageRange>()
                PrintedPdfDocument(context, layout.attributes).useDocument { pdf ->
                    for (n in 0 until layout.pages) {
                        if (cancellationSignal.isCanceled) throw CancellationException()
                        if (pages.none { n in it.start..it.end }) continue
                        val page = pdf.startPage(n)
                        try {
                            page.canvas.apply {
                                drawColor(Color.WHITE)
                                scale(layout.scale, layout.scale)
                                translate(0f, -n.toFloat() * layout.height)
                                layout.view.draw(this)
                            }
                        } finally { pdf.finishPage(page) }
                        val prior = ranges.lastOrNull()
                        if (prior != null && prior.end == n - 1) ranges[ranges.lastIndex] = PageRange(prior.start, n)
                        else ranges += PageRange(n, n)
                        kotlinx.coroutines.yield()
                    }
                    runInterruptible(Dispatchers.IO) {
                        ParcelFileDescriptor.AutoCloseOutputStream(destination).use(pdf::writeTo)
                    }
                }
                callback.onWriteFinished(ranges.toTypedArray())
            } catch (_: CancellationException) {
                callback.onWriteCancelled()
            } catch (failure: Exception) {
                callback.onWriteFailed(failure.localizedMessage)
            }
        }
        cancellationSignal.setOnCancelListener { job.cancel() }
    }

    private inline fun <T> PrintedPdfDocument.useDocument(block: (PrintedPdfDocument) -> T): T =
        try { block(this) } finally { close() }

    override fun onFinish() {
        scope.cancel()
        sheet = null
        remote?.retire()
        super.onFinish()
    }
}
