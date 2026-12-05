package app.smallthings.email.legacy.activity.setup

import android.app.Activity
import android.view.MenuItem
import app.smallthings.email.compat.feature.account.setup.ui.setupBack
import app.smallthings.email.core.ui.theme.api.nativeBackIcon
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailToolbar
import org.smallthingz.ui.NativeSurfaceMaterial
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.content.res.Configuration
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Effect
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Event
import app.smallthings.email.legacy.activity.setup.signature.SignatureContent
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf
import app.smallthings.email.feature.account.settings.impl.ui.AccountProfileField
import app.smallthings.email.feature.account.settings.impl.ui.AccountProfileFields

class AccountSetupComposition : BaseActivity() {
    private val viewModel: AccountSetupCompositionViewModel by viewModel {
        parametersOf(requireNotNull(intent.getStringExtra(EXTRA_ACCOUNT)) { "Missing account UUID" })
    }

    private lateinit var signature: SignatureContent
    private lateinit var senderName: AccountProfileField
    private lateinit var senderEmail: AccountProfileField
    private lateinit var bccEmail: AccountProfileField
    private lateinit var saveAction: MenuItem
    private lateinit var toolbar: NativeMailToolbar
    private var bindAppearance: (() -> Unit)? = null
    private var binding = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val backdrop = nativePageBackground()
        root.background = backdrop
        toolbar = NativeMailToolbar(this).apply {
            title = getString(R.string.account_settings_composition_label)
            navigationIcon = nativeBackIcon()
            navigationContentDescription = getString(androidx.appcompat.R.string.abc_action_bar_up_description)
            setNavigationOnClickListener { viewModel.event(Event.BackPressed) }
            saveAction = menu.add(0, R.string.edit_identity_save, 0, R.string.edit_identity_save).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                setOnMenuItemClickListener { viewModel.event(Event.SavePressed); true }
            }
        }
        root.addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(dp(16), dp(8), dp(16), dp(16))
        }
        fun addField(label: Int, type: Int, event: (String) -> Event): AccountProfileField =
            AccountProfileField(this, getString(label)).also { field ->
                field.editor.apply {
                    inputType = type
                    setSingleLine(true)
                    doAfterTextChanged { if (!binding) viewModel.event(event(it?.toString().orEmpty())) }
                }
            }
        senderName = addField(
            R.string.account_settings_name_label,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            { Event.SenderNameChange(it) },
        )
        val emailType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        senderEmail = addField(R.string.account_settings_email_label, emailType, { Event.SenderEmailChange(it) })
        senderEmail.editor.setOnFocusChangeListener { _, _ -> bindSenderError(viewModel.state.value) }
        bccEmail = addField(R.string.account_settings_always_bcc_label, emailType, { Event.BccEmailChange(it) })
        val addresses = AccountProfileFields(this, senderName, senderEmail, bccEmail)
        content.addView(addresses.view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        signature = SignatureContent(this, viewModel::event)
        content.addView(signature)
        bindAppearance = {
            val dark = nativeThemeIsDark()
            backdrop.bind(NativeSurfaceMaterial.pageColor(this, dark), dark)
            addresses.bindAppearance()
            toolbar.rebindEnvironment()
            bindSaveAction(viewModel.state.value.isSenderEmailValid)
            signature.bindAppearance()
        }
        bindAppearance?.invoke()
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
        root.setupBack(this) { viewModel.event(Event.BackPressed) }
        render(viewModel.state.value)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect(::render) }
                launch {
                    viewModel.collectEffects { effect ->
                        when (effect) {
                            Effect.DoneUpdatingAccount, Effect.Back -> {
                                if (!isFinishing) finish()
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        bindAppearance?.invoke()
        // This ViewModel survives recreation; refresh themed HTML without reloading unsaved edits.
        viewModel.event(Event.AppearanceChanged)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance?.invoke()
    }

    private fun render(state: AccountSetupCompositionContract.State) {
        binding = true
        try {
            updateText(senderName, state.senderName)
            updateText(senderEmail, state.senderEmail)
            bindSenderError(state)
            bindSaveAction(state.isSenderEmailValid)
            updateText(bccEmail, state.bccEmail)
            signature.bind(state)
        } finally {
            binding = false
        }
    }

    private fun updateText(field: AccountProfileField, value: String) {
        if (field.editor.text.toString() != value) {
            val selection = field.editor.selectionStart.coerceAtLeast(0)
            val end = field.editor.selectionEnd.coerceAtLeast(0)
            field.editor.setText(value)
            field.editor.setSelection(selection.coerceAtMost(value.length), end.coerceAtMost(value.length))
        }
    }

    private fun bindSaveAction(enabled: Boolean) {
        saveAction.isEnabled = enabled
    }

    private fun bindSenderError(state: AccountSetupCompositionContract.State) {
        senderEmail.view.setError(when {
            state.isSenderEmailValid || senderEmail.editor.hasFocus() -> null
            state.senderEmail.isBlank() -> getString(R.string.identity_email_required)
            else -> getString(R.string.identity_email_invalid)
        })
    }

    override fun onDestroy() {
        bindAppearance = null
        if (::toolbar.isInitialized) toolbar.close()
        if (::signature.isInitialized) signature.close()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()

    companion object {
        private const val EXTRA_ACCOUNT = "account"

        fun actionEditCompositionSettings(context: Activity, accountId: String) {
            context.startActivity(
                Intent(context, AccountSetupComposition::class.java)
                    .setAction(Intent.ACTION_EDIT)
                    .putExtra(EXTRA_ACCOUNT, accountId),
            )
        }
    }
}
