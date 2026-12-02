package app.smallthings.email.compat.feature.account.setup.ui

import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersContract
import app.smallthings.email.core.ui.theme.api.ImmediateToolbarBackdrop
import app.smallthings.email.compat.feature.account.common.ui.AccountStatusContentKey
import app.smallthings.email.compat.feature.account.common.ui.NativeAccountStatusContent
import android.content.Context
import android.content.res.Configuration
import android.view.Choreographer
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.ReverbStartTopBarLayout
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import smallthingz.ui.components.NativeButtonRecipe
import smallthingz.ui.components.NativeCircularProgress
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale
import smallthingz.ui.platform.AndroidUiFrameClock
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.view.ParagraphView
import android.content.ContextWrapper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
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
import smallthingz.ui.components.NativeLabeledTextField
import smallthingz.ui.components.NativeLabeledTextFieldStyle
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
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
    var environment = context.reverbUiEnvironment()
        private set
    val appearance get() = environment.appearance
    val palette get() = environment.colors.pageControls
    private val backdrop = appearance.backdrops.attachPage(this, environment.colors)
    private val paletteBindings = mutableListOf<(ReverbUiEnvironment) -> Unit>()
    private val scopeJob = SupervisorJob()
    internal val uiScope = CoroutineScope(scopeJob + Dispatchers.Main.immediate)
    internal val frames = AndroidUiFrameClock(Choreographer.getInstance())
    private var closed = false
    private var stateContent: NativeAccountStatusContent? = null
    internal var routeOwner: LifecycleOwner? = null
        private set
    internal val dropdowns = ReverbDropdownOwner(this) {
        !closed && routeOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
    }
    val content = LinearLayout(context).apply {
        orientation = VERTICAL
        val section = appearance.settingsSelectors.recordingSection
        setPadding(dp(section.sideInsetDp), dp(section.bodyGapDp), dp(section.sideInsetDp), dp(section.bodyGapDp))
    }
    val backButton = recipeButton(context.getString(CommonR.string.account_common_button_back),
        appearance.buttons.footerBack, onBack)
    val nextButton = recipeButton(context.getString(CommonR.string.account_common_button_next),
        appearance.buttons.footerContinue) { onNext?.invoke() }

    init {
        orientation = VERTICAL
        val heading = ParagraphView(context, appearance.typography[appearance.toolbars.centeredTitleRole],
            environment.textDensity, environment.fontResolver, appearance.toolbars.contentColor(environment.colors)).apply {
            setText(title)
            isAccessibilityHeading = true
        }
        val header = ReverbStartTopBarLayout(context, environment.textDensity.density,
            Space(context), heading, Space(context), appearance.toolbars)
        val toolbarBackdrop = ImmediateToolbarBackdrop(header)
        onEnvironmentChanged { ui ->
            ui.appearance.backdrops.bindPage(backdrop, ui.colors)
            toolbarBackdrop.bind(ui)
            header.bindStartStyle(ui.textDensity.density, ui.appearance.toolbars)
            heading.setTypography(ui.appearance.typography[ui.appearance.toolbars.centeredTitleRole],
                ui.textDensity, ui.fontResolver)
            heading.setTextColor(ui.appearance.toolbars.contentColor(ui.colors))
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
        val footer = appearance.onboardingFooter
        val actions = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val visibleButtons = listOf(backButton, nextButton).filter { it.visibility != View.GONE }
                val gap = (footer.actionGapDp * environment.textDensity.density).roundToInt()
                val available = (View.MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - gap)
                    .coerceAtLeast(1)
                val buttonWidth = available / visibleButtons.size.coerceAtLeast(1)
                visibleButtons.forEach { button ->
                    button.layoutParams.height = button.intrinsicHeight(buttonWidth)
                        .coerceAtLeast(dp(appearance.buttons.footerContinue.minimumTouchTargetDp))
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            gravity = Gravity.CENTER_VERTICAL
            val side = dp(appearance.settingsSelectors.recordingSection.sideInsetDp)
            val gap = (footer.actionGapDp * environment.textDensity.density).roundToInt()
            setPadding(side, gap, side, gap)
            addView(backButton, LayoutParams(0, dp(appearance.buttons.footerBack.minimumTouchTargetDp), 1f))
            addView(View(context), LayoutParams(gap, 1))
            addView(nextButton, LayoutParams(0, dp(appearance.buttons.footerContinue.minimumTouchTargetDp), 1f))
        }
        nextButton.visibility = if (onNext == null) View.GONE else View.VISIBLE
        addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun onEnvironmentChanged(binding: (ReverbUiEnvironment) -> Unit) {
        paletteBindings += binding
        binding(environment)
    }

    private fun refreshEnvironment() {
        if (closed) return
        environment = context.reverbUiEnvironment()
        dropdowns.bindTheme(environment)
        paletteBindings.forEach { it(environment) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshEnvironment()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshEnvironment()
    }

    fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    fun label(value: CharSequence, size: Float = 16f): NativeText {
        val role = when {
            size >= 22f -> NativeTypographyRole.TITLE_LARGE
            size >= 16f -> NativeTypographyRole.BODY_LARGE
            size >= 14f -> NativeTypographyRole.BODY_MEDIUM
            else -> NativeTypographyRole.BODY_SMALL
        }
        return NativeText(context, palette, textStyle(role)).apply {
            text = value
            onEnvironmentChanged { ui ->
                applyPalette(ui.colors.pageControls)
                applyStyle(textStyle(role))
            }
        }
    }

    private fun textStyle(role: NativeTypographyRole): NativeTextStyle {
        val style = appearance.typography[role]
        return NativeTextStyle(
            sizeSp = style.fontSize.value,
            lineHeightSp = style.lineHeight.value,
            weight = style.fontWeight?.weight ?: 400,
            lineHeightStyle = style.lineHeightStyle,
        )
    }

    fun section(value: String) {
        add(label(value).apply { setPadding(0, dp(appearance.settingsSelectors.recordingSection.titleTopInsetDp), 0, 0) })
    }

    private fun recipeButton(value: String, recipe: NativeButtonRecipe, action: () -> Unit): NativeMaterialButtonView {
        lateinit var button: NativeMaterialButtonView
        button = NativeMaterialButtonView(context, recipe, environment.textDensity, environment.fontResolver,
            onClick = {
                // Native controls own their gesture jobs: admit only the current, visible route.
                if (!closed && button.isAttachedToWindow && button.isShown && button.isEnabled &&
                    routeOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
                ) action()
            }).apply {
            bind(value, true, environment.colors.buttonPalette)
            onEnvironmentChanged { ui ->
                bindTypography(ui.textDensity, ui.fontResolver)
                bind(label.getText().toString(), isEnabled, ui.colors.buttonPalette)
            }
        }
        return button
    }

    fun button(value: String, filled: Boolean = false, action: () -> Unit): NativeMaterialButtonView =
        recipeButton(value, if (filled) appearance.buttons.filled else appearance.buttons.neutralText, action)

    fun setNextEnabled(enabled: Boolean) {
        nextButton.bind(context.getString(CommonR.string.account_common_button_next), enabled, environment.colors.buttonPalette)
    }

    fun setBackEnabled(enabled: Boolean) {
        backButton.bind(context.getString(CommonR.string.account_common_button_back), enabled, environment.colors.buttonPalette)
    }

    fun add(view: View, gap: Int = appearance.settingsSelectors.recordingSection.bodyGapDp) {
        content.addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(gap)
        })
    }

    fun field(label: String, inputType: Int = InputType.TYPE_CLASS_TEXT,
        multiline: Boolean = false, changed: (String) -> Unit): SetupInput =
        SetupInput(this, label, inputType, multiline, changed).also { add(it.view) }

    fun <T> choice(label: String, selected: T, options: List<T>, optionLabel: (T) -> String,
        changed: (T) -> Unit): SetupChoice<T> =
        SetupChoice(this, label, selected, options, optionLabel, changed).also { add(it.view) }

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
        return SetupStatus(this).also { add(it.view) }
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
        scopeJob.cancel()
    }
}

