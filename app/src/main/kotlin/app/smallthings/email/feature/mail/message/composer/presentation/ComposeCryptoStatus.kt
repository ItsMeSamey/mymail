package app.smallthings.email.legacy.activity.compose

import android.content.Context
import android.content.DialogInterface
import android.os.AsyncTask
import android.text.Spannable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Filter
import android.widget.Filterable
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import app.smallthings.email.android.R
import app.smallthings.email.backend.ComposerFields
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.activity.compose.RecipientMvpView.CryptoSpecialModeDisplayType
import app.smallthings.email.legacy.activity.compose.RecipientMvpView.CryptoStatusDisplayType
import app.smallthings.email.legacy.activity.compose.RecipientPresenter.CryptoMode
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.fragment.NativeLegacyDialogSheet
import app.smallthings.email.legacy.message.AutocryptStatusInteractor
import app.smallthings.email.legacy.message.AutocryptStatusInteractor.RecipientAutocryptStatus
import app.smallthings.email.legacy.message.CryptoStatus
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import app.smallthings.email.legacy.ui.compose.NativeRecipientDropdownRow
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient
import app.smallthings.email.legacy.view.RecipientSelectView.RecipientCryptoStatus
import java.util.regex.Pattern
import org.openintents.openpgp.OpenPgpApiManager.OpenPgpProviderState

/** This is an immutable object which contains all relevant metadata entered
 * during email composition to apply cryptographic operations before sending
 * or saving as draft.
 */
data class ComposeCryptoStatus(
    private val openPgpProviderState: OpenPgpProviderState,
    override val openPgpKeyId: Long?,
    val recipientAddresses: List<String>,
    override val isPgpInlineModeEnabled: Boolean,
    override val isSenderPreferEncryptMutual: Boolean,
    override val isReplyToEncrypted: Boolean,
    override val isEncryptAllDrafts: Boolean,
    override val isEncryptSubject: Boolean,
    private val cryptoMode: CryptoMode,
    private val recipientAutocryptStatus: RecipientAutocryptStatus? = null,
) : CryptoStatus {

    constructor(
        openPgpProviderState: OpenPgpProviderState,
        openPgpKeyId: Long?,
        recipientAddresses: List<Recipient>,
        isPgpInlineModeEnabled: Boolean,
        isSenderPreferEncryptMutual: Boolean,
        isReplyToEncrypted: Boolean,
        isEncryptAllDrafts: Boolean,
        isEncryptSubject: Boolean,
        cryptoMode: CryptoMode,
    ) : this(
        openPgpProviderState,
        openPgpKeyId,
        recipientAddresses.map { it.address.address },
        isPgpInlineModeEnabled,
        isSenderPreferEncryptMutual,
        isReplyToEncrypted,
        isEncryptAllDrafts,
        isEncryptSubject,
        cryptoMode,
    )

    private val plan = recipientAutocryptStatus?.type.let { type ->
        val provider = when (openPgpProviderState) {
            OpenPgpProviderState.UNCONFIGURED -> 0
            OpenPgpProviderState.UNINITIALIZED -> 1
            OpenPgpProviderState.ERROR, OpenPgpProviderState.UI_REQUIRED -> 2
            OpenPgpProviderState.OK -> 3
        }
        ComposerFields.protectionV2(
            provider, cryptoMode.code, openPgpKeyId != null, isPgpInlineModeEnabled, isEncryptAllDrafts,
            isReplyToEncrypted, isSenderPreferEncryptMutual, type?.isMutual == true,
            type?.canEncrypt == true, type?.isConfirmed == true,
            type == null || type == AutocryptStatusInteractor.RecipientAutocryptStatusType.ERROR,
            recipientAutocryptStatus?.hasPendingIntent() == true, isEncryptSubject,
        ).also { check(it >= 0) }
    }

    internal enum class Toggle { Missing, Signed, Prompt, Disable, Explain, Enable, Default }
    internal val toggle get() = Toggle.entries[(plan ushr 10) and 7]
    val displayType get() = CryptoStatusDisplayType.entries[plan and 15]
    val specialModeDisplayType get() = CryptoSpecialModeDisplayType.entries[(plan ushr 4) and 3]
    val attachErrorStateOrNull get() = if ((plan and 0x4000) != 0) AttachErrorState.IS_INLINE else null
    val autocryptPendingIntent get() = recipientAutocryptStatus?.intent
    val isOpenPgpConfigured get() = openPgpProviderState != OpenPgpProviderState.UNCONFIGURED
    val recipientAddressesAsArray get() = recipientAddresses.toTypedArray()
    override val isSignOnly get() = cryptoMode == CryptoMode.SIGN_ONLY
    override val isEncryptionEnabled get() = (plan and 0x2000) != 0
    override fun isProviderStateOk() = openPgpProviderState == OpenPgpProviderState.OK
    override fun isUserChoice() = cryptoMode != CryptoMode.NO_CHOICE
    override fun isSigningEnabled() = (payloadPlan(false) and 1) != 0
    override fun payloadPlan(draft: Boolean) = (plan ushr (if (draft) 23 else 15)) and 0xff
    override fun hasRecipients() = recipientAddresses.isNotEmpty()
    override fun getRecipientAddresses() = recipientAddressesAsArray

    fun getBuildErrorStateOrNull(isDraft: Boolean): SendErrorState? {
        val code = (plan ushr (if (isDraft) 8 else 6)) and 3
        return if (code == 0) null else SendErrorState.entries[code - 1]
    }

    fun withRecipientAutocryptStatus(recipientAutocryptStatusType: RecipientAutocryptStatus) =
        copy(recipientAutocryptStatus = recipientAutocryptStatusType)

    enum class SendErrorState {
        PROVIDER_ERROR,
        KEY_CONFIG_ERROR,
        ENABLED_ERROR,
    }

    enum class AttachErrorState {
        IS_INLINE,
    }
}

