package app.smallthings.email.compat.feature.migration.qrcode.settings

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import app.smallthings.email.compat.feature.migration.qrcode.domain.usecase.authority

/**
 * Used to expose account information read from QR codes via a content URI to the settings import code.
 */
class QrCodeSettingsFileProvider : FileProvider()


/** Retires only a settings file created by this application's QR scanner. */
fun releaseQrCodeSettingsFile(context: Context, uri: Uri) {
    if (uri.scheme != "content" || uri.authority != authority(context)) return
    val path = uri.encodedPath ?: return
    if (path != "/qrcode/settings.k9s" && !QR_HANDOFF_PATH.matches(path)) return
    context.contentResolver.delete(uri, null, null)
}

private val QR_HANDOFF_PATH = Regex("/qrcode-handoff/settings-[A-Za-z0-9_-]+[.]k9s")