internal class SetupInput(
    screen: NativeSetupScreen, label: String, inputType: Int, multiline: Boolean,
    changed: (String) -> Unit,
) {
    private var binding = false
    val view = NativeLabeledTextField(
        screen.context, screen.environment.colors.settingsControls, label,
        NativeLabeledTextFieldStyle(errorColor = screen.environment.colors.error),
    )
    init {
        screen.onEnvironmentChanged { ui ->
            view.applyPalette(ui.colors.settingsControls)
            view.applyStyle(NativeLabeledTextFieldStyle(errorColor = ui.colors.error))
        }
        view.editor.inputType = inputType
        view.editor.setSingleLine(!multiline)
        view.editor.doAfterTextChanged { if (!binding) changed(it?.toString().orEmpty()) }
    }
    fun bind(value: String, error: String? = null) {
        binding = true
        try {
            if (view.editor.text.toString() != value) {
                val selection = view.editor.selectionStart.coerceAtLeast(0)
                view.editor.setText(value)
                view.editor.setSelection(selection.coerceAtMost(value.length))
            }
            view.setError(error)
        } finally { binding = false }
    }
}

internal class SetupChoice<T>(
    private val screen: NativeSetupScreen,
    label: String,
    selected: T,
    options: List<T>,
    optionLabel: (T) -> String,
    changed: (T) -> Unit,
) {
    private var selected = selected
    private var options = options
    val view = NativeSetupChoiceField(screen.context, screen.dropdowns, label,
        options = { this.options }, selected = { this.selected }, display = optionLabel, onChanged = changed)
    init { screen.onEnvironmentChanged { view.bind() } }
    fun bind(selected: T, options: List<T> = this.options) {
        this.selected = selected
        this.options = options
        view.bind()
    }
}

