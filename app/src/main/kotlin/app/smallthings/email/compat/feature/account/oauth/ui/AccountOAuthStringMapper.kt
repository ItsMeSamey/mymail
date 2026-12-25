package app.smallthings.email.compat.feature.account.oauth.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Error
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Event
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.State
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.theme.api.mailCircularProgress
import app.smallthings.email.core.ui.theme.api.nativeProgressInk
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.NativeSurfaceMaterial

internal fun Error.toResourceString(resources: Resources): String {
    return when (this) {
        Error.BrowserNotAvailable -> resources.getString(R.string.account_oauth_error_browser_not_available)
        Error.Canceled -> resources.getString(R.string.account_oauth_error_canceled)
        Error.NotSupported -> resources.getString(R.string.account_oauth_error_not_supported)
        is Error.Unknown -> resources.getString(R.string.account_oauth_error_failed, error.message)
    }
}

/** Retained presentation only. OAuth launch/result and durable effects remain owned by AccountOAuthView. */
internal class NativeOAuthContent(
    context: Context,
    private val onEvent: (Event) -> Unit,
) : LinearLayout(context) {
    private val dark get() = NativeSurfaceMaterial.isDark(context, AppCompatR.attr.isLightTheme)
    private var paragraphColors = context.mailParagraphColors()
    private var owner: Panels? = null
    private var state: State? = null
    private var hostEnabled = true

    init { orientation = VERTICAL; gravity = Gravity.CENTER; tag = "AccountOAuthContent" }

    fun render(state: State, enabled: Boolean) {
        this.state = state
        this.hostEnabled = enabled
        paragraphColors = context.mailParagraphColors()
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

        private val loading = column()
        private val error = column()
        private val signIn = column()
        private val progress = context.mailCircularProgress()
        private val loadingLabel = paragraph(MailParagraphRole.BODY_MEDIUM)
        private val errorTitle = NativeRichTextView(context).apply {
            setTextAppearance(R.style.TextAppearance_Email_TitleMedium)
            isAccessibilityHeading = true
        }
        private val errorMessage = paragraph(MailParagraphRole.BODY_MEDIUM)
        private val description = paragraph(MailParagraphRole.BODY_SMALL)
        private val retry = action { onEvent(Event.OnRetryClicked) }
        private val generic = action { onEvent(Event.SignInClicked) }
        private val google = Button(context).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            isAllCaps = false
            minimumHeight = dp(48)
            minHeight = dp(48)
            minWidth = 0
            gravity = Gravity.CENTER
            setPaddingRelative(dp(8), dp(3), dp(14), dp(3))
            setTextAppearance(R.style.TextAppearance_Email_BodyMedium)
            letterSpacing = 0.08f
            compoundDrawablePadding = dp(8)
            val logo = requireNotNull(context.getDrawable(R.drawable.account_oauth_ic_google_logo)).mutate()
            val badge = LayerDrawable(arrayOf(ColorDrawable(Color.WHITE), InsetDrawable(logo, dp(8))))
            badge.setBounds(0, 0, dp(36), dp(36))
            setCompoundDrawablesRelative(badge, null, null, null)
            setOnClickListener {
                if (isShown && isAttachedToWindow && isEnabled && hostEnabled) onEvent(Event.SignInClicked)
            }
        }

        init {
            loading.addView(progress, LayoutParams(dp(40), dp(40)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            loading.addRow(loadingLabel)
            error.addRow(errorTitle)
            error.addRow(errorMessage)
            error.addRow(retry, fullWidth = false)
            signIn.addRow(description)
            signIn.addRow(generic, fullWidth = false)
            signIn.addRow(google, fullWidth = false)
            addView(loading, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(error, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(signIn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }

        fun bind(value: State, enabled: Boolean) {
            loading.visibility = if (value.isLoading) VISIBLE else GONE
            error.visibility = if (!value.isLoading && value.error != null) VISIBLE else GONE
            signIn.visibility = if (!value.isLoading && value.error == null) VISIBLE else GONE
            generic.visibility = if (value.isGoogleSignIn) GONE else VISIBLE
            google.visibility = if (value.isGoogleSignIn) VISIBLE else GONE
            progress.setPresentationActive(value.isLoading)
            progress.setColor(context.nativeProgressInk())
            loadingLabel.bindText(context.getString(R.string.account_oauth_loading_message))
            errorTitle.setTextColor(paragraphColors.onSurface)
            errorTitle.text = context.getString(R.string.account_oauth_loading_error)
            errorMessage.bindText(value.error?.toResourceString(resources).orEmpty())
            description.bindText(context.getString(R.string.account_oauth_sign_in_description))
            retry.bind(context.getString(R.string.account_oauth_retry_button), enabled, dark)
            generic.bind(context.getString(R.string.account_oauth_sign_in_button), enabled, dark)
            val fill = if (dark) Color.rgb(66, 133, 244) else Color.WHITE
            val ink = if (dark) Color.WHITE else 0xDE000000.toInt()
            val outline = GradientDrawable().apply {
                setColor(fill)
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), if (dark) fill else 0x87000000.toInt())
            }
            google.backgroundTintList = null
            google.background = RippleDrawable(ColorStateList.valueOf(0x22000000), outline, null)
            google.setTextColor(ink)
            google.isEnabled = enabled
            google.text = context.getString(R.string.account_oauth_sign_in_with_google_button)

        }

        override fun close() {
            progress.setPresentationActive(false)

            retry.close()
            generic.close()
            google.setOnClickListener(null)
        }
    }

    private fun action(onClick: () -> Unit) = MaterialActionButton(context, MaterialActionButton.Role.FILLED, onClick)

    private fun paragraph(role: MailParagraphRole) = MailParagraph(context, role, paragraphColors.onSurface)

    private fun MailParagraph.bindText(value: String) {
        animateTextColor(paragraphColors.onSurface)
        setPlainText(value)
    }

    private fun column() = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
    private fun LinearLayout.addRow(view: View, fullWidth: Boolean = true) {
        addView(view, LayoutParams(if (fullWidth) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12); gravity = Gravity.CENTER_HORIZONTAL })
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
}
