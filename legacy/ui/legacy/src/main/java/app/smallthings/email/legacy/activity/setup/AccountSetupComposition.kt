package app.smallthings.email.legacy.activity.setup

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Effect
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Event
import app.smallthings.email.legacy.activity.setup.signature.SignatureContent
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.base.BaseActivity
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf
import smallthingz.ui.components.NativeLabeledTextField
import smallthingz.ui.components.NativeLabeledTextFieldStyle
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextFieldStyle
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.components.NativeTextStyle
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.core.ui.theme.api.nativeBackIcon

class AccountSetupComposition : BaseActivity() {
    private val viewModel: AccountSetupCompositionViewModel by viewModel {
        parametersOf(requireNotNull(intent.getStringExtra(EXTRA_ACCOUNT)) { "Missing account UUID" })
    }

    private lateinit var signature: SignatureContent
    private lateinit var senderName: NativeLabeledTextField
    private lateinit var senderEmail: NativeLabeledTextField
    private lateinit var bccEmail: NativeLabeledTextField
    private lateinit var saveButton: NativeText
    private var binding = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val colors = nativeColorScheme()
        val fieldStyle = NativeLabeledTextFieldStyle(
            errorColor = colors.error,
            editorStyle = NativeTextFieldStyle(
                radiusDp = 4f,
                minHeightDp = 56f,
                verticalPaddingDp = 16f,
                textStyle = NativeTextStyle(16f, 24f, letterSpacingSp = .5f),
            ),
            containerColor = colors.surface,
        )
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.surface)
        }
        val backButton = ImageButton(this).apply {
            setImageDrawable(nativeBackIcon())
            imageTintList = android.content.res.ColorStateList.valueOf(colors.ink)
            contentDescription = getString(androidx.appcompat.R.string.abc_action_bar_up_description)
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setOnClickListener { viewModel.event(Event.BackPressed) }
        }
        saveButton = NativeText(
            this, colors.pageControls, NativeTextStyle(14f, 20f, weight = 500), NativeTextRole.ACCENT,
        ).apply {
            text = getString(R.string.edit_identity_save)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(12), 0, dp(12), 0)
            isFocusable = true
            isEnabled = savedInstanceState?.getBoolean(SAVE_ENABLED, true) ?: true
            setOnClickListener { viewModel.event(Event.SavePressed) }
        }
        val title = NativeText(this, colors.pageControls, NativeTextStyle(22f, 28f)).apply {
            text = getString(R.string.account_settings_composition_label)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
            addView(backButton, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(
                title,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(12)
                    marginEnd = dp(12)
                },
            )
            addView(saveButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
        }
        root.addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(32))
        }
        fun addField(label: Int, type: Int, event: (String) -> Event): NativeLabeledTextField {
            return NativeLabeledTextField(this, colors.pageControls, getString(label), fieldStyle).also { field ->
                field.editor.apply {
                    inputType = type
                    setSingleLine(true)
                    doAfterTextChanged { if (!binding) viewModel.event(event(it?.toString().orEmpty())) }
                }
                content.addView(
                    field,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { setMargins(dp(16), dp(8), dp(16), dp(8)) },
                )
            }
        }
        senderName = addField(
            R.string.account_settings_name_label,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            { Event.SenderNameChange(it) },
        )
        val emailType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        senderEmail = addField(R.string.account_settings_email_label, emailType, { Event.SenderEmailChange(it) })
        bccEmail = addField(R.string.account_settings_always_bcc_label, emailType, { Event.BccEmailChange(it) })
        signature = SignatureContent(this, viewModel::event)
        content.addView(signature)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = viewModel.event(Event.BackPressed)
        })
        render(viewModel.state.value)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect(::render) }
                launch {
                    viewModel.collectEffects { effect ->
                        when (effect) {
                            is Effect.ToggleSaveButtonEnabled -> saveButton.isEnabled = effect.isEnabled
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
        // This ViewModel survives recreation; refresh themed HTML without reloading unsaved edits.
        viewModel.event(Event.AppearanceChanged)
    }

    private fun render(state: AccountSetupCompositionContract.State) {
        binding = true
        try {
            updateText(senderName, state.senderName)
            updateText(senderEmail, state.senderEmail)
            updateText(bccEmail, state.bccEmail)
            signature.bind(state)
        } finally {
            binding = false
        }
    }

    private fun updateText(field: NativeLabeledTextField, value: String) {
        if (field.editor.text.toString() != value) {
            val selection = field.editor.selectionStart.coerceAtLeast(0)
            field.editor.setText(value)
            field.editor.setSelection(selection.coerceAtMost(value.length))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(SAVE_ENABLED, saveButton.isEnabled)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        if (::signature.isInitialized) signature.close()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()

    companion object {
        private const val EXTRA_ACCOUNT = "account"
        private const val SAVE_ENABLED = "saveEnabled"

        fun actionEditCompositionSettings(context: Activity, accountId: String) {
            context.startActivity(
                Intent(context, AccountSetupComposition::class.java)
                    .setAction(Intent.ACTION_EDIT)
                    .putExtra(EXTRA_ACCOUNT, accountId),
            )
        }
    }
}
