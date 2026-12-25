package app.smallthings.email.legacy.crypto

import android.content.ContentValues
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult
import app.smallthings.email.legacy.mail.Message
import org.koin.dsl.module
import org.openintents.openpgp.OpenPgpApiManager

val openPgpModule = module {
    factory { (lifecycleOwner: LifecycleOwner) ->
        OpenPgpApiManager(get(), lifecycleOwner)
    }
}

interface EncryptionExtractor {
    fun extractEncryption(message: Message): EncryptionResult?
}

data class EncryptionResult(
    val encryptionType: String,
    val attachmentCount: Int,
    val previewResult: PreviewResult = PreviewResult.encrypted(),
    val textForSearchIndex: String? = null,
    val extraContentValues: ContentValues? = null,
)
