package app.smallthings.email.legacy.ui.settings.account

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableString
import android.text.style.StyleSpan
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.res.TypedArrayUtils
import androidx.core.content.withStyledAttributes
import androidx.preference.DialogPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceDialogFragmentCompat
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.android.R as BaseR
import app.smallthings.email.compat.legacy.ui.folder.FolderNameFormatter
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.ui.theme.api.MailChoiceDropdown
import app.smallthings.email.core.ui.theme.api.MailChoiceRows
import app.smallthings.email.core.ui.theme.api.MailChoiceValues
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.bindChoice
import app.smallthings.email.feature.account.avatar.ui.choiceAvatarPalette
import app.smallthings.email.feature.account.storage.mapper.DefaultAvatarDataMapper
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.legacy.ui.settings.account.FolderAssignments.Options
import app.smallthings.email.legacy.ui.settings.account.FolderAssignments.Summary
import app.smallthings.email.legacy.ui.settings.general.ReverbDropdownPreference
import app.smallthings.email.legacy.ui.settings.general.bindNative
import java.text.NumberFormat
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.parameter.parametersOf
import org.smallthingz.ui.AnchoredChoiceHeading
import org.smallthingz.ui.ChoiceDecoration
import org.smallthingz.ui.NativeSemanticPalette

/**
 * Retained native account heading. IDs, never positions or display labels, identify choices.
 * The Activity owns selection; binding a list or selection never requests navigation.
 */
class AccountSelectionSpinner @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs), AutoCloseable {
    var onAccountSelected: ((AccountId) -> Unit)? = null
    var selection: LegacyAccount
        get() = checkNotNull(selectedAccount) { "The account heading has no selection yet" }
        set(account) {
            if (selectedAccount === account) return
            if (selectedAccount?.id != account.id) dismissPopup()
            selectedAccount = account
            bindPresentation(refreshChoices = true)
        }

    private var selectedAccount: LegacyAccount? = null
    private var accounts: Map<AccountId, LegacyAccount> = emptyMap()
    private var sectionTitle = ""
    private var hostStarted = false
    private var closed = false
    private var dark = context.nativeThemeIsDark()
    private var configuration = Configuration(resources.configuration)
    private var avatarPalette: NativeSemanticPalette? = null
    private val avatars = DefaultAvatarDataMapper()
    private var chooser: MailChoiceDropdown? = null
    private var labels: Map<AccountId, String> = emptyMap()

