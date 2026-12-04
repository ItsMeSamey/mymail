package app.smallthings.email.legacy.ui.settings.account

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.smallthings.email.android.R
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.ui.theme.api.MailChoiceDropdown
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.storage.mapper.DefaultAvatarDataMapper
import java.text.NumberFormat
import kotlin.math.roundToInt
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeDropdownChoicePresentation
import smallthingz.ui.components.NativeDropdownColors
import smallthingz.ui.components.NativeDropdownContent
import smallthingz.ui.components.NativeDropdownIcon
import smallthingz.ui.components.NativeDropdownOptionContent
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.style.TextOverflow
import smallthingz.ui.text.view.ParagraphView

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
            bindPresentation()
        }

    private var selectedAccount: LegacyAccount? = null
    private var accounts: Map<AccountId, LegacyAccount> = emptyMap()
    private var sectionTitle = ""
    private var hostStarted = false
    private var closed = false
    private var ui = context.reverbUiEnvironment()
    private val avatars = DefaultAvatarDataMapper()
    private var chooser: MailChoiceDropdown? = null
    private var labels: Map<AccountId, String> = emptyMap()

    private fun label(role: NativeTypographyRole, color: Int) = ParagraphView(
        context, ui.appearance.typography[role], ui.textDensity, ui.fontResolver, color,
    ).apply { setTextLayout(softWrap = true, maxLines = 2, overflow = TextOverflow.Ellipsis) }

    private var dropdown: NativeDropdown<AccountId>? = null
    private val singleTitle = label(NativeTypographyRole.BODY_SMALL, ui.colors.muted)
    private val singleValue = label(NativeTypographyRole.BODY_LARGE, ui.colors.ink)
    private val singleAvatar = NativeAvatarView(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    private val triggerAvatar = NativeAvatarView(context)
    private val singleAccount = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(singleAvatar, LinearLayout.LayoutParams(-2, -2).apply {
            marginEnd = (12 * resources.displayMetrics.density).roundToInt()
        })
        val text = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(singleTitle)
            addView(singleValue)
        }
        addView(text, LinearLayout.LayoutParams(0, -2, 1f))
    }

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        filterTouchesWhenObscured = true
        addView(singleAccount, LayoutParams(-1, -2))
        bindPresentation()
    }

    private fun createDropdown(): NativeDropdown<AccountId> {
        val title = label(NativeTypographyRole.BODY_SMALL, ui.colors.muted)
        val value = label(NativeTypographyRole.BODY_LARGE, ui.colors.ink)
        val arrow = ImageView(context).apply { setImageResource(Icons.Outlined.ExpandMore) }
        val selector = NativeDropdown<AccountId>(
            context, title, value, NativeDropdownIcon(arrow) { arrow.setColorFilter(it) },
            dropdownColors(), inputRoot = { rootView }, onBinding = { _, _ -> },
            open = { _, _ -> showChoices() },
        ).apply {
            filterTouchesWhenObscured = true
            visibility = View.GONE
            isEnabled = false
        }
        selector.setLeadingContent(triggerAvatar)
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
        bindPresentation()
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
        val next = context.reverbUiEnvironment()
        if (ui.colors != next.colors || ui.textDensity.density != next.textDensity.density ||
            ui.textDensity.fontScale != next.textDensity.fontScale) dismissPopup()
        ui = next
        bindPresentation()
    }

    private fun bindPresentation() {
        if (closed) return
        val account = selectedAccount
        val selectedId = account?.id?.takeIf { it in accounts }
        val canSwitch = selectedId != null && accounts.size > 1
        val small = ui.appearance.typography[NativeTypographyRole.BODY_SMALL]
        val large = ui.appearance.typography[NativeTypographyRole.BODY_LARGE]
        if (canSwitch) {
            val selector = dropdown ?: createDropdown()
            selector.bindTypography(small, large, ui.textDensity, ui.fontResolver)
            selector.bindDescription(sectionTitle)
            selector.bind(
                NativeDropdownContent(sectionTitle, requireNotNull(selectedId), accounts.keys.toList()) { id ->
                    labels[id].orEmpty()
                },
                chooser?.isShowing == true, ui.colors,
            )
            account?.let { bindAvatar(triggerAvatar, it) }
            selector.visibility = VISIBLE
            selector.isEnabled = hostStarted
        } else {
            dropdown?.apply {
                visibility = View.GONE
                isEnabled = false
            }
        }
        singleAccount.visibility = if (canSwitch) View.GONE else View.VISIBLE
        singleAvatar.visibility = if (!canSwitch && account != null) VISIBLE else GONE
        if (!canSwitch && account != null) bindAvatar(singleAvatar, account)
        singleTitle.setTypography(small, ui.textDensity, ui.fontResolver)
        singleValue.setTypography(large, ui.textDensity, ui.fontResolver)
        singleTitle.setTextColor(ui.colors.muted)
        singleValue.setTextColor(ui.colors.ink)
        singleTitle.setText(sectionTitle)
        singleValue.setText(account?.let { labels[it.id] ?: it.profile.name.ifBlank { it.email } }.orEmpty())
        singleValue.visibility = if (account == null) View.GONE else View.VISIBLE
        singleAccount.minimumHeight =
            (ui.appearance.toolbars.centeredHeightDp * ui.textDensity.density).roundToInt()
        chooser?.refresh()
    }

    private fun bindAvatar(view: NativeAvatarView, account: LegacyAccount) {
        view.bind(avatars.toDomain(account.profile.avatar), account.profile.color, AvatarSize.COMPACT)
    }

    private fun showChoices() {
        val group = chooser ?: return
        val selected = selectedAccount?.id ?: return
        if (closed || !hostStarted || accounts.size < 2 || selected !in accounts || group.isShowing) return
        group.show(
            NativeDropdownContent(sectionTitle, selected, accounts.keys.toList()) { labels.getValue(it) },
            NativeDropdownChoicePresentation(minimumWidthDp = 240, optionContent = { id, previous ->
                accounts[id]?.let { account ->
                    val avatar = previous?.leading as? NativeAvatarView ?: NativeAvatarView(context)
                    bindAvatar(avatar, account)
                    NativeDropdownOptionContent(leading = avatar)
                }
            }),
            showSelectionMark = false,
        ) { id ->
            if (hostStarted && selectedAccount?.id == selected && id != selected && id in accounts) onAccountSelected?.invoke(id)
        }
    }

    fun dismissPopup() { chooser?.close() }

    private fun dropdownColors() = NativeDropdownColors(
        ui.colors.field, ui.colors.raised, ui.colors.muted, ui.colors.ink, ui.colors.border,
    )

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
        dropdown?.close()
        chooser = null
    }
}
