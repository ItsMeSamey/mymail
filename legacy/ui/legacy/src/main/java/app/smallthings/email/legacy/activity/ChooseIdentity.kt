package app.smallthings.email.legacy.activity

import android.content.Intent
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.nativeui.NativeNotice
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.identity.IdentityFormatter
import app.smallthings.email.legacy.ui.settings.bindNativeSettingsPanel
import app.smallthings.email.legacy.ui.settings.createNativeSettingsActionRow
import org.koin.android.ext.android.inject
import smallthingz.ui.components.NativeSettingsRow
import kotlin.math.roundToInt

open class ChooseIdentity : BaseListActivity() {
    private val identityFormatter: IdentityFormatter by inject()
    protected val accountManager: LegacyAccountManager by inject()
    protected lateinit var account: LegacyAccount
        private set
    protected var identities: List<Identity> = emptyList()
        private set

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

        val ui = reverbUiEnvironment()
        val topGap = (ui.appearance.settingsSelectors.retentionSection.stackedGapDp * ui.textDensity.density)
            .roundToInt()
        getListView().apply {
            setTextFilterEnabled(true)
            setItemsCanFocus(true)
            setPaddingRelative(0, topGap, 0, 0)
            background = ui.appearance.backdrops.pageBackground(ui.colors)
        }
        setListAdapter(rowAdapter)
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
        val list = getListView()
        val filter = list.textFilter
        rowAdapter.setNotifyOnChange(false)
        rowAdapter.clear()
        rowAdapter.addAll(identities.mapIndexed { index, identity ->
            val label = identityFormatter.getDisplayName(identity)
            val email = identity.email?.takeIf(String::isNotBlank)
            val title = identity.description?.takeIf(String::isNotBlank)
                ?: identity.name?.takeIf { email != null && it.isNotBlank() }
                ?: label
            IdentityItem(index, identity, label, title, email?.takeUnless { it == title })
        })
        rowAdapter.filter.filter(filter)
    }

    protected open fun onIdentityClick(index: Int, identity: Identity) {
        if (identity.email.isNullOrBlank()) {
            NativeNotice.make(getListView(), R.string.identity_has_no_email, NativeNotice.LENGTH_LONG).show()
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
        val filterLabel: String,
        val title: String,
        val detail: String?,
    ) {
        override fun toString(): String = filterLabel
    }

    private inner class IdentityRows : ArrayAdapter<IdentityItem>(this@ChooseIdentity, 0) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val container = convertView as? IdentityRow ?: IdentityRow(parent)
            val item = requireNotNull(getItem(position))
            bindNativeSettingsPanel(container, first = position == 0, last = position == count - 1)
            container.row.bind(title = item.title, detail = item.detail, onClick = {
                if (!isFinishing && identities.getOrNull(item.index) == item.identity) {
                    onIdentityClick(item.index, item.identity)
                }
            })
            if (hasIdentityActions) {
                container.row.setOnLongClickListener { anchor ->
                    !isFinishing && identities.getOrNull(item.index) == item.identity &&
                        onIdentityActions(anchor, item.index, item.identity)
                }
            }
            return container
        }
    }

    private class IdentityRow(parent: ViewGroup) : FrameLayout(parent.context) {
        val row: NativeSettingsRow = createNativeSettingsActionRow(this)
    }

    companion object {
        const val EXTRA_ACCOUNT = "app.smallthings.email.legacy.ChooseIdentity_account"
        const val EXTRA_IDENTITY = "app.smallthings.email.legacy.ChooseIdentity_identity"
    }
}
