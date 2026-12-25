package app.smallthings.email.legacy.activity.setup

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.AccountSetupCompositionLauncher
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val setUpModule = module {
    factory {
        LegacyIdentitySignatureWebViewConfigurator(
            webViewConfigProvider = get(),
            displayHtmlFactory = get(),
            htmlSignatureSanitizer = get(),
        )
    }
    viewModel { (accountId: String) ->
        AccountSetupCompositionViewModel(
            legacyAccountManager = get(),
            accountUuid = accountId,
            resources = get(),
            legacyIdentitySignatureWebViewConfigurator = get(),
        )
    }

    single {
        AccountSetupCompositionLauncher(AccountSetupComposition.Companion::actionEditCompositionSettings)
    }
}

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

/** Cached Rust plans never receive text, account data or Android render objects. */
internal object CompositionEditorPolicy {
    const val NAME = 0
    const val ADDRESS = 1
    const val BCC = 2
    const val ENABLED = 3
    const val POSITION = 4
    const val SIGNATURE = 5
    const val SAVE = 6
    const val BACK = 7
    const val FORMAT = 8
    const val APPEARANCE = 9

    const val DROP_BLANK = 1
    const val VALIDATE_ADDRESS = 2
    const val REFRESH_PREVIEW = 4
    const val SAVE_ACCOUNT = 8
    const val EXIT = 16
    const val BEFORE_QUOTE = 32

    const val VISIBLE = 1
    const val ACTIVE = 2
    const val RETIRE = 4
    const val CONFIGURE = 1
    const val SCHEDULE = 2

    private const val EDIT_SIZE = 20
    private const val PREVIEW_SIZE = 16
    private val table: IntArray

    init {
        MailNativeLibrary.load()
        table = tablesV1()
    }

    fun edit(event: Int, fact: Boolean = false): Int = table[(event shl 1) or bit(fact)]
    fun preview(enabled: Boolean, html: Boolean, config: Boolean, requested: Boolean): Int =
        table[EDIT_SIZE + (bit(enabled) or (bit(html) shl 1) or (bit(config) shl 2) or (bit(requested) shl 3))]

    fun rebind(htmlMatches: Boolean, configMatches: Boolean): Int =
        table[EDIT_SIZE + PREVIEW_SIZE + (bit(htmlMatches) or (bit(configMatches) shl 1))]

    private fun bit(value: Boolean): Int = if (value) 1 else 0
    private external fun tablesV1(): IntArray
}
