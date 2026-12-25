package app.smallthings.email.legacy.activity

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import androidx.core.content.IntentCompat
import androidx.core.os.BundleCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.core.common.mail.MailboxNative
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.nativeui.NativeNotice
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import org.koin.android.ext.android.inject

class EditIdentity : BaseActivity() {
    private val legacyIdentitySignatureWebViewConfigurator: LegacyIdentitySignatureWebViewConfigurator by inject()

    private val accountManager: LegacyAccountManager by inject()

    private lateinit var accountId: AccountId
    private lateinit var identity: Identity

    private lateinit var description: EditText
    private lateinit var name: EditText
    private lateinit var email: EditText
    private lateinit var replyTo: EditText
    private lateinit var signatureUse: NativeIdentityToggle
    private lateinit var signature: EditText
    private lateinit var signatureIsHtml: NativeIdentityToggle

    private lateinit var nativeEditor: NativeIdentityEditor
    private var hasLoadedSignature = false
    private var emailEdited = false

    private var identityIndex: Int = 0
    private var isSaveActionEnabled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setLayout(R.layout.edit_identity)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)

        identityIndex = intent.getIntExtra(EXTRA_IDENTITY_INDEX, -1)
        val policy = IdentityEditorPolicy
        val entry = policy.entry(identityIndex == -1, savedInstanceState != null)
        setTitle(if (entry and policy.TITLE_CREATE != 0) R.string.new_identity_action else R.string.edit_identity_title)
        val accountUuid = intent.getStringExtra(EXTRA_ACCOUNT) ?: error("Missing account UUID")
        accountId = accountManager.findById(AccountIdFactory.of(accountUuid))?.id
            ?: error("Couldn't find account")

        identity = when {
            entry and policy.RESTORED != 0 -> {
                BundleCompat.getParcelable(checkNotNull(savedInstanceState), EXTRA_IDENTITY, Identity::class.java)
                    ?: error("Missing state")
            }

            entry and policy.ARGUMENT != 0 -> {
                IntentCompat.getParcelableExtra(intent, EXTRA_IDENTITY, Identity::class.java)
                    ?: error("Missing argument")
            }

            else -> Identity()
        }

        nativeEditor = findViewById(R.id.identity_editor)
        description = findViewById(R.id.description)
        name = findViewById(R.id.name)
        email = findViewById(R.id.email)
        replyTo = findViewById(R.id.reply_to)
        signatureUse = findViewById(R.id.signature_use)
        signature = findViewById(R.id.signature)
        signatureIsHtml = findViewById(R.id.signature_is_html)

        val draft = savedInstanceState?.getBundle(STATE_EDITOR_DRAFT)
        description.setText(draft?.getString("description") ?: identity.description)
        name.setText(draft?.getString("name") ?: identity.name)
        email.setText(draft?.getString("email") ?: identity.email)
        replyTo.setText(draft?.getString("replyTo") ?: identity.replyTo)

        signatureUse.isChecked = draft?.getBoolean("signatureUse") ?: identity.signatureUse
        signatureIsHtml.isChecked = draft?.getBoolean("signatureIsHtml") ?: identity.signatureIsHtml
        hasLoadedSignature = draft?.getBoolean("hasLoadedSignature") ?: identity.signatureUse
        emailEdited = draft?.getBoolean("emailEdited") == true
        signature.setText(draft?.getString("signature") ?: if (identity.signatureUse) identity.signature else "")
        val updateSignaturePreview = legacyIdentitySignatureWebViewConfigurator.configureWebView(
            scope = lifecycleScope,
            lifecycle = lifecycle,
            webview = nativeEditor.preview,
        )
        fun bindSignature() {
            val plan = policy.signature(signatureUse.isChecked, signatureIsHtml.isChecked, hasLoadedSignature)
            val showPreview = nativeEditor.bindSignatureVisibility(plan)
            updateSignaturePreview(signature.text.toString().takeIf { showPreview })
        }
        signatureUse.setOnCheckedChangeListener { _, isChecked ->
            if (policy.signature(isChecked, false, hasLoadedSignature) and policy.LOAD_SIGNATURE != 0) {
                signature.setText(identity.signature)
                hasLoadedSignature = true
            }
            bindSignature()
        }
        signatureIsHtml.setOnCheckedChangeListener { _, _ -> bindSignature() }
        signature.doAfterTextChanged { bindSignature() }
        bindSignature()

        setTextChangedListeners()
        validateFields()
    }

    private fun setTextChangedListeners() {
        email.doAfterTextChanged {
            emailEdited = true
            validateFields()
        }
        replyTo.doAfterTextChanged { validateFields() }
        email.setOnFocusChangeListener { _, _ -> validateFields() }
        replyTo.setOnFocusChangeListener { _, _ -> validateFields() }
    }

    private fun validateFields() {
        val validEmail = isValidEmailAddress(email)
        val validReplyTo = replyTo.text.isBlank() || isValidEmailAddress(replyTo)
        val focused = !validEmail && email.hasFocus()
        val blank = !validEmail && !focused && email.text.isBlank()
        val policy = IdentityEditorPolicy
        val plan = policy.validation(validEmail, validReplyTo, focused, !validReplyTo && replyTo.hasFocus(), emailEdited, blank)
        val emailError = when {
            plan and policy.PRIMARY_REQUIRED != 0 -> getString(R.string.identity_email_required)
            plan and policy.PRIMARY_INVALID != 0 -> getString(R.string.identity_email_invalid)
            else -> null
        }
        val replyToError = getString(R.string.identity_email_invalid).takeIf { plan and policy.REPLY_INVALID != 0 }
        nativeEditor.bindAddressErrors(emailError, replyToError)

        val saveEnabled = plan and policy.SAVE_ENABLED != 0
        if (isSaveActionEnabled != saveEnabled) {
            isSaveActionEnabled = saveEnabled
            invalidateOptionsMenu()
        }
    }

    private fun isValidEmailAddress(textView: EditText): Boolean {
        return MailboxNative.isValidAddressOnly(textView.text.trim())
    }

    private fun saveIdentity() {
        val policy = IdentityEditorPolicy
        val keepSignature = policy.signature(false, false, hasLoadedSignature) and policy.KEEP_SIGNATURE != 0
        val editedIdentity = identity.copy(
            description = description.text.toString().takeUnless { it.isBlank() },
            email = email.text.toString().trim(),
            name = name.text.toString().takeUnless { it.isBlank() },
            signatureUse = signatureUse.isChecked,
            signature = if (keepSignature) identity.signature else signature.text.toString(),
            signatureIsHtml = signatureIsHtml.isChecked,
            replyTo = replyTo.text.toString().trim().takeUnless { it.isBlank() },
        )

        var applied = false
        val create = identityIndex == -1
        val stored = accountManager.updateSync(accountId) { latestAccount ->
            val operation = policy.write(create, !create && latestAccount.identities.getOrNull(identityIndex) == identity)
            if (operation == 0) return@updateSync latestAccount
            val identities = latestAccount.identities.toMutableList()
            when (operation) {
                policy.APPEND -> identities.add(editedIdentity)
                policy.REPLACE -> identities[identityIndex] = editedIdentity
                else -> return@updateSync latestAccount
            }
            applied = true
            latestAccount.copy(identities = identities)
        }

        if (policy.settle(stored == null, applied) and policy.FINISH != 0) finish()
        else NativeNotice.make(nativeEditor, R.string.identity_edit_stale, NativeNotice.LENGTH_LONG).show()
    }

    public override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelable(EXTRA_IDENTITY, identity)
        outState.putBundle(STATE_EDITOR_DRAFT, Bundle().apply {
            putString("description", description.text.toString())
            putString("name", name.text.toString())
            putString("email", email.text.toString())
            putString("replyTo", replyTo.text.toString())
            putString("signature", signature.text.toString())
            putBoolean("signatureUse", signatureUse.isChecked)
            putBoolean("signatureIsHtml", signatureIsHtml.isChecked)
            putBoolean("hasLoadedSignature", hasLoadedSignature)
            putBoolean("emailEdited", emailEdited)
        })
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::nativeEditor.isInitialized) nativeEditor.close()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.edit_identity_menu, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.edit_identity_save).isEnabled = isSaveActionEnabled
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        } else if (item.itemId == R.id.edit_identity_save) {
            if (isSaveActionEnabled) saveIdentity()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    companion object {
        private const val STATE_EDITOR_DRAFT = "identity_editor_draft"
        const val EXTRA_IDENTITY = "app.smallthings.email.legacy.EditIdentity_identity"
        const val EXTRA_IDENTITY_INDEX = "app.smallthings.email.legacy.EditIdentity_identity_index"
        const val EXTRA_ACCOUNT = "app.smallthings.email.legacy.EditIdentity_account"
    }
}