/** Re-entering a composer reconciles account-local attempts even without an activity state Bundle. */
class ComposeRecoveryDialog(private val activity: FragmentActivity, private val mail: MessagingController, private val acknowledged: (String) -> Unit) {
    companion object {
        // All MessageCompose instances run in the one application UI process. A cold process
        // starts with no live builders; database descriptors remain available for recovery.
        private val live = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        @JvmStatic fun claim(id: String) { check(live.add(id)) }
        @JvmStatic fun relinquish(id: String) { live.remove(id) }
    }

    private data class Query(val account: AccountId, val actionId: String?, val draftId: Long?, val session: String)
    private var clean: Query? = null
    private var sheet: NativeLegacyDialogSheet? = null
    private var generation = 0

    fun check(account: AccountId, actionId: String?, draftId: Long?, session: String,
        valid: () -> Boolean, cleared: Runnable) {
        val query = Query(account, actionId, draftId, session)
        if (clean == query && valid()) {
            cleared.run()
            return
        }
        close()
        val request = generation
        AsyncTask.execute {
            val result = runCatching { mail.composerRecovery(account, actionId, draftId, session).firstOrNull {
                it.reentry(actionId, session, draftId) { it.id in live }
            } }
            activity.runOnUiThread {
                if (generation != request || !valid() || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    return@runOnUiThread
                }
                val action = result.getOrElse { failure(); return@runOnUiThread }
                if (action == null) {
                    clean = query
                    cleared.run()
                    return@runOnUiThread
                }
                if (action.id in live) {
                    Toast.makeText(activity, R.string.compose_recovery_busy, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val message = if (action.queued) R.string.compose_recovery_queued else R.string.compose_recovery_prepared
                val confirm = if (action.queued) R.string.compose_recovery_acknowledge else R.string.compose_recovery_retire
                sheet = NativeLegacyDialogSheet.confirmation(
                    activity, activity.getString(R.string.compose_recovery_title),
                    activity.getString(message), activity.getString(confirm), activity.getString(android.R.string.cancel),
                    { which ->
                        close()
                        if (which == DialogInterface.BUTTON_POSITIVE && valid() && action.id !in live) {
                            AsyncTask.execute {
                                try {
                                    if (action.queued) {
                                        if (mail.finishComposerSend(account, action.id)) {
                                            mail.releaseComposerReceipt(account, action.id)
                                            activity.runOnUiThread { if (!activity.isDestroyed) acknowledged(action.id) }
                                        } else activity.runOnUiThread {
                                            if (!activity.isFinishing && !activity.isDestroyed) {
                                                Toast.makeText(activity, R.string.compose_recovery_cleanup_pending, Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    } else mail.retireComposerSend(account, action.id, action.session)
                                } catch (_: Exception) {
                                    activity.runOnUiThread { if (!activity.isFinishing && !activity.isDestroyed) failure() }
                                }
                            }
                        }
                    }, { close() },
                ).also { it.dialog.show(); it.setOwnerResumed(true) }
            }
        }
    }

    private fun failure() {
        Toast.makeText(activity, R.string.compose_recovery_unavailable, Toast.LENGTH_LONG).show()
    }

    fun close() {
        ++generation
        clean = null
        sheet?.let { it.dialog.dismiss(); it.close() }
        sheet = null
    }
}

open class RecipientAdapter(private val context: Context) : BaseAdapter(), Filterable {
    @Volatile private var recipients: List<Recipient>? = null
    private var highlightPattern: Pattern? = null

    open fun setRecipients(recipients: List<Recipient>?) {
        this.recipients = recipients
        notifyDataSetChanged()
    }

    open fun setHighlight(highlight: String?) {
        if (highlightPattern?.pattern() == highlight) return
        highlightPattern = if (highlight.isNullOrEmpty()) null else {
            Pattern.compile(highlight, Pattern.LITERAL or Pattern.CASE_INSENSITIVE)
        }
    }

    override fun getCount() = recipients?.size ?: 0
    override fun getItem(position: Int): Recipient? = recipients?.get(position)
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = (convertView ?: LayoutInflater.from(context).inflate(R.layout.recipient_dropdown_item, parent, false)
            .apply { tag = Holder(this) }) as NativeRecipientDropdownRow
        val holder = row.tag as Holder
        val recipient = checkNotNull(getItem(position))
        holder.name.text = row.highlight(recipient.getDisplayNameOrUnknown(context))
        holder.email.text = row.highlight(recipient.address.address)
        setContactPhotoOrPlaceholder(context, holder.photo, recipient)
        bindAvailability(holder.cryptoStatus, recipient)
        return row
    }

    private fun NativeRecipientDropdownRow.highlight(text: String): CharSequence {
        val matcher = highlightPattern?.matcher(text) ?: return text
        if (!matcher.find()) return text
        val highlighted = Spannable.Factory.getInstance().newSpannable(text)
        do {
            highlighted.setSpan(createHighlightSpan(), matcher.start(), matcher.end(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        } while (matcher.find())
        return highlighted
    }

    // RecipientSelectView owns the lookup. A late Filter callback must never replace newer results.
    private val resultFilter = object : Filter() {
        override fun performFiltering(constraint: CharSequence?): FilterResults? {
            val rows = recipients ?: return null
            return FilterResults().apply {
                values = rows
                count = rows.size
            }
        }

        override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
            notifyDataSetChanged()
        }
    }

    override fun getFilter(): Filter = resultFilter

    private class Holder(view: View) {
        val name: TextView = view.findViewById(R.id.text1)
        val email: TextView = view.findViewById(R.id.text2)
        val photo: NativeContactAvatarView = view.findViewById(R.id.contact_photo)
        val cryptoStatus: ImageView = view.findViewById(R.id.contact_crypto_status_icon)
    }

    companion object {
        @JvmStatic
        fun bindAvailability(badge: View, recipient: Recipient) {
            badge.visibility = when (recipient.cryptoStatus) {
                RecipientCryptoStatus.AVAILABLE_TRUSTED, RecipientCryptoStatus.AVAILABLE_UNTRUSTED -> View.VISIBLE
                else -> View.GONE
            }
        }

        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun setContactPhotoOrPlaceholder(context: Context, avatar: NativeContactAvatarView, recipient: Recipient) {
            DI.get<ContactPictureLoader>().setContactPicture(avatar, recipient)
        }

        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun setContactPhotoOrPlaceholder(context: Context, imageView: ImageView, recipient: Recipient) {
            DI.get<ContactPictureLoader>().setContactPicture(imageView, recipient)
        }
    }
}