internal class SetupStatus(private val screen: NativeSetupScreen) {
    private val style = screen.appearance.statusContent
    private val progress = NativeCircularProgress(screen.context, screen.environment.colors.primary,
        screen.frames, screen.uiScope, { readCachedAnimatorDurationScale(screen.context) })
    private val message = NativeText(screen.context, screen.palette, style.text)
    private var isError = false
    val view = LinearLayout(screen.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        val padding = (style.paddingDp * screen.environment.textDensity.density).roundToInt()
        setPadding(padding, padding, padding, padding)
        addView(progress, LinearLayout.LayoutParams(screen.dp(48), screen.dp(48)))
        addView(message, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = padding / 2 })
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    init {
        screen.onEnvironmentChanged { ui ->
            progress.setColor(ui.colors.primary)
            message.applyPalette(ui.colors.pageControls)
            message.applyStyle(ui.appearance.statusContent.text)
            message.setTextColor(if (isError) ui.colors.error else ui.colors.onSurface)
        }
    }
    fun bind(loading: Boolean, text: String?, error: Boolean = false) {
        isError = error
        view.visibility = if (loading || !text.isNullOrEmpty()) View.VISIBLE else View.GONE
        progress.visibility = if (loading) View.VISIBLE else View.GONE
        progress.setPresentationActive(loading)
        message.text = text
        message.setTextColor(if (error) screen.environment.colors.error else screen.palette.content)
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

internal fun View.setupBack(owner: LifecycleOwner, action: () -> Unit) {
    var current: Context? = context
    while (current != null && current !is OnBackPressedDispatcherOwner) {
        current = (current as? ContextWrapper)?.baseContext
    }
    (current as? OnBackPressedDispatcherOwner)?.onBackPressedDispatcher?.addCallback(
        owner, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() = action() },
    )
}

internal fun setupStatusContentKey(state: Any?): AccountStatusContentKey? = when (state) {
    is AccountAutoDiscoveryContract.State -> AccountStatusContentKey(state.isLoading, state.error)
    is CreateAccountContract.State -> AccountStatusContentKey(state.isLoading, state.error)
    is SpecialFoldersContract.State -> AccountStatusContentKey(state.isLoading, state.error)
    else -> null
}
