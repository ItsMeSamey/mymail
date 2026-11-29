package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import app.smallthings.email.core.ui.theme.api.ImmediateToolbarBackdrop
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Space
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.ViewModel
import app.smallthings.email.core.ui.theme.api.NativeToolbarBackAction
import app.smallthings.email.core.ui.theme.api.ReverbStartTopBarLayout
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.text.view.ParagraphView
import kotlin.math.roundToInt

fun SaveServerSettingsScreen(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    title: String,
    onNext: () -> Unit,
    onBack: () -> Unit,
    viewModel: ViewModel,
): View = NativeSaveServerSettingsScreen(context, lifecycleOwner, title, onNext, onBack, viewModel)

private class NativeSaveServerSettingsScreen(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
    title: String,
    private val onNext: () -> Unit,
    private val onBack: () -> Unit,
    private val viewModel: ViewModel,
) : LinearLayout(context) {
    private var ui = context.reverbUiEnvironment()
    private val appearance = ui.appearance
    private val content = SaveServerSettingsContent(context, lifecycleOwner)
    private val backLabel = context.getString(app.smallthings.email.compat.feature.account.common.R.string.account_common_button_back)
    private val backButton = NativeMaterialButtonView(
        context, appearance.buttons.neutralText, ui.textDensity, ui.fontResolver,
        onClick = { viewModel.event(Event.OnBackClicked) },
    )
    private val navigationButton = NativeToolbarBackAction(context, ui, backLabel)
    private val titleView = ParagraphView(context, appearance.typography[appearance.toolbars.centeredTitleRole],
        ui.textDensity, ui.fontResolver, appearance.toolbars.contentColor(ui.colors)).apply {
        setText(title)
        isAccessibilityHeading = true
    }
    private val toolbar = ReverbStartTopBarLayout(context, ui.textDensity.density,
        navigationButton, titleView, Space(context), appearance.toolbars)
    private val toolbarBackdrop = ImmediateToolbarBackdrop(toolbar)
    private val backdrop = appearance.backdrops.attachPage(this, ui.colors)
    private val footer = LinearLayout(context).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        addView(NativeButtonTouchTarget(backButton))
    }
    private var collection: Job? = null
    private var backCallback: OnBackPressedCallback? = null

    init {
        orientation = VERTICAL
        addView(toolbar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bindAppearance()
        lifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                backButton.close()
                navigationButton.cancelInput()
            }
        })
        bind(viewModel.state.value)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindAppearance()
        bindActions(viewModel.state.value)
        val callback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = viewModel.event(Event.OnBackClicked)
        }
        dispatcherOwner()?.onBackPressedDispatcher?.addCallback(lifecycleOwner, callback)
        backCallback = callback
        collection?.cancel()
        val attachedCollection = lifecycleOwner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect(::bind) }
                launch {
                    viewModel.collectEffects { effect ->
                        when (effect) {
                            Effect.NavigateNext -> onNext()
                            Effect.NavigateBack -> onBack()
                        }
                    }
                }
                // The ViewModel owns the one-time guard. Lifecycle restarts and configuration
                // changes must not retry a failed write or start another in-flight write.
                currentCoroutineContext().ensureActive()
                viewModel.event(Event.SaveServerSettings)
            }
        }
        // Publish before starting: a queued terminal effect may synchronously detach this view.
        collection = attachedCollection
        attachedCollection.start()
    }

    override fun onDetachedFromWindow() {
        collection?.cancel()
        collection = null
        backCallback?.remove()
        backCallback = null
        backButton.cancelInput()
        super.onDetachedFromWindow()
    }

    private fun bind(state: SaveServerSettingsContract.State) {
        content.bind(state)
        bindActions(state)
    }

    private fun bindActions(state: SaveServerSettingsContract.State) {
        val enabled = state.error != null && !state.isLoading
        backButton.bind(backLabel, enabled, ui.colors.buttonPalette)
        navigationButton.bind(ui, enabled) { viewModel.event(Event.OnBackClicked) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
        bindActions(viewModel.state.value)
    }

    private fun bindAppearance() {
        ui = context.reverbUiEnvironment()
        ui.appearance.backdrops.bindPage(backdrop, ui.colors)
        toolbar.bindStartStyle(ui.textDensity.density, appearance.toolbars)
        toolbarBackdrop.bind(ui)
        titleView.setTypography(appearance.typography[appearance.toolbars.centeredTitleRole], ui.textDensity, ui.fontResolver)
        titleView.setTextColor(appearance.toolbars.contentColor(ui.colors))
        backButton.bindTypography(ui.textDensity, ui.fontResolver)
        val section = appearance.settingsSelectors.recordingSection
        val inset = (section.sideInsetDp * ui.textDensity.density).roundToInt()
        val gap = (section.bodyGapDp * ui.textDensity.density).roundToInt()
        footer.setPaddingRelative(inset, gap, inset, gap)
    }

    private fun dispatcherOwner(): OnBackPressedDispatcherOwner? {
        if (lifecycleOwner is OnBackPressedDispatcherOwner) return lifecycleOwner
        var candidate = context
        while (candidate is ContextWrapper) {
            if (candidate is OnBackPressedDispatcherOwner) return candidate
            candidate = candidate.baseContext
        }
        return candidate as? OnBackPressedDispatcherOwner
    }

}
