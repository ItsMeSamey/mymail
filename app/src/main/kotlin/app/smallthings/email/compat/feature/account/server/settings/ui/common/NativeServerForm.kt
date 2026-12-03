package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Bundle
import android.security.KeyChain
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.view.inputmethod.EditorInfo
import android.view.Gravity
import android.view.View
import app.smallthings.email.core.ui.theme.api.bindPasswordGlyph
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import smallthingz.ui.components.NativeBackPreview
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.savedstate.SavedStateRegistryOwner
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.NativeToolbarBackAction
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.ReverbStartTopBarLayout
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.feature.account.server.settings.ui.common.AuthenticationError
import app.smallthings.email.feature.account.server.settings.ui.common.Authenticator
import app.smallthings.email.feature.account.server.settings.ui.common.BiometricAuthenticator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.thunderbird.components.core.outcome.Outcome
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeLabeledTextField
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextField
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.components.NativeToggleRow
import smallthingz.ui.components.NativeToolbarBackground
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import app.smallthings.email.android.R as CommonR

/** Keys are saved in an entry's transient view state and stay stable across resource optimization. */
internal enum class ServerEditorRole(val stateKey: String, @androidx.annotation.StringRes val label: Int) {
    Server("server", R.string.account_server_settings_server_label),
    Port("port", R.string.account_server_settings_port_label),
    Username("username", R.string.account_server_settings_username_label),
    Password("password", R.string.account_server_settings_password_input_label),
    ClientCertificate("client-certificate", R.string.account_server_settings_client_certificate_label),
    ImapPrefix("imap-prefix", R.string.account_server_settings_incoming_imap_prefix_label),
    ClientName("client-name", R.string.account_server_settings_client_name),
    ClientVersion("client-version", R.string.account_server_settings_client_version),
    OAuthClientId("oauth-client-id", R.string.account_server_settings_oauth_client),
    OAuthRedirectUri("oauth-redirect-uri", R.string.account_server_settings_oauth_redirect),
}