    private var dropdown: AnchoredChoiceHeading? = null
    private val singleAccount = AnchoredChoiceHeading(context, interactive = false)
    private val singleAvatar = NativeAvatarView.forChoice(context)
    private val triggerAvatar = NativeAvatarView.forChoice(context)

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        filterTouchesWhenObscured = true
        addView(singleAccount, LayoutParams(-1, -2))
        bindPresentation()
    }

    private fun createDropdown(): AnchoredChoiceHeading {
        val selector = AnchoredChoiceHeading(context, interactive = true)
        selector.setOnClickListener { if (chooser?.isShowing == true) dismissPopup() else showChoices() }
        chooser = MailChoiceDropdown(selector) { bindPresentation() }
        dropdown = selector
        addView(selector, 0, LayoutParams(-1, -2))
        return selector
    }

    fun setTitle(title: CharSequence) {
        if (sectionTitle == title.toString()) return
        dismissPopup()
        sectionTitle = title.toString()
        bindPresentation()
    }

    fun setAccounts(values: List<LegacyAccount>) {
        val nextLabels = accountLabels(values)
        if (accounts.keys.toList() != values.map { it.id } || labels != nextLabels) dismissPopup()
        accounts = values.associateBy { it.id }
        labels = nextLabels
        selectedAccount?.let { selected -> accounts[selected.id]?.let { selectedAccount = it } }
        if (selectedAccount?.id !in accounts || accounts.size <= 1) dismissPopup()
        bindPresentation(refreshChoices = true)
    }

    fun setHostStarted(started: Boolean) {
        hostStarted = started
        if (!started) dismissPopup()
        rebindEnvironment()
    }

    private fun accountLabels(values: List<LegacyAccount>): Map<AccountId, String> {
        val base = values.associate { it.id to it.profile.name.ifBlank { it.email } }
        val duplicates = base.values.groupingBy { it }.eachCount()
        val named = values.associate { account ->
            val name = base.getValue(account.id)
            val label = if (duplicates.getValue(name) > 1 && name != account.email) {
                context.getString(R.string.home_manage_account_label, name, account.email)
            } else name
            account.id to label
        }
        val collisions = named.values.groupingBy { it }.eachCount()
        if (collisions.size == named.size) return named
        val number = NumberFormat.getIntegerInstance(resources.configuration.locales[0])
        fun numbered(label: String, ordinal: Int) =
            context.getString(R.string.home_manage_account_label, label, number.format(ordinal))
        // An account name can itself look like a numbered label. Keep those names available to their owners.
        val usedLabels = named.values.toMutableSet()
        var spareOrdinal = values.size + 1
        return values.mapIndexed { index, account ->
            val label = named.getValue(account.id)
            account.id to if (collisions.getValue(label) > 1) {
                var candidate = numbered(label, index + 1)
                while (!usedLabels.add(candidate)) candidate = numbered(label, spareOrdinal++)
                candidate
            } else label
        }.toMap()
    }

    fun rebindEnvironment() {
        if (closed) return
        val nextDark = context.nativeThemeIsDark()
        if (dark != nextDark || configuration != resources.configuration) {
            dismissPopup()
            dark = nextDark
            configuration = Configuration(resources.configuration)
            avatarPalette = null
            labels = accountLabels(accounts.values.toList())
        }
        bindPresentation()
    }

    private fun bindPresentation(refreshChoices: Boolean = false) {
        if (closed) return
        val account = selectedAccount
        val selectedId = account?.id?.takeIf { it in accounts }
        val canSwitch = selectedId != null && accounts.size > 1
        val value = account?.let { labels[it.id] ?: it.profile.name.ifBlank { it.email } }.orEmpty()
        if (canSwitch) {
            val selector = dropdown ?: createDropdown()
            bindAvatar(triggerAvatar, requireNotNull(account))
            selector.bind(sectionTitle, value, triggerAvatar, dark, chooser?.isShowing == true)
            selector.visibility = VISIBLE
            selector.isEnabled = hostStarted
        } else {
            dropdown?.visibility = GONE
            dropdown?.isEnabled = false
            if (account != null) bindAvatar(singleAvatar, account)
            singleAccount.bind(sectionTitle, value, singleAvatar.takeIf { account != null }, dark, false)
        }
        singleAccount.visibility = if (canSwitch) GONE else VISIBLE
        if (refreshChoices) chooser?.refresh()
    }

    private fun bindAvatar(view: NativeAvatarView, account: LegacyAccount) {
        val palette = avatarPalette ?: context.choiceAvatarPalette(dark).also { avatarPalette = it }
        view.bindChoice(avatars.toDomain(account.profile.avatar), account.profile.color, palette)
    }

    private fun showChoices() {
        val group = chooser ?: return
        val selected = selectedAccount?.id ?: return
        if (closed || !hostStarted || accounts.size < 2 || selected !in accounts || group.isShowing) return
        group.show(
            MailChoiceValues(sectionTitle, selected, accounts.keys.toList()) { labels.getValue(it) },
            MailChoiceRows(minimumWidthDp = 240, wrapAccountLabels = true, optionContent = { id, previous ->
                accounts[id]?.let { account ->
                    val avatar = previous?.leading as? NativeAvatarView ?: NativeAvatarView.forChoice(context)
                    bindAvatar(avatar, account)
                    ChoiceDecoration(leading = avatar)
                }
            }),
            showSelectionMark = false,
        ) { id ->
            if (hostStarted && selectedAccount?.id == selected && id != selected && id in accounts) onAccountSelected?.invoke(id)
        }
    }

    fun dismissPopup() { chooser?.close() }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindEnvironment()
    }

    override fun onDetachedFromWindow() {
        dismissPopup()
        super.onDetachedFromWindow()
    }

    override fun close() {
        if (closed) return
        closed = true
        hostStarted = false
        dismissPopup()
        onAccountSelected = null
        dropdown?.isEnabled = false
        dropdown?.setOnClickListener(null)
        chooser = null
    }
}

