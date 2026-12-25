package app.smallthings.email.legacy.activity

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.text.InputType
import android.util.AttributeSet
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import androidx.appcompat.view.menu.MenuBuilder
import androidx.core.view.isVisible
import app.smallthings.email.android.R
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.NativeNotice
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.settings.impl.ui.AccountProfileField
import app.smallthings.email.feature.account.settings.impl.ui.AccountProfileFields
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu
import app.smallthings.email.legacy.ui.settings.bindNativeSettingsPanel
import app.smallthings.email.legacy.ui.settings.createNativeSettingsActionRow
import app.smallthings.email.legacy.view.NativeMessageBodyView
import kotlin.math.roundToInt
import org.koin.android.ext.android.inject
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.SettingsActionRow

open class ChooseIdentity : BaseActivity() {
    protected val accountManager: LegacyAccountManager by inject()
    protected lateinit var account: LegacyAccount
        private set
    protected var identities: List<Identity> = emptyList()
        private set

    private lateinit var identityList: ListView
    private val rowAdapter by lazy { IdentityRows() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setLayout(R.layout.list_content_simple)
        setTitle(R.string.choose_identity_title)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val accountId = intent.getStringExtra(EXTRA_ACCOUNT)?.let(AccountIdFactory::of)
        val loaded = accountId?.let(accountManager::findById)
        if (loaded == null) {
            finish()
            return
        }
        account = loaded

        val topGap = (8 * resources.displayMetrics.density).roundToInt()
        identityList = findViewById(android.R.id.list)
        identityList.apply {
            setTextFilterEnabled(true)
            setItemsCanFocus(true)
            setPaddingRelative(0, topGap, 0, 0)
            background = context.nativePageBackground()
            adapter = rowAdapter
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::account.isInitialized || isFinishing) return
        val latest = accountManager.findById(account.id)
        if (latest == null) {
            finish()
            return
        }
        showIdentities(latest)
    }

    protected fun showIdentities(latest: LegacyAccount) {
        account = latest
        identities = latest.identities
        val filter = identityList.textFilter
        rowAdapter.setNotifyOnChange(false)
        rowAdapter.clear()
        rowAdapter.addAll(identities.mapIndexed { index, identity ->
            val address = identity.senderAddressLabel.ifEmpty {
                getString(R.string.account_setup_auto_discovery_validation_error_email_address_required)
            }
            IdentityItem(index, identity, address)
        })
        rowAdapter.filter.filter(filter)
    }

    protected open fun onIdentityClick(index: Int, identity: Identity) {
        if (identity.email.isNullOrBlank()) {
            NativeNotice.make(identityList, R.string.identity_has_no_email, NativeNotice.LENGTH_LONG).show()
        } else {
            setResult(RESULT_OK, Intent().putExtra(EXTRA_IDENTITY, identity))
            finish()
        }
    }

    protected open val hasIdentityActions: Boolean = false

    protected open fun onIdentityActions(anchor: View, index: Int, identity: Identity): Boolean = false

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != android.R.id.home) return super.onOptionsItemSelected(item)
        finish()
        return true
    }

    private data class IdentityItem(
        val index: Int,
        val identity: Identity,
        val address: String,
    ) {
        override fun toString(): String = address
    }

    private inner class IdentityRows : ArrayAdapter<IdentityItem>(this@ChooseIdentity, 0) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val container = convertView as? IdentityRow ?: IdentityRow(parent)
            val item = requireNotNull(getItem(position))
            bindNativeSettingsPanel(container, item, first = position == 0, last = position == count - 1)
            container.row.bind(item.address, null, null) {
                if (!isFinishing && identities.getOrNull(item.index) == item.identity) {
                    onIdentityClick(item.index, item.identity)
                }
            }
            container.row.setOnLongClickListener(if (hasIdentityActions) View.OnLongClickListener { anchor ->
                anchor.isAttachedToWindow && anchor.isShown && !isFinishing && identities.getOrNull(item.index) == item.identity &&
                    onIdentityActions(anchor, item.index, item.identity)
            } else null)
            container.row.isLongClickable = hasIdentityActions
            return container
        }
    }

    private class IdentityRow(parent: ViewGroup) : FrameLayout(parent.context) {
        val row: SettingsActionRow = createNativeSettingsActionRow(this)
    }

    companion object {
        const val EXTRA_ACCOUNT = "app.smallthings.email.legacy.ChooseIdentity_account"
        const val EXTRA_IDENTITY = "app.smallthings.email.legacy.ChooseIdentity_identity"
    }
}

/** Static Rust decisions; no address, identity, signature or account is passed to JNI. */
internal object IdentityEditorPolicy {
    const val TITLE_CREATE = 1
    const val RESTORED = 2
    const val ARGUMENT = 4