/** Retained controls preserve text selection and keyboard focus across state updates. */
internal class NativeServerForm(
    context: Context, title: String, private val owner: LifecycleOwner,
    private val back: () -> Unit, next: () -> Unit,
) : LinearLayout(context) {
    private var ui = context.reverbUiEnvironment()
    private val dropdowns = ReverbDropdownOwner(this) { owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
    private val paletteBindings = mutableListOf<() -> Unit>()
    private val cleanups = mutableListOf<() -> Unit>()
    private val retirement = mutableListOf<() -> Unit>()
    private val groups = mutableListOf<GroupBinding>()
    private val fields = mutableListOf<Field>()
    private var groupsBuilt = false
    private var binding = false
    private var pendingEditorFocus: Bundle? = null
    val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val titleView = ParagraphView(context, ui.appearance.typography[ui.appearance.toolbars.centeredTitleRole],
        ui.textDensity, ui.fontResolver, ui.appearance.toolbars.contentColor(ui.colors)).apply {
            setText(title)
            isAccessibilityHeading = true
        }
    private val backButton = NativeToolbarBackAction(context, ui)
    private val topBar = ReverbStartTopBarLayout(context, ui.textDensity.density,
        backButton, titleView, Space(context), ui.appearance.toolbars)
    private val pageBackdrop = ui.appearance.backdrops.attachPage(this, ui.colors)
    private val toolbarBackdrop = NativeToolbarBackground(topBar, ui.appearance.toolbars,
        ui.appearance.toolbars.backgroundColor(ui.colors))
    private val footer = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }

    private val scroll = ScrollView(context).apply {
        isFillViewport = true
        addView(body, android.widget.FrameLayout.LayoutParams(-1, -2))
    }
    private val status = nativeText("", NativeTypographyRole.BODY_MEDIUM).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = GONE
    }
    private var loadState = ServerSettingsLoadState.Ready
    private var retryLoad: (() -> Unit)? = null
    private val nextButton = button(context.getString(CommonR.string.account_common_button_next), true) {
        val retry = retryLoad
        if (retry != null) retry() else {
            next()
            post {
                if (isAttachedToWindow && isShown) {
                    focusFirstError()
                }
            }
        }
    }

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        addView(topBar, LayoutParams(-1, -2))
        addView(scroll, LayoutParams(-1, 0, 1f))
        addView(status, LayoutParams(-1, 0, 1f))
        footer.addView(NativeButtonTouchTarget(nextButton))
        addView(footer, LayoutParams(-1, -2))
        bindAppearance()
    }

    private val formLifecycle = object : LifecycleEventObserver {
        override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
            if (event == Lifecycle.Event.ON_STOP) {
                dropdowns.dismiss()
                cleanups.forEach { it() }
            }
            if (event == Lifecycle.Event.ON_DESTROY) {
                dropdowns.close()
                cleanups.forEach { it() }
                retirement.forEach { it() }
                cleanups.clear()
                retirement.clear()
                paletteBindings.clear()
                groups.clear()
                source.lifecycle.removeObserver(this)
            }
        }
    }

    fun showLoadState(state: ServerSettingsLoadState, retry: () -> Unit) {
        if (loadState == state) return
        loadState = state
        retryLoad = retry.takeIf { state == ServerSettingsLoadState.Failed }
        bindLoadState()
    }

    private fun bindLoadState() {
        val state = loadState
        val ready = state == ServerSettingsLoadState.Ready
        val failed = state == ServerSettingsLoadState.Failed
        scroll.visibility = if (ready) VISIBLE else GONE
        status.visibility = if (ready) GONE else VISIBLE
        if (!ready) status.text = context.getString(if (failed) R.string.generic_loading_error else R.string.account_server_loading)
        nextButton.bind(
            context.getString(if (failed) R.string.account_server_validation_retry else CommonR.string.account_common_button_next),
            ready || failed, ui.colors.buttonPalette,
        )
    }

    fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()

    private fun textStyle(role: NativeTypographyRole): NativeTextStyle {
        val style = ui.appearance.typography[role]
        return NativeTextStyle(
            sizeSp = if (style.fontSize.isSp) style.fontSize.value else role.style.fontSizeSp,
            lineHeightSp = if (style.lineHeight.isSp) style.lineHeight.value else null,
            weight = style.fontWeight?.weight ?: role.style.fontWeight,
            letterSpacingSp = if (style.letterSpacing.isSp) style.letterSpacing.value else null,
            includeFontPadding = style.platformStyle?.includeFontPadding,
            lineHeightStyle = style.lineHeightStyle,
        )
    }

    private fun nativeText(value: String, role: NativeTypographyRole, muted: Boolean = false, grouped: Boolean = false): NativeText {
        val text = NativeText(context, if (grouped) ui.colors.settingsControls else ui.colors.pageControls,
            textStyle(role), if (muted) NativeTextRole.MUTED else NativeTextRole.CONTENT).apply { this.text = value }
        paletteBindings += {
            text.applyPalette(if (grouped) ui.colors.settingsControls else ui.colors.pageControls)
            text.applyStyle(textStyle(role))
        }
        return text
    }

    fun button(label: String, filled: Boolean = false, action: () -> Unit) =
        NativeMaterialButtonView(context,
            if (filled) ui.appearance.buttons.filled else ui.appearance.buttons.neutralText,
            ui.textDensity, ui.fontResolver, onClick = action,
        ).apply {
            bind(label, true, ui.colors.buttonPalette)
            retirement += this::close
            paletteBindings += {
                bindTypography(ui.textDensity, ui.fontResolver)
                bind(label, isEnabled, ui.colors.buttonPalette)
            }
        }

    fun text(value: String) = nativeText(value, NativeTypographyRole.BODY_SMALL, muted = true).apply {
        body.addView(this, itemLayout())
    }

    private fun itemLayout() = LayoutParams(-1, -2).apply {
        bottomMargin = dp(ui.appearance.settingsSelectors.recordingSection.bodyGapDp)
    }

    private fun bindAppearance() {
        ui = context.reverbUiEnvironment()
        dropdowns.bindTheme(ui)
        ui.appearance.backdrops.bindPage(pageBackdrop, ui.colors)
        toolbarBackdrop.bind(ui.appearance.toolbars, ui.appearance.toolbars.backgroundColor(ui.colors))
        backButton.bind(ui, onBack = back)
        topBar.bindStartStyle(ui.textDensity.density, ui.appearance.toolbars)
        titleView.setTypography(ui.appearance.typography[ui.appearance.toolbars.centeredTitleRole], ui.textDensity, ui.fontResolver)
        titleView.animateTextColor(ui.appearance.toolbars.contentColor(ui.colors))
        val layout = ui.appearance.settingsSelectors.recordingSection
        body.setPadding(dp(layout.sideInsetDp), dp(layout.bodyGapDp), dp(layout.sideInsetDp), dp(layout.bodyGapDp))
        footer.setPadding(dp(layout.sideInsetDp), dp(ui.appearance.settingsSelectors.retentionSection.stackedGapDp),
            dp(layout.sideInsetDp), dp(layout.bodyGapDp))
        paletteBindings.forEach { it() }
        groups.forEach { it.bindPalette() }
        bindLoadState()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    private fun focusFirstError(): Boolean = fields.firstOrNull {
        it.hasError && it.editor.isShown && it.editor.isEnabled && it.editor.keyListener != null
    }?.editor?.requestFocus() == true

    fun field(role: ServerEditorRole, input: Int = InputType.TYPE_CLASS_TEXT, changed: (String) -> Unit): Field {
        val editor = NativeTextField(context, ui.colors.pageControls).apply {
            id = View.generateViewId()
            inputType = input
            setSingleLine(true)
            setOnEditorActionListener { _, action, _ ->
                (action == EditorInfo.IME_ACTION_NEXT || action == EditorInfo.IME_ACTION_DONE) && focusFirstError()
            }
            if ((input and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_NUMBER) {
                filters = filters + InputFilter { source, start, end, _, _, _ ->
                    if (binding || (start until end).none { source[it] == '\r' || source[it] == '\n' }) null
                    else SpannableStringBuilder(source.subSequence(start, end)).apply {
                        for (index in length - 1 downTo 0) {
                            if (this[index] == '\r' || this[index] == '\n') delete(index, index + 1)
                        }
                    }
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { if (!binding) changed(s.toString()) }
            })
        }
        // Applying the recipe after inputType also restores native SansSerif password typography.
        val decoration = ui.appearance.joinedFields.createField(context, ui.colors,
            context.getString(role.label), editor)
        body.addView(decoration, itemLayout())
        return Field(role, decoration, editor).also(fields::add)
    }

    fun <T> selector(
        label: Int, options: () -> List<T>, display: (T) -> String,
        selected: () -> T, changed: (T) -> Unit,
    ) = NativeServerChoiceField(context, dropdowns, owner, context.getString(label), options, selected, display, changed).also {
        body.addView(it, itemLayout())
        retirement += it::close
        paletteBindings += it::refreshAppearance
    }

    fun toggle(label: Int, changed: (Boolean) -> Unit) =
        Toggle(nativeText(context.getString(label), NativeTypographyRole.BODY_MEDIUM, grouped = true), changed).also {
            body.addView(it, itemLayout())
            paletteBindings += it::bindAppearance
            retirement += it::close
        }

    inner class Toggle(private val labelView: NativeText, changed: (Boolean) -> Unit) :
        NativeToggleRow(this@NativeServerForm.context, labelView, null,
            NativeMaterialSwitchView(this@NativeServerForm.context, ui.colors),
            onChanged = { value -> if (!binding) changed(value) }) {
        var isChecked: Boolean = false
            set(value) { field = value; bindAppearance() }
        init { bindAppearance() }
        fun bindAppearance() = bindToggle(isChecked, isEnabled, ui.colors, ui.textDensity.density)
    }

    fun certificate(currentAlias: () -> String?, changed: (String?) -> Unit): Field {
        val field = field(ServerEditorRole.ClientCertificate) {}
        field.editor.keyListener = null
        field.editor.showSoftInputOnFocus = false
        field.editor.setOnClickListener {
            context.activity()?.let { activity ->
                KeyChain.choosePrivateKeyAlias(
                    activity, { alias -> activity.runOnUiThread { if (isAttachedToWindow && alias != null) changed(alias) } },
                    null, null, null, -1, currentAlias(),
                )
            }
        }
        val clear = NativeButtonTouchTarget(button(context.getString(R.string.account_server_clear_certificate)) {
            if (field.editor.isEnabled && currentAlias() != null) changed(null)
        })
        field.decoration.setTrailingContent(clear)
        field.onBound = { clear.visibility = if (currentAlias() == null) GONE else VISIBLE }
        return field
    }
    fun password(mode: InteractionMode, authenticator: Authenticator? = null, changed: (String) -> Unit): Field {
        val field = field(ServerEditorRole.Password,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, changed)
        field.editor.isSaveEnabled = false
        field.editor.setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
        var visible = false
        var authenticated = false
        var authJob: Job? = null
        val warning = PasswordAuthenticationWarning(owner.lifecycleScope) { error ->
            field.setWarning(error?.let {
                context.getString(when (it) {
                    AuthenticationError.NotAvailable -> R.string.account_server_settings_password_authentication_screen_lock_required
                    AuthenticationError.Failed -> R.string.account_server_settings_password_authentication_failed
                    AuthenticationError.UnableToStart -> R.string.account_server_settings_password_authentication_unable_to_start
                })
            })
        }
        val activity = context.activity()
        val wasSecure = (activity?.window?.attributes?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE != 0
        val eye = android.widget.ImageView(context)
        lateinit var revealButton: NativeMaterialButtonView
        fun reveal(value: Boolean) {
            visible = value
            val shown = value && field.editor.isEnabled && field.container.visibility == VISIBLE
            val selection = field.editor.selectionStart
            val selectionEnd = field.editor.selectionEnd
            val transformation = if (shown) null else PasswordTransformationMethod.getInstance()
            if (field.editor.transformationMethod !== transformation) {
                field.editor.transformationMethod = transformation
                field.editor.setSelection(selection.coerceIn(0, field.editor.length()),
                    selectionEnd.coerceIn(0, field.editor.length()))
            }
            if (shown) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            else if (!wasSecure) activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            eye.bindPasswordGlyph(visible = shown)
            revealButton.bindTypography(ui.textDensity, ui.fontResolver)
            revealButton.bind("", field.editor.isEnabled, ui.colors.buttonPalette)
            revealButton.contentDescription = context.getString(if (shown)
                R.string.account_server_settings_password_hide_action else R.string.account_server_settings_password_show_action)
            revealButton.setLeadingImageTint(if (field.hasError) ui.colors.error else ui.colors.muted)
            revealButton.isSelected = shown
        }
        fun togglePasswordVisibility() {
            if (visible || authenticated || mode == InteractionMode.Create) {
                warning.show(null)
                reveal(!visible)
            } else if (authJob?.isActive != true) {
                val fragmentActivity = activity as? FragmentActivity
                if (fragmentActivity == null && authenticator == null) {
                    warning.show(AuthenticationError.UnableToStart)
                } else {
                    authJob = owner.lifecycleScope.launch {
                        val passwordAuthenticator = authenticator ?: BiometricAuthenticator(requireNotNull(fragmentActivity),
                            context.getString(R.string.account_server_settings_password_authentication_title),
                            context.getString(R.string.account_server_settings_password_authentication_subtitle))
                        when (val result = passwordAuthenticator.authenticate()) {
                            is Outcome.Success -> if (isAttachedToWindow) {
                                warning.show(null)
                                authenticated = true
                                reveal(true)
                            }
                            is Outcome.Failure -> if (isAttachedToWindow) warning.show(result.error)
                        }
                    }
                }
            }
        }
        revealButton = NativeMaterialButtonView(context, ui.appearance.buttons.raisedIcon,
            ui.textDensity, ui.fontResolver, onClick = ::togglePasswordVisibility).apply { setLeadingView(eye) }
        field.decoration.setTrailingContent(NativeButtonTouchTarget(revealButton))
        retirement += revealButton::close
        field.onBound = {
            if (field.container.visibility != VISIBLE) {
                authJob?.cancel()
                authenticated = false
                warning.reset()
            }
            reveal(visible && field.container.visibility == VISIBLE)
        }
        reveal(false)
        paletteBindings += { reveal(visible) }
        cleanups += {
            authJob?.cancel()
            warning.reset()
            authenticated = false
            reveal(false)
        }
        return field
    }
    /** Each navigation entry owns its own registry. Draft values continue to come from its ViewModel. */
    fun retainEditorFocus(route: String) {
        val registry = (owner as? SavedStateRegistryOwner)?.savedStateRegistry ?: return
        val key = "server-editor-focus/$route"
        addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                pendingEditorFocus = registry.consumeRestoredStateForKey(key)
                registry.registerSavedStateProvider(key) {
                    pendingEditorFocus ?: Bundle().apply {
                        val field = fields.firstOrNull { it.editor.hasFocus() } ?: return@apply
                        putString("field", field.role.stateKey)
                        if (field.editor.isSaveEnabled) {
                            putInt("start", field.editor.selectionStart)
                            putInt("end", field.editor.selectionEnd)
                        }
                    }
                }
            }
            override fun onViewDetachedFromWindow(view: View) {
                registry.unregisterSavedStateProvider(key)
            }
        })
    }

    private fun restoreEditorFocus(editors: List<Field>) {
        if (loadState != ServerSettingsLoadState.Ready) return
        val saved = pendingEditorFocus ?: return
        pendingEditorFocus = null
        val key = saved.getString("field") ?: return
        val field = editors.firstOrNull { it.role.stateKey == key } ?: return
        if (!field.editor.requestFocus() || !field.editor.isSaveEnabled || !saved.containsKey("start")) return
        val length = field.editor.length()
        field.editor.setSelection(saved.getInt("start").coerceIn(0, length), saved.getInt("end").coerceIn(0, length))
    }

    fun bind(block: () -> Unit) {
        val focused = fields.firstOrNull { it.editor.hasFocus() }
        binding = true
        try { block() } finally {
            binding = false
            updateVisibleGroups()
            val editors = fields.filter { it.container.visibility == VISIBLE && it.editor.isEnabled && it.editor.keyListener != null }
            editors.forEachIndexed { index, field ->
                val following = editors.getOrNull(index + 1)?.editor
                field.editor.nextFocusForwardId = following?.id ?: View.NO_ID
                field.editor.imeOptions = if (following == null) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT
            }
            if (focused != null && focused !in editors && loadState == ServerSettingsLoadState.Ready) {
                val next = fields.drop(fields.indexOf(focused) + 1).firstOrNull { it in editors }
                (next ?: editors.lastOrNull())?.editor?.requestFocus()
            }
            restoreEditorFocus(editors)
        }
    }
    fun collect(joinIdentityRows: Boolean = false, block: suspend CoroutineScope.() -> Unit) {
        if (joinIdentityRows) assembleIdentityGroup() else assembleGroups()
        var job: Job? = null
        val callback = NativeBackPreview(true, target = { this }) { back() }
        val dispatcher = (context.activity() as? OnBackPressedDispatcherOwner)?.onBackPressedDispatcher
        addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return
                owner.lifecycle.addObserver(formLifecycle)
                dispatcher?.addCallback(owner, callback)
                job = owner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
                    owner.repeatOnLifecycle(Lifecycle.State.STARTED, block)
                }
                job?.start()
            }
            override fun onViewDetachedFromWindow(v: View) {
                callback.remove()
                owner.lifecycle.removeObserver(formLifecycle)
                dropdowns.dismiss()
                job?.cancel()
                job = null
                cleanups.forEach { it() }
            }
        })
    }
    private data class GroupBinding(
        val view: NativeGroupLayout, val rows: List<View>, val bindPalette: () -> Unit,
    )

    private fun assembleIdentityGroup() {
        if (groupsBuilt) return
        groupsBuilt = true
        val rows = List(body.childCount, body::getChildAt)
        body.removeAllViews()
        val fields = rows.filterIsInstance<NativeLabeledTextField>()
        val joined = ui.appearance.joinedFields.createGroup(context, ui.colors, *fields.toTypedArray())
        rows.forEachIndexed { index, row ->
            if (row !is NativeLabeledTextField) joined.view.addRow(index, row, NativeGroupLayout.LayoutParams(-1, -2))
        }
        groups += GroupBinding(joined.view, rows) { joined.bindPalette(ui.colors) }
        body.addView(joined.view, itemLayout())
        updateVisibleGroups()
    }

    private fun assembleGroups() {
        if (groupsBuilt) return
        groupsBuilt = true
        var index = 0
        while (index < body.childCount) {
            val first = body.getChildAt(index)
            val fields = first is NativeLabeledTextField
            val choices = first is Toggle || first is NativeServerChoiceField<*>
            if (!fields && !choices) { index++; continue }
            val rows = mutableListOf<View>()
            while (index < body.childCount) {
                val row = body.getChildAt(index)
                if ((fields && row !is NativeLabeledTextField) || (choices && row !is Toggle && row !is NativeServerChoiceField<*>)) break
                body.removeViewAt(index)
                rows += row
            }
            val group = if (fields) {
                val joined = ui.appearance.joinedFields.createGroup(context, ui.colors,
                    *rows.filterIsInstance<NativeLabeledTextField>().toTypedArray())
                GroupBinding(joined.view, rows) { joined.bindPalette(ui.colors) }
            } else {
                val recipe = ui.appearance.groupSurfaces.settingsGroup
                val view = recipe.create(context)
                rows.forEach { view.addRow(it, NativeGroupLayout.LayoutParams(-1, -2)) }
                recipe.bind(view, ui.colors)
                GroupBinding(view, rows) { recipe.bind(view, ui.colors) }
            }
            groups += group
            body.addView(group.view, index, itemLayout())
            index++
        }
        updateVisibleGroups()
    }

    private fun updateVisibleGroups() {
        groups.forEach { group ->
            var hasVisibleRow = false
            var dividersChanged = false
            group.rows.forEach { row ->
                val visible = row.visibility != View.GONE
                val params = row.layoutParams as NativeGroupLayout.LayoutParams
                val divider = visible && hasVisibleRow
                if (params.dividerTop != divider) {
                    params.dividerTop = divider
                    dividersChanged = true
                }
                if (visible) hasVisibleRow = true
            }
            group.view.visibility = if (hasVisibleRow) View.VISIBLE else View.GONE
            if (dividersChanged) {
                group.view.requestLayout()
                group.view.invalidate()
            }
        }
    }

    class Field(val role: ServerEditorRole, val container: NativeLabeledTextField, val editor: NativeTextField) {
        val decoration get() = container
        var onBound: (() -> Unit)? = null
        var hasError = false
            private set

        fun setWarning(message: String?) = decoration.setSupportingText(message)

        fun bind(value: String, error: String? = null, visible: Boolean = true, enabled: Boolean = true) {
            container.visibility = if (visible) View.VISIBLE else View.GONE
            decoration.isEnabled = enabled
            decoration.setEditorEnabled(enabled)
            if (editor.text.toString() != value) {
                val start = editor.selectionStart
                val end = editor.selectionEnd
                editor.setText(value)
                editor.setSelection(start.coerceIn(0, value.length), end.coerceIn(0, value.length))
            }
            hasError = error != null
            decoration.setError(error)
            onBound?.invoke()
        }
    }
}
private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.takeIf { it !== this }?.activity()
    else -> null
}
