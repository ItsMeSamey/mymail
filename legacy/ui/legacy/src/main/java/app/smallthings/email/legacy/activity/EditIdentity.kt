package app.smallthings.email.legacy.activity

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import androidx.core.content.IntentCompat
import androidx.core.os.BundleCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.legacy.EmailAddressValidator
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.nativeui.NativeNotice
import app.smallthings.email.feature.account.AccountIdFactory
import org.koin.android.ext.android.inject

class EditIdentity : BaseActivity() {
    private val emailAddressValidator: EmailAddressValidator by inject()
    private val legacyIdentitySignatureWebViewConfigurator: LegacyIdentitySignatureWebViewConfigurator by inject()

    private val accountManager: LegacyAccountManager by inject()

    private lateinit var account: LegacyAccount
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
        setTitle(if (identityIndex == -1) R.string.new_identity_action else R.string.edit_identity_title)
        val accountUuid = intent.getStringExtra(EXTRA_ACCOUNT) ?: error("Missing account UUID")
        account = accountManager.findById(AccountIdFactory.of(accountUuid))
            ?: error("Couldn't find account")

        identity = when {
            savedInstanceState != null -> {
                BundleCompat.getParcelable(savedInstanceState, EXTRA_IDENTITY, Identity::class.java)
                    ?: error("Missing state")
            }

            identityIndex != -1 -> {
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
            val showPreview = nativeEditor.bindSignatureVisibility()
            updateSignaturePreview(signature.text.toString().takeIf { showPreview })
        }
        signatureUse.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked && !hasLoadedSignature) {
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
        val emailError = when {
            validEmail || email.hasFocus() || !emailEdited && email.text.isBlank() -> null
            email.text.isBlank() -> getString(R.string.identity_email_required)
            else -> getString(R.string.identity_email_invalid)
        }
        val replyToError = getString(R.string.identity_email_invalid)
            .takeIf { !validReplyTo && !replyTo.hasFocus() }
        nativeEditor.bindAddressErrors(emailError, replyToError)

        val saveEnabled = validEmail && validReplyTo
        if (isSaveActionEnabled != saveEnabled) {
            isSaveActionEnabled = saveEnabled
            invalidateOptionsMenu()
        }
    }

    private fun isValidEmailAddress(textView: EditText): Boolean {
        return emailAddressValidator.isValidAddressOnly(textView.text.trim())
    }

    private fun saveIdentity() {
        val editedIdentity = identity.copy(
            description = description.text.toString().takeUnless { it.isBlank() },
            email = email.text.toString().trim(),
            name = name.text.toString().takeUnless { it.isBlank() },
            signatureUse = signatureUse.isChecked,
            signature = if (hasLoadedSignature) signature.text.toString() else identity.signature,
            signatureIsHtml = signatureIsHtml.isChecked,
            replyTo = replyTo.text.toString().trim().takeUnless { it.isBlank() },
        )

        var applied = false
        val stored = accountManager.updateSync(account.id) { latestAccount ->
            if (identityIndex != -1 && latestAccount.identities.getOrNull(identityIndex) != identity) {
                return@updateSync latestAccount
            }
            val identities = latestAccount.identities.toMutableList()
            if (identityIndex == -1) {
                identities.add(editedIdentity)
            } else {
                identities[identityIndex] = editedIdentity
            }
            applied = true
            latestAccount.copy(identities = identities)
        }

        if (stored == null || applied) {
            finish()
        } else {
            NativeNotice.make(nativeEditor, R.string.identity_edit_stale, NativeNotice.LENGTH_LONG).show()
        }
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