    const val SAVE_ENABLED = 1
    const val PRIMARY_REQUIRED = 2
    const val PRIMARY_INVALID = 4
    const val REPLY_INVALID = 8

    const val SHOW_SIGNATURE = 1
    const val SHOW_PREVIEW = 2
    const val LOAD_SIGNATURE = 4
    const val KEEP_SIGNATURE = 8

    const val APPEND = 1
    const val REPLACE = 2
    const val FINISH = 1

    private val table: IntArray
    init {
        MailNativeLibrary.load()
        table = tableV1()
    }

    fun entry(create: Boolean, restored: Boolean): Int = table[bit(create) or (bit(restored) shl 1)]

    fun validation(email: Boolean, replyTo: Boolean, emailFocus: Boolean, replyFocus: Boolean, touched: Boolean, blank: Boolean): Int =
        table[4 + (bit(email) or (bit(replyTo) shl 1) or (bit(emailFocus) shl 2) or (bit(replyFocus) shl 3) or
            (bit(touched) shl 4) or (bit(blank) shl 5))]

    fun signature(enabled: Boolean, html: Boolean, loaded: Boolean): Int =
        table[68 + (bit(enabled) or (bit(html) shl 1) or (bit(loaded) shl 2))]

    fun write(create: Boolean, sameLatest: Boolean): Int = table[76 + (bit(create) or (bit(sameLatest) shl 1))]

    fun settle(accountGone: Boolean, applied: Boolean): Int = table[80 + (bit(accountGone) or (bit(applied) shl 1))]

    private fun bit(value: Boolean): Int = if (value) 1 else 0
    private external fun tableV1(): IntArray
}

class ManageIdentities : ChooseIdentity() {
    private var actionMenu: NativeMailMenu? = null

    override val hasIdentityActions: Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.manage_identities_title)
    }

    override fun onIdentityClick(index: Int, identity: Identity) = editIdentity(index, identity)

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.manage_identities_option, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId != R.id.new_identity) return super.onOptionsItemSelected(item)
        if (!isFinishing) editIdentity()
        return true
    }

    private fun editIdentity(index: Int = -1, identity: Identity? = null) {
        startActivity(Intent(this, EditIdentity::class.java).apply {
            putExtra(EditIdentity.EXTRA_ACCOUNT, account.id.toString())
            if (identity != null) {
                putExtra(EditIdentity.EXTRA_IDENTITY, identity)
                putExtra(EditIdentity.EXTRA_IDENTITY_INDEX, index)
            }
        })
    }

    @SuppressLint("RestrictedApi") // Build a framework menu model for the shared native popup.
    override fun onIdentityActions(anchor: View, index: Int, identity: Identity): Boolean {
        actionMenu?.close()
        val menu = MenuBuilder(this)
        menuInflater.inflate(R.menu.manage_identities_context, menu)
        MailNativeLibrary.load()
        val enabled = orderV1(identities.size, index, PROJECT_MENU)
        orderItems.forEachIndexed { wire, id ->
            menu.findItem(id).isEnabled = enabled and (1 shl wire) != 0
        }
        for (position in 0 until menu.size()) {
            menu.getItem(position).setOnMenuItemClickListener { action ->
                if (!isFinishing && identities.getOrNull(index) == identity) {
                    if (action.itemId == R.id.edit) editIdentity(index, identity) else changeOrder(action.itemId, index)
                }
                true
            }
        }
        actionMenu = NativeMailMenu(anchor, menu).also { it.show() }
        return true
    }

    private fun changeOrder(action: Int, index: Int) {
        val wire = orderItems.indexOf(action)
        if (wire < 0) return
        val previous = identities
        val destination = orderV1(previous.size, index, wire)
        if (destination == KEEP) return
        val updated = previous.toMutableList()
        val identity = updated.removeAt(index)
        if (destination >= 0) updated.add(destination, identity)
        if (updated == previous) return
        val stored = accountManager.updateSync(account.id) { latest ->
            if (latest.identities == previous) latest.updateIdentities(updated) else latest
        }
        if (stored == null) finish() else showIdentities(stored)
    }

    override fun onStop() {
        actionMenu?.close()
        actionMenu = null
        super.onStop()
    }

    // For PROJECT_MENU, return the enabled bitset. Otherwise the result is the
    // final index, -1 for remove, or KEEP. No identity values cross this seam.
    private external fun orderV1(size: Int, index: Int, operation: Int): Int

    companion object {
        private const val PROJECT_MENU = 4
        private const val KEEP = -2
        private val orderItems = intArrayOf(R.id.up, R.id.down, R.id.top, R.id.remove)

        fun start(activity: Activity, accountUuid: String) {
            activity.startActivity(Intent(activity, ManageIdentities::class.java).putExtra(EXTRA_ACCOUNT, accountUuid))
        }
    }
}

