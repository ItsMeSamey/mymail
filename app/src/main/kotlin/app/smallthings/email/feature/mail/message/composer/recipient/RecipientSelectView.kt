package app.smallthings.email.legacy.view

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract.Contacts
import android.text.Spanned
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.ListPopupWindow
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.loader.app.LoaderManager
import androidx.loader.app.LoaderManager.LoaderCallbacks
import androidx.loader.content.Loader
import app.smallthings.email.android.R
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.activity.AlternateRecipientAdapter
import app.smallthings.email.legacy.activity.compose.RecipientAdapter
import app.smallthings.email.legacy.activity.compose.RecipientLoader
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.ui.NativeContactAvatarView
import app.smallthings.email.legacy.ui.compose.RecipientChromePalette
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient
import com.tokenautocomplete.TokenCompleteTextView
import java.io.IOException
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.util.function.BiConsumer

class RecipientSelectView : TokenCompleteTextView<Recipient>, AlternateRecipientAdapter.AlternateRecipientListener {
    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyle: Int) : super(context, attrs, defStyle)

    private val preferences = DI.get<MessageListPreferencesManager>()
    private var cryptoProvider: String? = null
    private var showCryptoEnabled = false
    private var loaderManager: LoaderManager? = null
    private var lookup: Lookup? = null
    private var changeListener: TokenListener<Recipient>? = null
    private var tokenTextSize = FontSizes.FONT_DEFAULT
    private var recipientError: CharSequence? = null
    private var recipientErrorListener: BiConsumer<CharSequence?, Boolean>? = null

    private val suggestions = RecipientAdapter(context)
    private val alternatesAdapter = AlternateRecipientAdapter(context, this)
    private val alternatesPopup = ListPopupWindow(context).apply {
        setListSelector(ColorDrawable(Color.TRANSPARENT))
        setAdapter(alternatesAdapter)
        setOnDismissListener { if (lookup?.token != null) retireLookup() }
    }
    private val popupChrome = RecipientChromePalette(context)

    init {
        bindPopupChrome()
        performBestGuess(true)
        setAdapter(suggestions)
        isLongClickable = true
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs)
        if (DI.get<GeneralSettingsManager>().getConfig().privacy.isIncognitoKeyboardEnabled) {
            outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        return connection
    }

    fun setRecipientErrorListener(listener: BiConsumer<CharSequence?, Boolean>) {
        recipientErrorListener = listener
        listener.accept(recipientError, false)
    }

    override fun getError(): CharSequence? = recipientError

    override fun setError(error: CharSequence?) {
        publishRecipientError(error, reveal = false)
    }

    fun showValidationError(error: CharSequence) {
        requestFocus()
        publishRecipientError(error, reveal = true)
    }

    private fun publishRecipientError(error: CharSequence?, reveal: Boolean) {
        if (!reveal && TextUtils.equals(recipientError, error)) return
        recipientError = error
        recipientErrorListener?.accept(error, reveal)
    }

    override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
        super.onTextChanged(text, start, before, count)
        setError(null)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        recipientError?.let {
            info.isContentInvalid = true
            info.error = it
        }
    }

    override fun shouldIgnoreToken(token: Recipient) = token in objects

    fun setTokenTextSize(tokenTextSize: Int) {
        this.tokenTextSize = tokenTextSize
    }

    @SuppressLint("InflateParams")
    override fun getViewForObject(recipient: Recipient): View {
        val chip = LayoutInflater.from(context).inflate(R.layout.recipient_token_item, null, false)
        val holder = TokenViews(chip)
        chip.tag = holder
        // Glide may finish synchronously during draw. Changing spans there would reflow DynamicLayout mid-pass.
        holder.photo.imageChanged = Runnable { post { redrawTokens() } }
        holder.photo.detachedAvatarInvalidation = Runnable { postInvalidateOnAnimation() }
        bindObjectView(recipient, chip)
        return chip
    }

    private fun bindObjectView(recipient: Recipient, chip: View) {
        val holder = chip.tag as TokenViews
        holder.name.text = recipient.getDisplayNameOrAddress(preferences.getConfig().isShowCorrespondentNames)
        if (tokenTextSize != FontSizes.FONT_DEFAULT) {
            holder.name.setTextSize(TypedValue.COMPLEX_UNIT_SP, tokenTextSize.toFloat())
        }
        RecipientAdapter.setContactPhotoOrPlaceholder(context, holder.photo, recipient)
        val available = recipient.cryptoStatus == RecipientCryptoStatus.AVAILABLE_TRUSTED ||
            recipient.cryptoStatus == RecipientCryptoStatus.AVAILABLE_UNTRUSTED
        val hasProvider = cryptoProvider != null
        holder.crypto.isVisible = hasProvider && !showCryptoEnabled && available
        holder.enabled.isVisible = hasProvider && showCryptoEnabled && available
        holder.error.isVisible = hasProvider && showCryptoEnabled && !available
    }

    private fun parseRecipients(text: String): List<Recipient> = try {
        val recipients = UserInputEmailAddressParser.parse(text).map(::Recipient)
        if (recipients.isEmpty()) setError(context.getString(R.string.recipient_error_parse_failed))
        recipients
    } catch (_: NonAsciiEmailAddressException) {
        setError(context.getString(R.string.recipient_error_non_ascii))
        emptyList()
    }

    override fun defaultObject(completionText: String) = parseRecipients(completionText).firstOrNull()

    fun setLoaderManager(loaderManager: LoaderManager?) {
        if (this.loaderManager !== loaderManager) retireLookup()
        if (loaderManager != null) MailNativeLibrary.load()
        this.loaderManager = loaderManager
    }

    override fun onDetachedFromWindow() {
        loaderManager = null
        retireLookup()
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindPopupChrome()
    }

    private fun bindPopupChrome() {
        setDropDownBackgroundDrawable(popupChrome.popupBackground())
        alternatesPopup.setBackgroundDrawable(popupChrome.popupBackground())
    }

    private val keyboard get() = context.getSystemService(InputMethodManager::class.java)

    public override fun onFocusChanged(hasFocus: Boolean, direction: Int, previous: Rect?) {
        if (!hasFocus) performCompletion()
        super.onFocusChanged(hasFocus, direction, previous)
        if (hasFocus && shouldShowImeOnFocus()) keyboard?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun replaceText(text: CharSequence?) {
        super.replaceText(text)
        // Clear any prediction still pointing into the completed token.
        keyboard?.updateSelection(this, selectionStart, selectionEnd, -1, -1)
    }

    override fun showDropDown() {
        if (adapter != null) super.showDropDown()
    }

    override fun completesOnSeparator(destination: Spanned, insertion: Int, replacementEnd: Int, separator: Char): Boolean {
        val prefix = candidatePrefix(destination, insertion, replacementEnd)
        return prefix.isNullOrEmpty() || Address.completesOnSeparator(prefix, separator)
    }

    override fun performCompletion() {
        if (listSelection == ListView.INVALID_POSITION && enoughToFilter()) {
            val recipients = parseRecipients(currentCompletionText())
            if (recipients.isNotEmpty()) {
                clearCompletionText()
                recipients.forEach { addObjectSync(it) }
            }
        } else {
            super.performCompletion()
        }
    }

    override fun performFiltering(text: CharSequence, keyCode: Int) {
        if (loaderManager != null) begin(currentCompletionText(), null)
    }

    fun setCryptoProvider(cryptoProvider: String?) {
        // Switching accounts retires suggestions even if the provider stays the same.
        this.cryptoProvider = cryptoProvider
        retireLookup()
    }

    fun setShowCryptoEnabled(showCryptoEnabled: Boolean) {
        this.showCryptoEnabled = showCryptoEnabled
        val contents = text ?: return
        for (span in contents.getSpans(0, contents.length, RecipientTokenSpan::class.java)) {
            bindObjectView(span.token, span.chip)
        }
        invalidate()
        redrawTokens()
        refreshCursor()
    }

    fun addRecipients(vararg recipients: Recipient) {
        recipients.forEach { addObjectSync(it) }
    }

    val addresses: Array<Address> get() = objects.map { it.address }.toTypedArray()

    private fun showAlternates(span: RecipientTokenSpan) {
        if (loaderManager == null) return
        keyboard?.hideSoftInputFromWindow(windowToken, 0)
        begin(null, span)
    }

    private fun fieldIndex() = when (id) {
        R.id.to -> 0
        R.id.cc -> 1
        R.id.bcc -> 2
        R.id.reply_to -> 3
        else -> -1
    }

    private fun begin(query: String?, span: RecipientTokenSpan?) {
        retireLookup()
        val manager = loaderManager ?: return
        if (lookup != null) return
        val state = popup(0, if (span == null) FILTER else OPEN, fieldIndex(), query?.length ?: 0, true)
        if (state == 0 || manager.getLoader<List<Recipient>>(state ushr 3) != null) return
        val request = Lookup(manager, state, query, span)
        lookup = request
        manager.initLoader(request.slot, null, request)
    }

    private fun retireLookup() {
        val old = lookup ?: return
        lookup = null
        old.clearViews()
        // Never destroy a successor's loader when an old view detaches after recreation.
        if (old.manager.getLoader<List<Recipient>>(old.slot) === old.loader) old.manager.destroyLoader(old.slot)
    }

    private inner class Lookup(
        val manager: LoaderManager,
        private var state: Int,
        private val query: String?,
        val span: RecipientTokenSpan?,
    ) : LoaderCallbacks<List<Recipient>> {
        val slot = state ushr 3
        val token = span?.token
        val original = token?.address
        val loader = when {
            token == null -> RecipientLoader(context, cryptoProvider, requireNotNull(query))
            else -> token.contactLookupUri?.let { RecipientLoader(context, cryptoProvider, it, true) }
                ?: RecipientLoader(context, cryptoProvider, requireNotNull(original))
        }

        fun clearViews() {
            if (token == null) {
                suggestions.setHighlight(null)
                suggestions.setRecipients(null)
            } else {
                alternatesPopup.dismiss()
                alternatesAdapter.clear()
            }
        }

        fun advance(event: Int): Boolean {
            if (lookup !== this) return false
            val owned = manager === loaderManager && isAttachedToWindow && isShown &&
                manager.getLoader<List<Recipient>>(slot) === loader &&
                (if (token == null) query == currentCompletionText() else token.address === original && span != null && ownsVisibleSpan(span))
            state = popup(state, event, fieldIndex(), 0, owned)
            if (state == 0) retireLookup()
            return state != 0
        }

        override fun onCreateLoader(id: Int, args: Bundle?): Loader<List<Recipient>> = loader

        override fun onLoadFinished(source: Loader<List<Recipient>>, data: List<Recipient>) {
            if (source !== loader || !advance(RESULT)) return
            if (state and 7 == SUGGEST) {
                suggestions.setHighlight(query)
                suggestions.setRecipients(data)
            } else {
                val posted = post {
                    if (advance(PRESENT)) showAlternatesPopup(requireNotNull(token), data)
                }
                if (!posted && lookup === this) retireLookup()
            }
        }

        override fun onLoaderReset(source: Loader<List<Recipient>>) {
            if (lookup === this && source === loader) {
                lookup = null
                clearViews()
            }
        }
    }

    private fun showAlternatesPopup(token: Recipient, data: List<Recipient>?) {
        alternatesPopup.anchorView = rootView.findViewById<View>(dropDownAnchor) ?: this
        alternatesPopup.width = dropDownWidth
        alternatesAdapter.setCurrentRecipient(token)
        alternatesAdapter.setAlternateRecipientInfo(data)
        alternatesPopup.show()
        alternatesPopup.listView?.apply {
            divider = null
            choiceMode = ListView.CHOICE_MODE_SINGLE
        }
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_BACK || !alternatesPopup.isShowing) return super.onKeyPreIme(keyCode, event)
        retireLookup()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (lookup?.token != null) retireLookup()
        return super.onKeyDown(keyCode, event)
    }

    fun tryPerformCompletion(): Boolean {
        if (!hasUncompletedText()) return false
        val previous = objects.size
        performCompletion()
        return previous != objects.size
    }

    fun hasUncompletedText(): Boolean {
        val candidate = currentCompletionText()
        return candidate.isNotEmpty() && !placeholder.matches(candidate)
    }

    private fun takeAlternate(token: Recipient): RecipientTokenSpan? {
        val request = lookup ?: return null
        if (request.token !== token || !request.advance(APPLY)) return null
        retireLookup()
        return request.span?.takeIf { token.address === request.original && ownsVisibleSpan(it) }
    }

    override fun onRecipientRemove(currentRecipient: Recipient) {
        takeAlternate(currentRecipient)?.let { removeVisibleSpan(it) }
    }

    override fun onRecipientChange(currentRecipient: Recipient, alternateRecipient: Recipient) {
        val span = takeAlternate(currentRecipient) ?: return
        currentRecipient.address = alternateRecipient.address
        currentRecipient.addressLabel = alternateRecipient.addressLabel
        currentRecipient.cryptoStatus = alternateRecipient.cryptoStatus
        bindObjectView(currentRecipient, span.chip)
        changeListener?.onTokenChanged(currentRecipient)
        invalidate()
        redrawTokens()
        refreshCursor()
    }

    override fun onRecipientAddressCopy(currentRecipient: Recipient) {
        if (lookup?.advance(COPY) != true) return
        val label = context.getString(R.string.clipboard_label_name_and_email_address)
        DI.get<ClipboardManager>().setPrimaryClip(ClipData.newPlainText(label, currentRecipient.address.toString()))
    }

    private fun refreshCursor() {
        // Android needs a selection change to recalculate the cursor after a chip changes width.
        val start = selectionStart
        val end = selectionEnd
        if (start < 0 || end < 0) return
        setSelection(0)
        setSelection(start, end)
    }

    override fun buildSpanForObject(obj: Recipient?): TokenImageSpan? =
        obj?.let { RecipientTokenSpan(getViewForObject(it), it) }

    fun setTokenListener(listener: TokenListener<Recipient>?) {
        super.setTokenListener(listener)
        changeListener = listener
    }

    enum class RecipientCryptoStatus {
        UNDEFINED, UNAVAILABLE, AVAILABLE_UNTRUSTED, AVAILABLE_TRUSTED,
    }

    interface TokenListener<T> : TokenCompleteTextView.TokenListener<T> {
        fun onTokenChanged(recipient: T)
    }

    private inner class RecipientTokenSpan(val chip: View, recipient: Recipient) : TokenImageSpan(chip, recipient) {
        override fun onClick() = showAlternates(this)

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int,
            bottom: Int, paint: Paint) {
            super.draw(canvas, text, start, end, x, top, y, bottom, paint)
            (chip.tag as TokenViews).photo.dispatchImagePreDraw()
        }
    }

    private class TokenViews(view: View) {
        val name = view.requireViewById<TextView>(android.R.id.text1)
        val photo = view.requireViewById<NativeContactAvatarView>(R.id.contact_photo)
        val crypto = view.requireViewById<View>(R.id.contact_crypto_status_icon)
        val enabled = view.requireViewById<View>(R.id.contact_crypto_status_icon_enabled)
        val error = view.requireViewById<View>(R.id.contact_crypto_status_icon_error)
    }

    class Recipient private constructor(
        @JvmField var address: Address,
        @JvmField val contactId: Long?,
        @JvmField val contactLookupKey: String?,
        @JvmField var addressLabel: String?,
        @JvmField val timesContacted: Int,
        @JvmField val sortKey: String?,
        @JvmField val starred: Boolean,
    ) : Serializable {
        @Transient @JvmField var photoThumbnailUri: Uri? = null
        var cryptoStatus = RecipientCryptoStatus.UNDEFINED

        constructor(address: Address) : this(address, null, null, null, 0, null, false)

        constructor(name: String?, email: String, addressLabel: String?, contactId: Long, lookupKey: String?,
            timesContacted: Int, sortKey: String?, starred: Boolean) :
            this(Address(email, name), contactId, lookupKey, addressLabel, timesContacted, sortKey, starred)

        private val displayName get() = address.personal?.takeIf { it.isNotEmpty() }

        fun getDisplayNameOrAddress(showCorrespondentNames: Boolean?): String =
            if (showCorrespondentNames == true) displayName ?: address.address else address.address

        @Suppress("SENSELESS_COMPARISON")
        fun isValidEmailAddress() = address.address != null

        fun getDisplayNameOrUnknown(context: Context) = displayName ?: context.getString(R.string.unknown_recipient)
        fun getNameOrUnknown(context: Context) = address.personal ?: context.getString(R.string.unknown_recipient)

        val contactLookupUri: Uri?
            get() {
                val id = contactId ?: return null
                val key = contactLookupKey ?: return null
                return Contacts.getLookupUri(id, key)
            }

        override fun equals(other: Any?) = other is Recipient && address == other.address
        override fun hashCode() = address.hashCode()
        override fun toString() = address.toString()

        @Throws(IOException::class)
        private fun writeObject(output: ObjectOutputStream) {
            output.defaultWriteObject()
            val uri = photoThumbnailUri
            output.writeInt(if (uri == null) 0 else 1)
            if (uri != null) output.writeUTF(uri.toString())
        }

        @Throws(ClassNotFoundException::class, IOException::class)
        private fun readObject(input: ObjectInputStream) {
            input.defaultReadObject()
            if (input.readInt() != 0) photoThumbnailUri = Uri.parse(input.readUTF())
        }

        private companion object {
            // The previous unminified app wrote these recipients into saved composer state.
            private const val serialVersionUID = 292286503460938408L
        }
    }

    private companion object {
        val placeholder = Regex("[+][0-9]+")
        const val FILTER = 0
        const val OPEN = 1
        const val RESULT = 2
        const val PRESENT = 3
        const val APPLY = 4
        const val COPY = 5
        const val SUGGEST = 3

        @JvmStatic
        private external fun popup(state: Int, event: Int, field: Int, units: Int, current: Boolean): Int
    }
}