class AutocryptPreferEncryptDialogFragment : PreferenceDialogFragmentCompat() {
    private val preferEncryptPreference: AutocryptPreferEncryptPreference
        get() = preference as AutocryptPreferEncryptPreference

    private var pendingPreferEncrypt = false
    private var prompt: AccountCryptoPrompt? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        pendingPreferEncrypt = savedInstanceState?.getBoolean(STATE_PREFER_ENCRYPT)
            ?: preferEncryptPreference.isPreferEncryptEnabled
        val content = AccountCryptoPrompt(
            requireActivity(),
            getString(R.string.dialog_autocrypt_mutual_title),
            Runnable { dismiss() },
        )
        prompt = content
        content.addMessage(getText(R.string.dialog_autocrypt_mutual_description_1), false)
        content.addToggle(getString(R.string.dialog_autocrypt_mutual_description_2), pendingPreferEncrypt) {
            pendingPreferEncrypt = it
        }
        content.addMessage(getText(R.string.dialog_autocrypt_mutual_learn_more), true)
        content.addAction(getString(BaseR.string.cancel_action), false) {
            onClick(content.dialog, DialogInterface.BUTTON_NEGATIVE)
            dismiss()
        }
        content.addAction(getString(BaseR.string.okay_action), true) {
            onClick(content.dialog, DialogInterface.BUTTON_POSITIVE)
            dismiss()
        }
        return content.build()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PREFER_ENCRYPT, pendingPreferEncrypt)
    }

    override fun onDialogClosed(positiveResult: Boolean) {
        if (positiveResult) {
            preferEncryptPreference.setPreferEncryptEnabled(pendingPreferEncrypt)
        }
    }

    override fun onDestroyView() {
        prompt?.close()
        prompt = null
        super.onDestroyView()
    }

    private companion object {
        const val STATE_PREFER_ENCRYPT = "account_crypto_prefer_encrypt"
    }
}

@SuppressLint("RestrictedApi")
class AutocryptPreferEncryptPreference
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = TypedArrayUtils.getAttr(
        context,
        androidx.preference.R.attr.preferenceStyle,
        android.R.attr.preferenceStyle,
    ),
    defStyleRes: Int = 0,
) : DialogPreference(context, attrs, defStyleAttr, defStyleRes) {
    init { layoutResource = R.layout.preference_reverb }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this, forceAction = true)
    }


    internal var isPreferEncryptEnabled: Boolean = false
        private set

    private var summaryOn: String? = null
    private var summaryOff: String? = null

    init {
        context.withStyledAttributes(attrs, R.styleable.AutocryptPreferEncryptPreference, defStyleAttr, defStyleRes) {
            summaryOn = getString(R.styleable.AutocryptPreferEncryptPreference_summaryOn)
            summaryOff = getString(R.styleable.AutocryptPreferEncryptPreference_summaryOff)
        }
    }

    override fun onClick() {
        preferenceManager.showDialog(this)
    }

    override fun onSetInitialValue(defaultValue: Any?) {
        isPreferEncryptEnabled = getPersistedBoolean(defaultValue as? Boolean ?: false)
        updateSummary()
    }

    fun setPreferEncryptEnabled(newValue: Boolean) {
        if (callChangeListener(newValue)) {
            isPreferEncryptEnabled = newValue
            persistBoolean(newValue)

            updateSummary()
        }
    }

    private fun updateSummary() {
        summary = if (isPreferEncryptEnabled) summaryOn else summaryOff
    }

}

/**
 * A [ListPreference] that allows selecting one of an account's folders.
 */
