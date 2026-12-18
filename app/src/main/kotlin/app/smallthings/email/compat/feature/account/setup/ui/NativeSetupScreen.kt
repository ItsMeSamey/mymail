package app.smallthings.email.compat.feature.account.setup.ui

import app.smallthings.email.compat.feature.account.server.settings.ui.common.NativeServerChoiceField
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract
import app.smallthings.email.compat.feature.account.common.ui.AccountStatusContentKey
import app.smallthings.email.compat.feature.account.common.ui.NativeAccountStatusContent
import android.content.Context
import android.content.res.Configuration
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.mailCircularProgress
import app.smallthings.email.core.ui.theme.api.nativeProgressInk
import android.content.ContextWrapper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import androidx.appcompat.R as AppCompatR
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.MaterialActionButton.Role
import org.smallthingz.ui.NativeRichTextView
import kotlin.math.roundToInt
import app.smallthings.email.android.R as CommonR

/** Retained controls preserve focus, cursor selection and IME composition across state emissions. */
internal class NativeSetupScreen(
    context: Context,
    title: String,
    onBack: () -> Unit,
    onNext: (() -> Unit)?,
    scrollHeader: Boolean = false,
) : LinearLayout(context), AutoCloseable {
    val darkTheme get() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    var palette = NativeReaderPalette.resolve(context, darkTheme)
        private set
    var errorInk = NativeSemanticPalette.resolve(context, darkTheme).error
        private set
    val density get() = resources.displayMetrics.density
    private val backdrop = NativeWindowBackdrop(palette.background, darkTheme)
    private val paletteBindings = mutableListOf<(NativeSetupScreen) -> Unit>()
    private val statuses = mutableListOf<SetupStatus>()
    private var closed = false
    private var stateContent: NativeAccountStatusContent? = null
    internal var routeOwner: LifecycleOwner? = null
        private set
    internal val dropdowns = ReverbDropdownOwner(this) {
        !closed && routeOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
    }
    val content = LinearLayout(context).apply {
        orientation = VERTICAL
        setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
    }
    val backButton = recipeButton(context.getString(CommonR.string.account_common_button_back),
        Role.FOOTER_BACK, onBack)
    val nextButton = recipeButton(context.getString(CommonR.string.account_common_button_next),
        Role.FOOTER_CONTINUE) { onNext?.invoke() }

    init {
        orientation = VERTICAL
        val heading = label(title, 22f).apply { isAccessibilityHeading = true }
        val header = LinearLayout(context).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPaddingRelative(dp(16), 0, dp(16), 0)
            addView(heading, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val toolbarBackdrop = NativeWindowBackdrop.foreground(palette.background, darkTheme)
        background = backdrop
        header.background = toolbarBackdrop
        onEnvironmentChanged {
            backdrop.bind(palette.background, darkTheme)
            toolbarBackdrop.bind(palette.background, darkTheme)
            heading.setTextColor(palette.pageInk().toInt())
        }
        if (!scrollHeader) addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            val scrollingContent = if (scrollHeader) {
                LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                    addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))
                }
            } else content
            addView(scrollingContent, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        val actions = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val visibleButtons = listOf(backButton, nextButton).filter { it.visibility != View.GONE }
                val gap = dp(8)
                val available = (View.MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - gap)
                    .coerceAtLeast(1)
                val buttonWidth = available / visibleButtons.size.coerceAtLeast(1)
                visibleButtons.forEach { button ->
                    button.layoutParams.height = button.intrinsicHeight(buttonWidth)
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            gravity = Gravity.CENTER_VERTICAL
            val side = dp(16)
            val gap = dp(8)
            setPadding(side, gap, side, gap)
            addView(backButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(View(context), LayoutParams(gap, 1))
            addView(nextButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        nextButton.visibility = if (onNext == null) View.GONE else View.VISIBLE
        addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun onEnvironmentChanged(binding: (NativeSetupScreen) -> Unit) {
        paletteBindings += binding
        binding(this)
    }

    private fun refreshEnvironment() {
        if (closed) return
        palette = NativeReaderPalette.resolve(context, darkTheme)
        errorInk = NativeSemanticPalette.resolve(context, darkTheme).error
        dropdowns.bindTheme()
        paletteBindings.forEach { it(this) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshEnvironment()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        stateContent?.settleTransition()
        refreshEnvironment()
    }

    fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    fun label(value: CharSequence, size: Float = 16f): NativeRichTextView {
        val style = when {
            size >= 22f -> CommonR.style.TextAppearance_Email_TitleLarge
            size >= 16f -> CommonR.style.TextAppearance_Email_BodyLarge
            size >= 14f -> CommonR.style.TextAppearance_Email_BodyMedium
            else -> CommonR.style.TextAppearance_Email_BodySmall
        }
        return NativeRichTextView(context).apply {
            text = value
            setTextAppearance(style)
            onEnvironmentChanged { ui ->
                setTextColor(ui.palette.onSurface)
            }
        }
    }

    fun section(value: String) {
        add(label(value).apply { setPadding(0, dp(16), 0, 0) })
    }

    private fun recipeButton(value: String, role: Role, action: () -> Unit): MaterialActionButton {
        lateinit var button: MaterialActionButton
        button = MaterialActionButton(context, role) {
            if (!closed && button.isAttachedToWindow && button.isShown && button.isEnabled &&
                routeOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
            ) action()
        }
        button.bind(value, true, darkTheme)
        onEnvironmentChanged { ui -> button.bind(button.label, button.isEnabled, ui.darkTheme) }
        return button
    }

    fun button(value: String, filled: Boolean = false, action: () -> Unit): MaterialActionButton =
        recipeButton(value, if (filled) Role.FILLED else Role.NEUTRAL_TEXT, action)

    fun setNextEnabled(enabled: Boolean) {
        nextButton.bind(context.getString(CommonR.string.account_common_button_next), enabled, darkTheme)
    }

    fun setBackEnabled(enabled: Boolean) {
        backButton.bind(context.getString(CommonR.string.account_common_button_back), enabled, darkTheme)
    }

    fun add(view: View, gap: Int = 8) {
        content.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(gap)
        })
    }

    fun field(label: String, inputType: Int = InputType.TYPE_CLASS_TEXT,
        multiline: Boolean = false, changed: (String) -> Unit): SetupInput =
        SetupInput(this, label, inputType, multiline, changed).also { add(it.view) }

    fun <T> choice(owner: LifecycleOwner, label: String, selected: T, options: List<T>, optionLabel: (T) -> String,
        changed: (T) -> Unit): SetupChoice<T> =
        SetupChoice(this, owner, label, selected, options, optionLabel, changed).also { add(it.view) }

    fun status(): SetupStatus {
        if (stateContent == null) {
            // Reparent once during screen construction, before attachment. The same editors survive.
            val parent = content.parent as ViewGroup
            val index = parent.indexOfChild(content)
            val params = content.layoutParams
            parent.removeView(content)
            val host = NativeAccountStatusContent(context, content)
            stateContent = host
            parent.addView(host, index, params)
            routeOwner?.let(host::bindOwner)
        }
        return SetupStatus(this).also { statuses += it; add(it.view) }
    }

    internal fun <S> renderState(state: S, render: (S) -> Unit) {
        setupStatusContentKey(state)?.let { stateContent?.begin(it) }
        try {
            render(state)
        } finally {
            stateContent?.rendered()
        }
    }

    fun retireWith(owner: LifecycleOwner) {
        routeOwner = owner
        stateContent?.bindOwner(owner)
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) = dropdowns.dismiss()
            override fun onDestroy(owner: LifecycleOwner) {
                fun close(view: View) {
                    if (view is ViewGroup) for (i in 0 until view.childCount) close(view.getChildAt(i))
                    (view as? AutoCloseable)?.close()
                }
                close(this@NativeSetupScreen)
            }
        })
    }

    override fun close() {
        if (closed) return
        closed = true
        dropdowns.close()
        paletteBindings.clear()
        stateContent?.close()
        statuses.forEach { it.close() }
        statuses.clear()
    }
}

