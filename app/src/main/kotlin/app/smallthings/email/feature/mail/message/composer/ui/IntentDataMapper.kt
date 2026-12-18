package app.smallthings.email.legacy.ui.compose

import android.content.Intent
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.Parcelable
import androidx.core.content.IntentCompat
import app.smallthings.email.backend.ComposerNavigation
import app.smallthings.email.legacy.activity.MessageCompose
import org.openintents.openpgp.util.OpenPgpApi

class IntentDataMapper {
    fun initFromIntent(intent: Intent): IntentData {
        val tag = when (intent.action) {
            Intent.ACTION_VIEW -> 1
            Intent.ACTION_SENDTO -> 2
            NfcAdapter.ACTION_NDEF_DISCOVERED -> 3
            Intent.ACTION_SEND -> 4
            Intent.ACTION_SEND_MULTIPLE -> 5
            MessageCompose.ACTION_AUTOCRYPT_PEER -> 6
            else -> 0
        }
        val plan = ComposerNavigation.intentImportV1(tag)
        val uri = if (plan and 1 != 0) intent.data else null
        val extras = plan and 2 != 0
        val text = if (extras) intent.getCharSequenceExtra(Intent.EXTRA_TEXT) else null
        val type = if (extras) intent.type else null
        val subject = if (extras) intent.getStringExtra(Intent.EXTRA_SUBJECT) else null
        val streams = when (plan and 12) {
            4 -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?.let { listOf(it) }.orEmpty()
            8 -> IntentCompat.getParcelableArrayListExtra<Parcelable>(
                intent, Intent.EXTRA_STREAM, Parcelable::class.java,
            )?.filterIsInstance<Uri>().orEmpty()
            else -> emptyList()
        }
        return IntentData(
            startedByExternalIntent = plan and 32 != 0,
            shouldInitFromSendOrViewIntent = extras,
            mailToUri = uri, extraText = text, intentType = type, extraStream = streams, subject = subject,
            trustId = if (plan and 16 != 0) intent.getStringExtra(OpenPgpApi.EXTRA_AUTOCRYPT_PEER_ID) else null,
        )
    }
}

data class IntentData(
    val startedByExternalIntent: Boolean = false,
    val shouldInitFromSendOrViewIntent: Boolean = false,
    val mailToUri: Uri? = null,
    val extraText: CharSequence? = null,
    val intentType: String? = null,
    val extraStream: List<Uri> = emptyList(),
    val subject: String? = null,
    val trustId: String? = null,
)
