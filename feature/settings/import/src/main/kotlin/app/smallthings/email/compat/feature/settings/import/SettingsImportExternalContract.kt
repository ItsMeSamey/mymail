package app.smallthings.email.compat.feature.settings.import

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import app.smallthings.email.feature.account.AccountId

interface SettingsImportExternalContract {
    fun interface QrCodeScannerContractProvider {
        fun createContract(): ActivityResultContract<Unit, Uri?>
    }

    fun interface QrCodeSettingsReleaser {
        fun release(contentUri: Uri)
    }

    /**
     * Activate account after server password(s) have been provided on settings import.
     */
    interface AccountActivator {
        fun saveAccountPasswords(accountId: AccountId, incomingServerPassword: String?, outgoingServerPassword: String?)

        fun enableAccount(accountId: AccountId)
    }
}