internal class SetupInput(
    screen: NativeSetupScreen, label: String, inputType: Int, multiline: Boolean,
    changed: (String) -> Unit,
) {
    private var binding = false
    val editor = object : android.widget.EditText(screen.context) {
        override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.hintText = label
        }
    }.apply {
        id = View.generateViewId()
        setSingleLine(!multiline)
        this.inputType = inputType
    }
    val view = MailFormEditor(screen.context, label, editor,
        CommonR.style.TextAppearance_Email_BodySmall, CommonR.style.TextAppearance_Email_BodyLarge)
    init {
        screen.onEnvironmentChanged { ui ->
            view.bindPalette(ui.palette, ui.errorInk)
        }
        editor.doAfterTextChanged { if (!binding) changed(it?.toString().orEmpty()) }
    }
    fun bind(value: String, error: String? = null) {
        binding = true
        try {
            if (editor.text.toString() != value) {
                val start = editor.selectionStart.coerceIn(0, value.length)
                val end = editor.selectionEnd.coerceIn(0, value.length)
                editor.setText(value)
                editor.setSelection(start, end)
            }
            view.setError(error)
        } finally { binding = false }
    }
}

internal class SetupChoice<T>(
    screen: NativeSetupScreen,
    owner: LifecycleOwner,
    label: String,
    selected: T,
    options: List<T>,
    optionLabel: (T) -> String,
    changed: (T) -> Unit,
) {
    private var selected = selected
    private var options = options
    val view = NativeServerChoiceField(screen.context, screen.dropdowns, owner, label,
        options = { this.options }, selected = { this.selected }, display = optionLabel, onChanged = changed)
    fun bind(selected: T, options: List<T> = this.options, visible: Boolean = true) {
        this.selected = selected
        this.options = options
        view.bind(visible = visible)
    }
}