@SuppressLint("RestrictedApi")
class FolderListPreference
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = TypedArrayUtils.getAttr(
        context,
        androidx.preference.R.attr.dialogPreferenceStyle,
        android.R.attr.dialogPreferenceStyle,
    ),
    defStyleRes: Int = 0,
) : ReverbDropdownPreference(context, attrs, defStyleAttr, defStyleRes), KoinComponent {
    private val folderNameFormatter: FolderNameFormatter by inject { parametersOf(context) }
    private val noFolderSelectedName = context.getString(R.string.account_settings_no_folder_selected).italicize()

    init {
        entries = emptyArray()
        entryValues = emptyArray()
        isEnabled = false
    }

    private var ids = longArrayOf()
    private var loaded = false
    private var special = false
    private var automatic: RemoteFolder? = null
    private var names: List<String> = emptyList()
    private var plan: Options? = null
    private var plannedValue: String? = null
    private var plannedEnabled = false

    internal fun clearFolders() {
        ids = longArrayOf()
        names = emptyList()
        automatic = null
        loaded = false
        plan = null
        entries = emptyArray()
        entryValues = emptyArray()
    }

    fun setFolders(folders: List<RemoteFolder>) = setFolders(folders, false, null)

    fun setFolders(folders: List<RemoteFolder>, automaticFolder: RemoteFolder?) =
        setFolders(folders, true, automaticFolder)

    private fun setFolders(folders: List<RemoteFolder>, special: Boolean, automatic: RemoteFolder?) {
        this.special = special
        this.automatic = automatic
        ids = LongArray(folders.size) { folders[it].id }
        names = folders.map { folderNameFormatter.displayName(it) }
        loaded = true
        plan = null
        val options = options()
        val labels = Array<CharSequence>(options.size) { row ->
            when (val source = options.source(row)) {
                Options.AUTOMATIC -> context.getString(R.string.account_settings_automatic_special_folder,
                    automatic?.let { folderNameFormatter.displayName(it) } ?: noFolderSelectedName).italicize()
                Options.NONE -> noFolderSelectedName
                else -> names[source]
            }
        }
        val values = Array(options.size) { row ->
            when (val source = options.source(row)) {
                Options.AUTOMATIC -> AUTOMATIC_PREFIX + (automatic?.id?.toString() ?: NO_FOLDER_VALUE)
                Options.NONE -> NO_FOLDER_SELECTED_VALUE
                else -> MANUAL_PREFIX + folders[source].id
            }
        }
        entries = labels
        entryValues = values
        isEnabled = true
        notifyChanged()
    }

    private fun options(): Options {
        val stored = value
        plan?.takeIf { plannedValue == stored && plannedEnabled == isEnabled }?.let { return it }
        plannedValue = stored
        plannedEnabled = isEnabled
        return Options(ids, loaded, special, automatic?.id, stored, isEnabled).also { plan = it }
    }

    override fun findIndexOfValue(value: String?): Int =
        if (loaded && value == this.value) options().selected else super.findIndexOfValue(value)

    override fun getSummary(): CharSequence? {
        if (value == null) return null
        if (!loaded) entry?.let { return it }
        val options = options()
        return when (options.summary) {
            Summary.Hidden -> null
            Summary.Pending -> context.getString(R.string.imported_auto_select_folder_pending)
            Summary.None -> noFolderSelectedName
            Summary.Entry -> entries.getOrNull(options.selected)
            Summary.Automatic -> context.getString(R.string.folder_selection_automatic)
            Summary.AutomaticFolder -> context.getString(R.string.account_settings_automatic_special_folder,
                names[options.summaryFolder])
            Summary.Unavailable -> context.getString(R.string.folder_selection_unavailable)
        }
    }

    private fun String.italicize(): CharSequence {
        return SpannableString(this).apply { setSpan(StyleSpan(Typeface.ITALIC), 0, this.length, 0) }
    }

    companion object {
        const val FOLDER_VALUE_DELIMITER = "|"
        const val AUTOMATIC_PREFIX = "AUTOMATIC|"
        const val MANUAL_PREFIX = "MANUAL|"
        const val NO_FOLDER_VALUE = ""
        internal const val PENDING_IMPORTED_FOLDER_VALUE = "PENDING_IMPORT"
        private const val NO_FOLDER_SELECTED_VALUE = MANUAL_PREFIX + NO_FOLDER_VALUE
    }
}
