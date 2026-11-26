package app.smallthings.email.compat.feature.onboarding.welcome.ui

import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import app.smallthings.email.compat.feature.onboarding.welcome.R
import app.smallthings.email.core.common.provider.AppNameProvider
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeText
import kotlin.math.roundToInt

/** The route owner closes this retained page at logical retirement, not temporary detach. */
fun WelcomeScreen(
    context: Context,
    onStartClick: () -> Unit,
    onImportClick: () -> Unit,
    appNameProvider: AppNameProvider,
): View = WelcomeContent(context, onStartClick, onImportClick, appNameProvider.appName)

private class WelcomeContent(
    context: Context,
    onStartClick: () -> Unit,
    onImportClick: () -> Unit,
    appName: String,
) : ScrollView(context), AutoCloseable {
    private var environment = context.reverbUiEnvironment()
    private val appearance = environment.appearance
    private val backdrop = appearance.backdrops.attachPage(this, environment.colors)
    private var closed = false
    private fun dp(value: Float) = (value * resources.displayMetrics.density).roundToInt()
    private val title = NativeText(context, environment.colors.pageControls, appearance.statusContent.text).apply {
        text = appName
        gravity = Gravity.CENTER
        isAccessibilityHeading = true
    }
    private val start = NativeMaterialButtonView(
        context, appearance.buttons.footerContinue, environment.textDensity, environment.fontResolver, onClick = onStartClick,
    ).apply { tag = OnboardingWelcomeTestTags.TEST_TAG_BTN_WELCOME_GET_STARTED }
    private val importButton = NativeMaterialButtonView(
        context, appearance.buttons.footerBack, environment.textDensity, environment.fontResolver, onClick = onImportClick,
    )

    init {
        isFillViewport = true
        val inset = dp(appearance.statusContent.paddingDp)
        val footer = appearance.onboardingFooter
        val body = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = (View.MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(1)
                start.layoutParams.height = start.intrinsicHeight(available)
                importButton.layoutParams.height = importButton.intrinsicHeight(available)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPaddingRelative(inset, inset, inset, inset)
        }
        body.addView(Space(context), LinearLayout.LayoutParams(1, dp(footer.minimumPageSpaceDp), 1f))
        body.addView(ImageView(context).apply {
            setImageResource(R.drawable.onboarding_welcome_logo)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(appearance.statusContent.paddingDp * 2), dp(appearance.statusContent.paddingDp * 2)))
        body.addView(title, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(appearance.statusContent.paddingDp / 2)
        })
        body.addView(Space(context), LinearLayout.LayoutParams(1, dp(footer.minimumPageSpaceDp), 1f))
        body.addView(start, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(footer.actionsTopGapDp) })
        body.addView(importButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(footer.actionGapDp) })
        addView(body, FrameLayout.LayoutParams(-1, -1))
        bindAppearance()
    }

    private fun bindAppearance() {
        if (closed) return
        environment = context.reverbUiEnvironment()
        environment.appearance.backdrops.bindPage(backdrop, environment.colors)
        title.applyPalette(environment.colors.pageControls)
        start.bindTypography(environment.textDensity, environment.fontResolver)
        importButton.bindTypography(environment.textDensity, environment.fontResolver)
        start.bind(context.getString(R.string.onboarding_welcome_start_button), true, environment.colors.buttonPalette)
        importButton.bind(context.getString(R.string.onboarding_welcome_import_button), true, environment.colors.buttonPalette)
        requestLayout()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    override fun close() {
        if (closed) return
        closed = true
        start.close()
        importButton.close()
    }
}
