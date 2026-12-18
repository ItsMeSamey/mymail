package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.feature.mail.message.export.MessageExporter
import com.eygraber.uri.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal class ConfirmedMessageExport(
    private val appScope: CoroutineScope,
    private val exporter: MessageExporter,
) {
    fun start(source: Uri, destination: Uri, onFailure: () -> Unit) {
        appScope.launch(Dispatchers.Main.immediate) {
            if (exporter.export(source, destination).isFailure) onFailure()
        }
    }
}