internal class SetupStatus(private val screen: NativeSetupScreen) : AutoCloseable {
    private var closed = false
    private val progress = screen.context.mailCircularProgress()
    private val message = screen.label("", 16f)
    private var isError = false
    val view = LinearLayout(screen.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        val padding = screen.dp(16)
        setPadding(padding, padding, padding, padding)
        addView(progress, LinearLayout.LayoutParams(screen.dp(48), screen.dp(48)))
        addView(message, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = padding / 2 })
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    init {
        screen.onEnvironmentChanged { ui ->
            progress.setColor(screen.context.nativeProgressInk())
            message.setTextColor(if (isError) ui.errorInk else ui.palette.onSurface)
        }
    }
    override fun close() {
        closed = true
        progress.setPresentationActive(false)
    }

    fun bind(loading: Boolean, text: String?, error: Boolean = false) {
        if (closed) return
        isError = error
        view.visibility = if (loading || !text.isNullOrEmpty()) View.VISIBLE else View.GONE
        progress.visibility = if (loading) View.VISIBLE else View.GONE
        progress.setPresentationActive(loading)
        message.text = text
        message.setTextColor(if (error) screen.errorInk else screen.palette.onSurface)
    }
}

/** State/effect collectors stop when their view detaches or the route stops. */
internal fun <S, E, F> View.observeSetup(
    owner: LifecycleOwner,
    model: UnidirectionalViewModel<S, E, F>,
    effect: (F) -> Unit,
    render: (S) -> Unit,
    initialize: () -> Unit = {},
) {
    var job: Job? = null
    var initialized = false
    fun start() {
        if (job != null) return
        val observation = owner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch(start = CoroutineStart.UNDISPATCHED) { model.collectEffects(effect) }
                ensureActive()
                if (!isAttachedToWindow ||
                    !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                ) return@repeatOnLifecycle
                launch(start = CoroutineStart.UNDISPATCHED) {
                    model.state.collect { state ->
                        val screen = this@observeSetup as? NativeSetupScreen
                        if (screen == null) render(state) else screen.renderState(state, render)
                    }
                }
                ensureActive()
                // A queued navigation effect can synchronously detach this route.
                // Do not restart work after that effect has already completed the screen.
                if (!initialized && isAttachedToWindow &&
                    owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                ) {
                    initialized = true
                    initialize()
                }
            }
        }
        // Publish before start: pending effects can synchronously detach this view.
        job = observation
        observation.start()
    }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = start()
        override fun onViewDetachedFromWindow(v: View) { job?.cancel(); job = null }
    })
    if (isAttachedToWindow) start()
}

internal fun View.setupBack(owner: LifecycleOwner, action: () -> Unit) = setupBack(owner, null, action)

internal fun View.setupBack(owner: LifecycleOwner, dispatcherOwner: OnBackPressedDispatcherOwner?, action: () -> Unit) {
    var current: Context? = context
    while (current != null && current !is OnBackPressedDispatcherOwner) {
        current = (current as? ContextWrapper)?.baseContext
    }
    val dispatcher = (dispatcherOwner ?: current as? OnBackPressedDispatcherOwner)?.onBackPressedDispatcher ?: return
    var active = false
    var discarded = false
    val callback = object : OnBackPressedCallback(true) {
        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            active = true
            discarded = false
        }
        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            if (discarded || !android.animation.ValueAnimator.areAnimatorsEnabled()) return
            val direction = if (backEvent.swipeEdge == BackEventCompat.EDGE_LEFT) 1 else -1
            translationX = direction * 32f * resources.displayMetrics.density * backEvent.progress.coerceIn(0f, 1f)
        }
        override fun handleOnBackCancelled() {
            active = false
            discarded = false
            translationX = 0f
        }
        override fun handleOnBackPressed() {
            val deliver = !discarded
            handleOnBackCancelled()
            if (deliver) action()
        }
    }
    (this as? NativeSetupScreen)?.dropdowns?.beforeChoiceOpens = {
        if (active) {
            discarded = true
            translationX = 0f
        }
    }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = dispatcher.addCallback(owner, callback)
        override fun onViewDetachedFromWindow(v: View) {
            callback.handleOnBackCancelled()
            callback.remove()
        }
    })
    if (isAttachedToWindow) dispatcher.addCallback(owner, callback)
}

internal fun setupStatusContentKey(state: Any?): AccountStatusContentKey? = when (state) {
    is AccountAutoDiscoveryContract.State -> AccountStatusContentKey(state.isLoading, state.error)
    is CreateAccountContract.State -> AccountStatusContentKey(state.isLoading, state.error)
    is SpecialFoldersContract.State -> AccountStatusContentKey(state.isLoading, state.error)
    else -> null
}
