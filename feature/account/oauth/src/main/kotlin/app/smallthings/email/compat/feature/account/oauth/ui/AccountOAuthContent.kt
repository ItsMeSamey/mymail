package app.smallthings.email.compat.feature.account.oauth.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import app.smallthings.email.compat.feature.account.oauth.R
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Event
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.State
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeCircularProgress
import smallthingz.ui.components.NativeMaterialButtonStyle
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.interaction.view.readCachedAnimatorDurationScale
import smallthingz.ui.platform.AndroidUiFrameClock
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.TextStyle
import smallthingz.ui.text.font.FontWeight
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.unit.sp

/** Retained presentation only. OAuth launch/result and durable effects remain owned by AccountOAuthView. */
internal class NativeOAuthContent(
    context: Context,
    private val onEvent: (Event) -> Unit,
) : LinearLayout(context) {
    private var ui = context.reverbUiEnvironment()
    private var owner: Panels? = null
    private var state: State? = null
    private var hostEnabled = true

    init { orientation = VERTICAL; gravity = Gravity.CENTER; tag = "AccountOAuthContent" }

    fun render(state: State, enabled: Boolean) {
        this.state = state
        this.hostEnabled = enabled
        ui = context.reverbUiEnvironment()
        val panels = owner ?: Panels().also { owner = it }
        panels.bind(state, enabled)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        state?.let { render(it, hostEnabled) }
    }

    override fun onDetachedFromWindow() {
        owner?.close()
        owner = null
        removeAllViews()
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        state?.let { render(it, hostEnabled) }
    }

    private inner class Panels : AutoCloseable {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val loading = column()
        private val error = column()
        private val signIn = column()
        private val progress = NativeCircularProgress(context, ui.colors.primary,
            AndroidUiFrameClock(Choreographer.getInstance()), scope, { readCachedAnimatorDurationScale(context) })
        private val loadingLabel = paragraph(NativeTypographyRole.BODY_MEDIUM)
        private val errorTitle = paragraph(NativeTypographyRole.TITLE_MEDIUM).apply { isAccessibilityHeading = true }
        private val errorMessage = paragraph(NativeTypographyRole.BODY_MEDIUM)
        private val description = paragraph(NativeTypographyRole.BODY_SMALL)
        private val retry = action { onEvent(Event.OnRetryClicked) }
        private val generic = action { onEvent(Event.SignInClicked) }
        // Google branding is deliberately retained; app actions use the actual Reverb recipes.
        private val googleStyle = TextStyle(fontSize = 14.sp, lineHeight = 20.sp,
            fontWeight = FontWeight.Medium, letterSpacing = 1.25.sp)
        private val google = NativeMaterialButtonView(context, false, googleStyle, ui.textDensity, ui.fontResolver,
            NativeMaterialButtonStyle(horizontalPaddingDp = 8, iconSizeDp = 36, iconGapDp = 8, radiusDp = 20f),
            onClick = { onEvent(Event.SignInClicked) }).apply {
                setLeadingView(ImageView(context).apply {
                    setBackgroundColor(Color.WHITE)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    setImageResource(R.drawable.account_oauth_ic_google_logo)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
            }
        private val genericTarget = NativeButtonTouchTarget(generic)
        private val googleTarget = NativeButtonTouchTarget(google)
        private val support = NativeText(context, ui.colors.pageControls, supportStyle()).apply {
            gravity = Gravity.CENTER
            movementMethod = LinkMovementMethod.getInstance()
        }

        init {
            loading.addView(progress, LayoutParams(dp(40), dp(40)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            loading.addRow(loadingLabel)
            error.addRow(errorTitle)
            error.addRow(errorMessage)
            error.addRow(NativeButtonTouchTarget(retry), fullWidth = false)
            signIn.addRow(description)
            signIn.addRow(genericTarget, fullWidth = false)
            signIn.addRow(googleTarget, fullWidth = false)
            addView(loading, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(error, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(signIn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addRow(support)
        }

        fun bind(value: State, enabled: Boolean) {
            loading.visibility = if (value.isLoading) VISIBLE else GONE
            error.visibility = if (!value.isLoading && value.error != null) VISIBLE else GONE
            signIn.visibility = if (!value.isLoading && value.error == null) VISIBLE else GONE
            genericTarget.visibility = if (value.isGoogleSignIn) GONE else VISIBLE
            googleTarget.visibility = if (value.isGoogleSignIn) VISIBLE else GONE
            support.visibility = if (!value.isLoading && value.isGoogleSignIn) VISIBLE else GONE
            progress.setPresentationActive(value.isLoading)
            progress.setColor(ui.colors.primary)
            loadingLabel.bindText(R.string.account_oauth_loading_message, NativeTypographyRole.BODY_MEDIUM)
            errorTitle.bindText(R.string.account_oauth_loading_error, NativeTypographyRole.TITLE_MEDIUM)
            errorMessage.bindText(value.error?.toResourceString(resources).orEmpty(), NativeTypographyRole.BODY_MEDIUM)
            description.bindText(R.string.account_oauth_sign_in_description, NativeTypographyRole.BODY_SMALL)
            for (button in listOf(retry, generic)) button.bindTypography(ui.textDensity, ui.fontResolver)
            retry.bind(context.getString(R.string.account_oauth_retry_button), enabled, ui.colors.buttonPalette)
            generic.bind(context.getString(R.string.account_oauth_sign_in_button), enabled, ui.colors.buttonPalette)
            google.bindTypography(googleStyle, ui.textDensity, ui.fontResolver)
            val fill = if (ui.darkTheme) Color.rgb(66, 133, 244) else Color.WHITE
            val ink = if (ui.darkTheme) Color.WHITE else 0x87000000.toInt()
            google.applyNativeOutline(if (ui.darkTheme) fill else 0x87000000.toInt())
            google.bind(context.getString(R.string.account_oauth_sign_in_with_google_button), enabled, fill, ink)
            support.applyStyle(supportStyle())
            support.applyPalette(ui.colors.pageControls)
            support.setLinkTextColor(ui.colors.primary)
            val link = context.getString(R.string.account_oauth_google_sign_in_support_text_link_text)
            val valueText = context.getString(R.string.account_oauth_google_sign_in_support_text).replace("{placeHolder}", link)
            val start = valueText.indexOf(link)
            support.text = SpannableString(valueText).apply {
                if (start >= 0) setSpan(URLSpan("https://support.google.com/mail/"), start,
                    start + link.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        override fun close() {
            progress.setPresentationActive(false)
            scope.cancel()
            retry.close()
            generic.close()
            google.close()
        }
    }

    private fun action(onClick: () -> Unit) = NativeMaterialButtonView(
        context, ui.appearance.buttons.filled, ui.textDensity, ui.fontResolver, onClick = onClick)

    private fun paragraph(role: NativeTypographyRole) = ParagraphView(
        context, ui.appearance.typography[role], ui.textDensity, ui.fontResolver, ui.colors.onSurface)

    private fun ParagraphView.bindText(resource: Int, role: NativeTypographyRole) = bindText(context.getString(resource), role)
    private fun ParagraphView.bindText(value: String, role: NativeTypographyRole) {
        setTypography(ui.appearance.typography[role], ui.textDensity, ui.fontResolver)
        animateTextColor(ui.colors.onSurface)
        setText(value)
    }

    private fun supportStyle(): NativeTextStyle {
        val text = ui.appearance.typography[NativeTypographyRole.BODY_SMALL]
        return NativeTextStyle(sizeSp = text.fontSize.value, lineHeightSp = text.lineHeight.value,
            weight = text.fontWeight?.weight ?: 400, letterSpacingSp = text.letterSpacing.value.takeIf { it.isFinite() },
            lineHeightStyle = text.lineHeightStyle)
    }

    private fun column() = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
    private fun LinearLayout.addRow(view: View, fullWidth: Boolean = true) {
        addView(view, LayoutParams(if (fullWidth) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12); gravity = Gravity.CENTER_HORIZONTAL })
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
}
