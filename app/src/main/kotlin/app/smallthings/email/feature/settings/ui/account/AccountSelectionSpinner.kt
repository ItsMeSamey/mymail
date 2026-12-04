package app.smallthings.email.legacy.ui.settings.account

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.android.R
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.ui.theme.api.MailChoiceDropdown
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.bindChoice
import app.smallthings.email.feature.account.avatar.ui.choiceAvatarPalette
import app.smallthings.email.feature.account.storage.mapper.DefaultAvatarDataMapper
import java.text.NumberFormat
import app.smallthings.email.core.ui.theme.api.MailChoiceValues
import app.smallthings.email.core.ui.theme.api.MailChoiceRows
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