/** Native retained controls for the existing identity editor; persistence stays in EditIdentity. */
class NativeIdentityEditor @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs), AutoCloseable {
    private var closed = false
    private val descriptionField = field(R.id.description, R.string.edit_identity_description_label,
        R.string.edit_identity_description_hint)
    private val nameField = field(R.id.name, R.string.edit_identity_name_label, R.string.edit_identity_name_hint)
    private val emailField = field(R.id.email, R.string.edit_identity_email_label, R.string.edit_identity_email_hint,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
    private val replyToField = field(R.id.reply_to, R.string.edit_identity_reply_to_label,
        R.string.edit_identity_reply_to_hint, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
    private val profileFields = AccountProfileFields(
        context, descriptionField, nameField, emailField, replyToField,
    )
    private val signatureField = field(R.id.signature, R.string.account_settings_signature_label,
        R.string.edit_identity_signature_hint,
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        singleLine = false)
    private val signatureFields = AccountProfileFields(context, signatureField)

    val signatureUse = NativeIdentityToggle(context, R.string.account_settings_signature_use_label).apply {
        id = R.id.signature_use
    }
    val signatureIsHtml = NativeIdentityToggle(context, R.string.account_settings_signature_is_html_label,
        R.string.account_settings_signature_is_html_summary, R.id.signature_is_html_summary).apply {
        id = R.id.signature_is_html
    }
    private val useGroup = MailFormGroup(context)
    private val htmlGroup = MailFormGroup(context)
    private val signatureLayout = LinearLayout(context).apply {
        id = R.id.signature_layout
        orientation = VERTICAL
    }
    private val previewTitle = MailParagraph(
        context, MailParagraphRole.BODY_LARGE, context.mailParagraphColors().onSurface,
    ).apply {
        setText(context.getString(R.string.account_settings_signature_preview))
    }
    val preview = NativeMessageBodyView(context).apply {
        id = R.id.signature_html_preview
    }

    init {
        orientation = VERTICAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        useGroup.addView(signatureUse, LayoutParams(-1, -2))
        htmlGroup.addView(signatureIsHtml, LayoutParams(-1, -2))
        addView(profileFields.view, spaced())
        addView(useGroup, spaced())
        signatureLayout.addView(htmlGroup, spaced())
        signatureLayout.addView(signatureFields.view, spaced())
        signatureLayout.addView(previewTitle, spaced())
        signatureLayout.addView(preview, LayoutParams(-1, -2))
        addView(signatureLayout, LayoutParams(-1, -2))
        rebindEnvironment()
    }

    private fun field(
        id: Int, label: Int, placeholder: Int,
        input: Int = InputType.TYPE_CLASS_TEXT, singleLine: Boolean = true,
    ): AccountProfileField =
        AccountProfileField(context, context.getString(label), id).apply {
            editor.hint = context.getString(placeholder)
            editor.inputType = input
            editor.setSingleLine(singleLine)
            if (!singleLine) editor.gravity = Gravity.TOP or Gravity.START
            editor.isSaveEnabled = true
        }

    fun bindAddressErrors(emailError: String?, replyToError: String?) {
        emailField.view.setError(emailError)
        replyToField.view.setError(replyToError)
    }

    fun bindSignatureVisibility(plan: Int): Boolean {
        val showPreview = plan and IdentityEditorPolicy.SHOW_PREVIEW != 0
        signatureLayout.isVisible = plan and IdentityEditorPolicy.SHOW_SIGNATURE != 0
        previewTitle.isVisible = showPreview
        preview.isVisible = showPreview
        return showPreview
    }

    fun rebindEnvironment() {
        if (closed) return
        val side = dp(16)
        val gap = dp(8)
        setPaddingRelative(side, gap, side, gap)
        background = context.nativePageBackground()
        profileFields.bindAppearance()
        signatureFields.bindAppearance()
        val dark = context.nativeThemeIsDark()
        val reader = context.nativeReaderPalette()
        useGroup.bindPalette(reader, dark)
        htmlGroup.bindPalette(reader, dark)
        val colors = context.mailParagraphColors()
        signatureUse.rebind(dark, colors)
        signatureIsHtml.rebind(dark, colors)
        previewTitle.setTextColor(colors.onSurface)
        listOf(profileFields.view, useGroup, htmlGroup, signatureFields.view, previewTitle).forEach { view ->
            (view.layoutParams as? LayoutParams)?.let { params ->
                if (params.bottomMargin != gap) {
                    params.bottomMargin = gap
                    view.layoutParams = params
                }
            }
        }
    }

    private fun spaced() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = dp(8)
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindEnvironment()
    }

    override fun close() {
        if (closed) return
        closed = true
        signatureUse.close()
        signatureIsHtml.close()
        preview.retire()
        (preview.parent as? ViewGroup)?.removeView(preview)
    }
}
