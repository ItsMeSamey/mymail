package app.smallthings.email.compat.feature.migration.qrcode.domain.usecase

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import app.smallthings.email.compat.feature.migration.qrcode.domain.QrCodeDomainContract.UseCase
import app.smallthings.email.compat.feature.migration.qrcode.domain.entity.AccountData.Account
import app.smallthings.email.compat.feature.migration.qrcode.settings.XmlSettingWriter
import java.io.File
import java.io.IOException

internal class QrCodeSettingsWriter(
    private val context: Context,
    private val xmlSettingWriter: XmlSettingWriter,
) : UseCase.QrCodeSettingsWriter {
    override fun write(accounts: List<Account>): Uri {
        val directory = File(context.cacheDir, DIRECTORY_NAME)
        if (!directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Unable to create the QR settings handoff directory")
        }
        val file = File.createTempFile("settings-", ".k9s", directory)
        var handedOff = false
        try {
            writeSettingsToFile(file, accounts)
            val uri = FileProvider.getUriForFile(context, authority(context), file)
            handedOff = true
            return uri
        } finally {
            if (!handedOff) file.delete()
        }
    }

    private fun writeSettingsToFile(file: File, accounts: List<Account>) {
        file.outputStream().use { outputStream ->
            xmlSettingWriter.writeSettings(outputStream, accounts)
        }
    }

    companion object {
        private const val DIRECTORY_NAME = "qrcode-handoff"
    }
}

internal fun authority(context: Context): String = "${context.packageName}.qrcode.settings"
