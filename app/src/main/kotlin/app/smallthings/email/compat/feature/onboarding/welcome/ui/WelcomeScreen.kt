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
import app.smallthings.email.android.R
import app.smallthings.email.core.common.provider.AppNameProvider
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.compat.feature.account.common.ui.bindAccountStatusTypography
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop
import org.smallthingz.ui.MaterialActionButton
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
    private val dark get() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    private val backdrop = NativeWindowBackdrop(0, dark)
    private var closed = false
    private fun dp(value: Float) = (value * resources.displayMetrics.density).roundToInt()
    private val title = NativeRichTextView(context).apply {
        text = appName
        gravity = Gravity.CENTER
        isAccessibilityHeading = true
    }
    private val start = MaterialActionButton(
        context, MaterialActionButton.Role.FOOTER_CONTINUE, onStartClick,
    ).apply {
        id = R.id.onboarding_welcome_start_button
        tag = "onboarding_welcome_start_button"
    }
    private val importButton = MaterialActionButton(
        context, MaterialActionButton.Role.FOOTER_BACK, onImportClick,
    ).apply { id = R.id.onboarding_welcome_import_button }

    init {
        isFillViewport = true
        val inset = dp(32f)
        background = backdrop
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
        body.addView(Space(context), LinearLayout.LayoutParams(1, dp(48f), 1f))
        body.addView(ImageView(context).apply {
            setImageResource(R.drawable.onboarding_welcome_logo)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(64f), dp(64f)))
        body.addView(title, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(16f)
        })
        body.addView(Space(context), LinearLayout.LayoutParams(1, dp(48f), 1f))
        body.addView(start, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14f) })
        body.addView(importButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10f) })
        addView(body, FrameLayout.LayoutParams(-1, -1))
        bindAppearance()
    }

    private fun bindAppearance() {
        if (closed) return
        val palette = NativeReaderPalette.resolve(context, dark)
        backdrop.bind(palette.background, dark)
        title.bindAccountStatusTypography()
        title.setTextColor(palette.pageInk().toInt())
        start.bind(context.getString(R.string.onboarding_welcome_start_button), true, dark)
        importButton.bind(context.getString(R.string.onboarding_welcome_import_button), true, dark)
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
