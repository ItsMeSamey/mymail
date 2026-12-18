package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import app.smallthings.email.compat.feature.account.setup.ui.setupBack
import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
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
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.smallthingz.ui.MaterialActionButton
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
    private val dark get() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    private val content = SaveServerSettingsContent(context, lifecycleOwner)
    private val backLabel = context.getString(app.smallthings.email.android.R.string.account_common_button_back)
    private val backButton = MaterialActionButton(
        context, MaterialActionButton.Role.NEUTRAL_TEXT, { viewModel.event(Event.OnBackClicked) },
    )
    private val navigationButton = NativeToolbarBackAction(context, backLabel)
    private val titleView = NativeRichTextView(context).apply {
        setTextAppearance(app.smallthings.email.android.R.style.TextAppearance_Email_TitleLarge)
        text = title
        isAccessibilityHeading = true
    }
    private val toolbar = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(64)
        setPaddingRelative(dp(4), 0, dp(16), 0)
        addView(navigationButton, LayoutParams(dp(48), dp(48)))
        addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
    }
    private val toolbarBackdrop = NativeWindowBackdrop.foreground(0, dark)
    private val backdrop = NativeWindowBackdrop(0, dark)
    private val footer = LinearLayout(context).apply {
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        addView(backButton)
    }
    private var collection: Job? = null

    init {
        orientation = VERTICAL
        background = backdrop
        toolbar.background = toolbarBackdrop
        setupBack(lifecycleOwner, lifecycleOwner as? OnBackPressedDispatcherOwner) {
            viewModel.event(Event.OnBackClicked)
        }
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
        backButton.cancelInput()
        super.onDetachedFromWindow()
    }

    private fun bind(state: SaveServerSettingsContract.State) {
        content.bind(state)
        bindActions(state)
    }

    private fun bindActions(state: SaveServerSettingsContract.State) {
        val enabled = state.error != null && !state.isLoading
        backButton.bind(backLabel, enabled, dark)
        navigationButton.bind(enabled) { viewModel.event(Event.OnBackClicked) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
        bindActions(viewModel.state.value)
    }

    private fun bindAppearance() {
        val palette = NativeReaderPalette.resolve(context, dark)
        backdrop.bind(palette.background, dark)
        toolbarBackdrop.bind(palette.background, dark)
        titleView.setTextColor(palette.pageInk().toInt())
        footer.setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
