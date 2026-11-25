package app.smallthings.email.legacy.ui.settings.account

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.AccountId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import smallthingz.ui.components.NativeDropdown
import smallthingz.ui.components.NativeDropdownColors
import smallthingz.ui.components.NativeDropdownContent
import smallthingz.ui.components.NativeDropdownIcon
import smallthingz.ui.components.NativeMenuChoices
import smallthingz.ui.components.NativeMenuColors
import smallthingz.ui.components.NativeMenuIcons
import smallthingz.ui.components.NativePopupMenu
import smallthingz.ui.platform.AndroidUiFrameClock
import smallthingz.ui.scroll.NativeVerticalScrollState
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.style.TextOverflow
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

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
            selectedAccount = account
            bindPresentation()
        }

    private var selectedAccount: LegacyAccount? = null
    private var accounts: Map<AccountId, LegacyAccount> = emptyMap()
    private var sectionTitle = ""
    private var hostStarted = false
    private var closed = false
    private var expanded = false
    private var dismissing = false
    private var ui = context.reverbUiEnvironment()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val scrollState = NativeVerticalScrollState()
    private var popup: NativePopupMenu<Unit>? = null

    private fun label(role: NativeTypographyRole, color: Int) = ParagraphView(
        context, ui.appearance.typography[role], ui.textDensity, ui.fontResolver, color,
    ).apply { setTextLayout(softWrap = true, maxLines = 2, overflow = TextOverflow.Ellipsis) }

    private var dropdown: NativeDropdown<AccountId>? = null
    private val singleTitle = label(NativeTypographyRole.BODY_SMALL, ui.colors.muted)
    private val singleValue = label(NativeTypographyRole.BODY_LARGE, ui.colors.ink)
    private val singleAccount = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        addView(singleTitle, LinearLayout.LayoutParams(-1, -2))
        addView(singleValue, LinearLayout.LayoutParams(-1, -2))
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
            open = { anchor, _ -> showChoices(anchor) },
        ).apply {
            filterTouchesWhenObscured = true
            visibility = View.GONE
            isEnabled = false
        }
        dropdown = selector
        addView(selector, 0, LayoutParams(-1, -2))
        return selector
    }

    fun setTitle(title: CharSequence) {
        if (sectionTitle == title.toString()) return
        sectionTitle = title.toString()
        bindPresentation()
    }

    fun setAccounts(values: List<LegacyAccount>) {
        accounts = values.associateBy { it.id }
        selectedAccount?.let { selected -> accounts[selected.id]?.let { selectedAccount = it } }
        if (selectedAccount?.id !in accounts || accounts.size <= 1) dismissPopup()
        bindPresentation()
    }

    fun setHostStarted(started: Boolean) {
        hostStarted = started
        if (!started) dismissPopup()
        rebindEnvironment()
    }

    /** Palette changes retain the popup, authoritative selection and scroll position. */
    fun rebindEnvironment() {
        if (closed) return
        val next = context.reverbUiEnvironment()
        val metricsChanged = next.textDensity.density != ui.textDensity.density ||
            next.textDensity.fontScale != ui.textDensity.fontScale
        val reopen = metricsChanged && popup != null && expanded
        if (metricsChanged) dismissPopup()
        ui = next
        bindPresentation()
        if (reopen) post {
            if (hostStarted && !closed && isAttachedToWindow) dropdown?.let(::showChoices)
        }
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
                    accounts[id]?.profile?.name.orEmpty()
                },
                expanded, dropdownColors(),
            )
            selector.isEnabled = hostStarted
        } else {
            dropdown?.apply {
                visibility = View.GONE
                isEnabled = false
            }
        }
        singleAccount.visibility = if (canSwitch) View.GONE else View.VISIBLE
        singleTitle.setTypography(small, ui.textDensity, ui.fontResolver)
        singleValue.setTypography(large, ui.textDensity, ui.fontResolver)
        singleTitle.setTextColor(ui.colors.muted)
        singleValue.setTextColor(ui.colors.ink)
        singleTitle.setText(sectionTitle)
        singleValue.setText(account?.profile?.name.orEmpty())
        singleValue.visibility = if (account == null) View.GONE else View.VISIBLE
        singleAccount.minimumHeight =
            (ui.appearance.toolbars.centeredHeightDp * ui.textDensity.density).roundToInt()
        popup?.let(::bindPopup)
    }

    private fun showChoices(anchor: View) {
        if (closed || !hostStarted || !isAttachedToWindow || !isShown || popup != null ||
            accounts.size <= 1 || selectedAccount?.id !in accounts) return
        val icons = object : NativeMenuIcons<Unit> {
            override val check = Unit
            override fun create(context: Context, icon: Unit, color: Int): View =
                ImageView(context).apply { setImageResource(Icons.Outlined.Check); setColorFilter(color) }
            override fun bind(view: View, icon: Unit, color: Int) {
                (view as ImageView).setColorFilter(color)
            }
        }
        lateinit var opened: NativePopupMenu<Unit>
        opened = NativePopupMenu(
            anchor, ui.textDensity, ui.appearance.typography[NativeTypographyRole.BODY_LARGE], ui.fontResolver,
            menuColors(), scrollState, AndroidUiFrameClock(Choreographer.getInstance()), scope, icons,
            ui.appearance.modals.anchoredPanel,
            onDismissRequest = {
                if (popup === opened && !dismissing) {
                    dismissing = true
                    expanded = false
                    opened.expanded(false)
                    bindPresentation()
                }
            },
            onTerminal = {
                if (popup === opened) {
                    popup = null
                    expanded = false
                    dismissing = false
                }
                opened.close()
                bindPresentation()
            },
        )
        popup = opened
        expanded = true
        dismissing = false
        bindPresentation()
        try {
            opened.show()
        } catch (failure: Throwable) {
            try { dismissPopup() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    private fun bindPopup(opened: NativePopupMenu<Unit>) {
        val selectedId = selectedAccount?.id?.takeIf { it in accounts } ?: return
        opened.bindChoices(
            NativeMenuChoices(selectedId, accounts.keys.toList()) { id ->
                accounts[id]?.let { account ->
                    account.name?.takeUnless(String::isBlank)?.let { name -> name + "\n" + account.email }
                        ?: account.email
                }.orEmpty()
            },
            menuColors(),
        ) { id ->
            // Refresh or backgrounding can retire an option after its row was pressed.
            if (!closed && hostStarted && !dismissing && popup === opened && isAttachedToWindow &&
                isShown && id in accounts) {
                val changed = id != selectedAccount?.id
                dismissPopup()
                if (changed) onAccountSelected?.invoke(id)
            }
        }
    }

    fun dismissPopup() {
        val opened = popup ?: return
        popup = null
        expanded = false
        dismissing = false
        opened.close()
        bindPresentation()
    }

    private fun dropdownColors() = NativeDropdownColors(
        ui.colors.field, ui.colors.raised, ui.colors.muted, ui.colors.ink, ui.colors.border,
    )

    private fun menuColors() = NativeMenuColors(
        ui.colors.raised, ui.colors.surfaceContainerHigh, ui.colors.ink, ui.colors.muted, ui.colors.primary,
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
        scope.cancel()
    }
}
