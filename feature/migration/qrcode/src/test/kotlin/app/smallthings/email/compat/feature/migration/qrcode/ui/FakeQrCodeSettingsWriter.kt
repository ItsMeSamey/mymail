package app.smallthings.email.compat.feature.migration.qrcode.ui

import android.net.Uri
import androidx.core.net.toUri
import app.smallthings.email.compat.feature.migration.qrcode.domain.QrCodeDomainContract.UseCase
import app.smallthings.email.compat.feature.migration.qrcode.domain.entity.AccountData.Account
import java.io.IOException

internal class FakeQrCodeSettingsWriter : UseCase.QrCodeSettingsWriter {
    var failNextWrite = false
    var arguments: List<Account>? = null

    override fun write(accounts: List<Account>): Uri {
        if (failNextWrite) {
            failNextWrite = false
            throw IOException("synthetic write failure")
        }
        check(arguments == null) { "write() called more than once" }

        arguments = accounts
        return "content://provider".toUri()
    }
}
