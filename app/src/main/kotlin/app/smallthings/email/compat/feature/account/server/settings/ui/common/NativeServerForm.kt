package app.smallthings.email.compat.feature.account.server.settings.ui.common

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Bundle
import android.security.KeyChain
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.appcompat.R as AppCompatR
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.savedstate.SavedStateRegistryOwner
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.core.ui.theme.api.NativeToolbarBackAction
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.passwordGlyph
import app.smallthings.email.feature.account.server.settings.ui.common.AuthenticationError
import app.smallthings.email.feature.account.server.settings.ui.common.Authenticator
import app.smallthings.email.feature.account.server.settings.ui.common.BiometricAuthenticator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.thunderbird.components.core.outcome.Outcome
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.MailServerFormPresentation
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop
import org.smallthingz.ui.RaisedIconAction
import org.smallthingz.ui.ToolbarIconAction
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow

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
    private val dark get() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    private var palette = NativeReaderPalette.resolve(context, dark)
    private var errorInk = NativeSemanticPalette.resolve(context, dark).error
    private var backGestureActive = false
    private var discardBackCompletion = false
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
    private val titleView = nativeText(title, R.style.TextAppearance_Email_TitleLarge).apply {
        isAccessibilityHeading = true
    }
    private val backButton = NativeToolbarBackAction(context)
    private val topBar = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPaddingRelative(dp(4), 0, dp(16), 0)
        addView(backButton, LayoutParams(dp(48), dp(48)))
        addView(titleView, LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
    }
    private val pageBackdrop = NativeWindowBackdrop(palette.background, dark)
    private val toolbarBackdrop = NativeWindowBackdrop.foreground(palette.background, dark)
    private val footer = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }

    private val scroll = ScrollView(context).apply {
        isFillViewport = true
        addView(body, android.widget.FrameLayout.LayoutParams(-1, -2))
    }
    private val status = nativeText("", R.style.TextAppearance_Email_BodyMedium).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = GONE
    }
    private var loadState = ServerSettingsLoadState.Ready
    private var retryLoad: (() -> Unit)? = null
    private val nextButton = MaterialActionButton(context, MaterialActionButton.Role.FILLED) {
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
        dropdowns.beforeChoiceOpens = {
            if (backGestureActive) {
                translationX = 0f
                discardBackCompletion = true
            }
        }
        isFocusableInTouchMode = true
        addView(topBar, LayoutParams(-1, -2))
        addView(scroll, LayoutParams(-1, 0, 1f))
        addView(status, LayoutParams(-1, 0, 1f))
        retirement += nextButton::close
        footer.addView(nextButton)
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
            context.getString(if (failed) R.string.account_server_validation_retry else R.string.account_common_button_next),
            ready || failed, dark,
        )
    }

    fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()

    private fun nativeText(value: String, style: Int, muted: Boolean = false) = NativeRichTextView(context).apply {
        text = value
        fun refresh() {
            setTextAppearance(style)
            setTextColor(if (muted) palette.onSurfaceVariant else palette.onSurface)
        }
        refresh()
        paletteBindings += ::refresh
    }

    fun text(value: String) = nativeText(value, R.style.TextAppearance_Email_BodySmall, muted = true).apply {
        body.addView(this, itemLayout())
    }

    private fun itemLayout() = LayoutParams(-1, -2).apply { bottomMargin = dp(8) }

    private fun bindAppearance() {
        palette = NativeReaderPalette.resolve(context, dark)
        errorInk = NativeSemanticPalette.resolve(context, dark).error
        dropdowns.bindTheme()
        pageBackdrop.bind(palette.background, dark)
        toolbarBackdrop.bind(palette.background, dark)
        background = pageBackdrop
        topBar.background = toolbarBackdrop
        backButton.bind(onBack = back)
        body.setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
        footer.setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
        paletteBindings.forEach { it() }
        titleView.setTextColor(palette.pageInk().toInt())
        groups.forEach { it.view.bindPalette(palette, dark) }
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
        val editor = EditText(context).apply {
            id = View.generateViewId()
            inputType = input
            setSingleLine(true)
            setOnEditorActionListener { _, action, _ ->
                (action == EditorInfo.IME_ACTION_NEXT || action == EditorInfo.IME_ACTION_DONE) && focusFirstError()
            }
            // Keep pasted usernames intact so validation can identify an invalid login.
            if (role != ServerEditorRole.Username &&
                (input and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_NUMBER
            ) {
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
        val decoration = MailFormEditor(context, context.getString(role.label), editor,
            R.style.TextAppearance_Email_BodySmall, R.style.TextAppearance_Email_BodyLarge)
        paletteBindings += { decoration.bindPalette(palette, errorInk) }
        decoration.bindPalette(palette, errorInk)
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
        Toggle(nativeText(context.getString(label), R.style.TextAppearance_Email_BodyMedium), changed).also {
            body.addView(it, itemLayout())
            paletteBindings += it::bindAppearance
            retirement += it::close
        }

    inner class Toggle(private val labelView: TextView, changed: (Boolean) -> Unit) :
        SettingsToggleRow(this@NativeServerForm.context, labelView, null,
            SettingsSwitchMark(this@NativeServerForm.context, darkTheme = dark),
            onChanged = { value -> if (!binding) changed(value) }) {
        var isChecked: Boolean = false
            set(value) { field = value; bindAppearance() }
        init { bindAppearance() }
        fun bindAppearance() = bindToggle(isChecked, isEnabled, dark, resources.displayMetrics.density)
    }

    fun certificate(currentAlias: () -> String?, changed: (String?) -> Unit): Field {
        val field = field(ServerEditorRole.ClientCertificate) {}
        field.editor.keyListener = null
        field.editor.isFocusableInTouchMode = true
        field.editor.showSoftInputOnFocus = false
        field.editor.setOnClickListener {
            context.activity()?.let { activity ->
                KeyChain.choosePrivateKeyAlias(
                    activity, { alias -> activity.runOnUiThread { if (isAttachedToWindow && alias != null) changed(alias) } },
                    null, null, null, -1, currentAlias(),
                )
            }
        }
        val clear = ToolbarIconAction(context, requireNotNull(context.getDrawable(R.drawable.ic_close)),
            context.getString(R.string.account_server_clear_certificate), AppCompatR.attr.isLightTheme).apply {
            bindAction(true) { if (field.editor.isEnabled && currentAlias() != null) changed(null) }
        }
        field.decoration.setTrailingContent(clear)
        field.onBound = {
            clear.isEnabled = field.editor.isEnabled
            clear.visibility = if (currentAlias() == null) GONE else VISIBLE
        }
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
        lateinit var revealButton: RaisedIconAction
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
            if (revealButton.isSelected != shown) revealButton.setImageDrawable(context.passwordGlyph(shown))
            revealButton.imageTintList = ColorStateList.valueOf(if (field.hasError) errorInk else palette.onSurfaceVariant)
            revealButton.isEnabled = field.editor.isEnabled
            revealButton.contentDescription = context.getString(if (shown)
                R.string.account_server_settings_password_hide_action else R.string.account_server_settings_password_show_action)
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
        revealButton = RaisedIconAction(context, context.passwordGlyph(false),
            context.getString(R.string.account_server_settings_password_show_action), AppCompatR.attr.isLightTheme).apply {
            bindAction(true, ::togglePasswordVisibility)
        }
        field.decoration.setTrailingContent(revealButton)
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

    private fun restoreEditorFocus() {
        if (loadState != ServerSettingsLoadState.Ready) return
        val saved = pendingEditorFocus ?: return
        pendingEditorFocus = null
        val key = saved.getString("field") ?: return
        val field = fields.firstOrNull { it.role.stateKey == key && it.container.visibility == VISIBLE && it.editor.isEnabled } ?: return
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
            val keyboard = IntArray(fields.size) { index ->
                val field = fields[index]
                if (field.container.visibility == VISIBLE && field.editor.isEnabled && field.editor.keyListener != null) 1 else 0
            }
            val lostFocus = if (focused != null && (focused.container.visibility != VISIBLE || !focused.editor.isEnabled)) {
                fields.indexOf(focused)
            } else -1
            val replacement = MailServerFormPresentation.keyboardOrder(keyboard, lostFocus)
            keyboard.forEachIndexed { index, next ->
                if (next >= -1) {
                    val editor = fields[index].editor
                    editor.nextFocusForwardId = fields.getOrNull(next)?.editor?.id ?: View.NO_ID
                    editor.imeOptions = if (next < 0) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT
                }
            }
            if (loadState == ServerSettingsLoadState.Ready) fields.getOrNull(replacement)?.editor?.requestFocus()
            restoreEditorFocus()
        }
    }
    fun collect(joinIdentityRows: Boolean = false, block: suspend CoroutineScope.() -> Unit) {
        assembleGroups(joinIdentityRows)
        var job: Job? = null
        val callback = object : OnBackPressedCallback(true) {
            override fun handleOnBackStarted(backEvent: BackEventCompat) {
                backGestureActive = true
                discardBackCompletion = false
                translationX = 0f
            }
            override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                if (discardBackCompletion || !android.animation.ValueAnimator.areAnimatorsEnabled()) return
                val sign = if (backEvent.swipeEdge == BackEventCompat.EDGE_LEFT) 1 else -1
                translationX = sign * dp(32) * backEvent.progress.coerceIn(0f, 1f)
            }
            override fun handleOnBackCancelled() {
                backGestureActive = false
                discardBackCompletion = false
                translationX = 0f
            }
            override fun handleOnBackPressed() {
                translationX = 0f
                backGestureActive = false
                if (discardBackCompletion) discardBackCompletion = false else back()
            }
        }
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
                backGestureActive = false
                discardBackCompletion = false
                translationX = 0f
                callback.remove()
                owner.lifecycle.removeObserver(formLifecycle)
                dropdowns.dismiss()
                job?.cancel()
                job = null
                cleanups.forEach { it() }
            }
        })
    }
    private data class GroupBinding(val view: MailFormGroup, val rows: List<View>)

    private fun assembleGroups(identityOnly: Boolean) {
        if (groupsBuilt) return
        groupsBuilt = true
        val children = List(body.childCount, body::getChildAt)
        body.removeAllViews()
        val groupIds = IntArray(children.size) { index ->
            when (children[index]) {
                is MailFormEditor -> MailServerFormPresentation.EDITOR
                is NativeServerChoiceField<*>, is Toggle -> MailServerFormPresentation.OPTION
                else -> MailServerFormPresentation.STANDALONE
            }
        }
        MailServerFormPresentation.groupRows(groupIds, identityOnly)
        var group: MailFormGroup? = null
        children.forEachIndexed { index, row ->
            val id = groupIds[index]
            if (id == 0) body.addView(row, itemLayout())
            else {
                if (index == 0 || id != groupIds[index - 1]) {
                    group = MailFormGroup(context).also {
                        it.bindPalette(palette, dark)
                        body.addView(it, itemLayout())
                    }
                }
                checkNotNull(group).addView(row, LayoutParams(-1, -2))
            }
        }
        for (i in 0 until body.childCount) {
            val view = body.getChildAt(i) as? MailFormGroup ?: continue
            groups += GroupBinding(view, List(view.childCount, view::getChildAt))
        }
        updateVisibleGroups()
    }

    private fun updateVisibleGroups() {
        groups.forEach { group ->
            val visible = group.rows.filter { it.visibility != GONE }
            group.view.visibility = if (visible.isEmpty()) GONE else VISIBLE
            visible.forEachIndexed { index, row ->
                if (row is NativeServerChoiceField<*>) row.setGroupEdges(index == 0, index == visible.lastIndex)
            }
        }
    }

    class Field(val role: ServerEditorRole, val container: MailFormEditor, val editor: EditText) {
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
