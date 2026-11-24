package app.smallthings.email.legacy.activity.setup

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel

interface AccountSetupCompositionContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val senderName: String,
        val senderEmail: String,
        val isSenderEmailValid: Boolean,
        val bccEmail: String,
        val useSignature: Boolean,
        val signature: String,
        val signatureLocations: PersistentList<Pair<Int, String>>,
        val selectedSignatureLocations: Pair<Int, String>,
        val saveSignatureAsHtml: Boolean = false,
        val signaturePreviewHtmlText: String? = null,
        val webViewConfig: WebViewConfig? = null,
    ) {
        companion object {
            val EMPTY: State
                get() = State(
                    senderName = "",
                    senderEmail = "",
                    isSenderEmailValid = false,
                    bccEmail = "",
                    useSignature = false,
                    signature = "",
                    signatureLocations = persistentListOf(),
                    selectedSignatureLocations = Pair(0, ""),
                )
        }
    }

    sealed interface Event {
        data class SenderNameChange(val name: String) : Event
        data class SenderEmailChange(val email: String) : Event
        data class BccEmailChange(val bccEmail: String) : Event
        data class UseSignatureChange(val useSignature: Boolean) : Event
        data class SignatureChange(val signature: String) : Event
        data class SignatureLocationChange(val signatureLocation: Pair<Int, String>) : Event
        data class OnFormatSignatureAsHtmlCheck(val checked: Boolean) : Event
        data object AppearanceChanged : Event
        data object SavePressed : Event
        data object BackPressed: Event
    }

    sealed interface Effect {
        data object DoneUpdatingAccount : Effect
        data object Back: Effect
    }
}
