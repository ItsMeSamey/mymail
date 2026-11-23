package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.edit.ui.server.settings.save.SaveServerSettingsContract.ViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import smallthingz.ui.components.NativeCenteredTopBarLayout
import smallthingz.ui.components.NativeMaterialButtonStyle
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.text.TextStyle
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density
import smallthingz.ui.unit.sp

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
    private val density = resources.displayMetrics.density
    private val content = SaveServerSettingsContent(context, lifecycleOwner)
    private val backLabel = context.getString(app.smallthings.email.compat.feature.account.common.R.string.account_common_button_back)
    private val ink = themeColor(android.R.attr.textColorPrimary, Color.BLACK)
    private val accent = themeColor(android.R.attr.colorAccent, ink)
    private val backButton = NativeMaterialButtonView(
        context = context,
        filled = false,
        textStyle = TextStyle(fontSize = 14.sp),
        density = Density(context),
        resolver = createFontFamilyResolver(context),
        style = NativeMaterialButtonStyle(horizontalPaddingDp = 24, minimumHeightDp = 40, radiusDp = 20f),
        onClick = { viewModel.event(Event.OnBackClicked) },
    )
    private val navigationButton = ImageButton(context).apply {
        contentDescription = backLabel
        setImageResource(app.smallthings.email.compat.feature.account.edit.R.drawable.account_edit_ic_arrow_back)
        setBackgroundColor(Color.TRANSPARENT)
        imageTintList = android.content.res.ColorStateList.valueOf(ink)
        setOnClickListener { viewModel.event(Event.OnBackClicked) }
        minimumWidth = dp(48)
        minimumHeight = dp(48)
    }
    private var collection: Job? = null
    private var backCallback: OnBackPressedCallback? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(themeColor(android.R.attr.colorBackground, Color.WHITE))
        val titleView = TextView(context).apply {
            text = title
            textSize = 22f
            setTextColor(ink)
            isAccessibilityHeading = true
        }
        addView(
            NativeCenteredTopBarLayout(context, density, navigationButton, titleView, View(context)),
            LayoutParams(LayoutParams.MATCH_PARENT, dp(64)),
        )
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        val footer = LinearLayout(context).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(32), dp(8), dp(32), dp(16))
            addView(backButton, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        }
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bind(viewModel.state.value)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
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
        val enabled = state.error != null && !state.isLoading
        backButton.bind(backLabel, enabled, Color.TRANSPARENT, if (enabled) accent else ink and 0x00ffffff or 0x61000000)
        backButton.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), if (enabled) accent else ink and 0x00ffffff or 0x1f000000)
        }
        navigationButton.isEnabled = enabled
        navigationButton.alpha = if (enabled) 1f else .38f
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

    private fun themeColor(attribute: Int, fallback: Int): Int {
        val value = TypedValue()
        if (!context.theme.resolveAttribute(attribute, value, true)) return fallback
        return if (value.resourceId != 0) {
            runCatching { context.getColor(value.resourceId) }.getOrDefault(fallback)
        } else value.data
    }

    private fun dp(value: Int): Int = (value * density).toInt()
}
