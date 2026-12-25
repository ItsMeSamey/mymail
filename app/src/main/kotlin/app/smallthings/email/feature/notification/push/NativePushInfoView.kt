package app.smallthings.email.legacy.ui.push

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.util.AttributeSet
import android.view.Gravity
import android.view.MenuItem
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.R as AppCompatR
import androidx.fragment.app.commit
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.ui.base.BaseActivity
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.settingsGroupBackground

/** Retained native presentation; the fragment owns the notification and push actions. */
class NativePushInfoView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ScrollView(context, attrs), AutoCloseable {
    var onConfigureNotification: (() -> Unit)? = null
    var onDisablePush: (() -> Unit)? = null
    private var dark = context.nativeThemeIsDark()
    private var textInk = context.mailParagraphColors().onSurface
    private val backdrop = context.nativePageBackground(dark)
    private val sections = mutableListOf<LinearLayout>()
    private val targets = mutableListOf<MaterialActionButton>()
    private var appName = ""
    private var disableEnabled = true
    private var retired = false
    private val notificationText = paragraph().apply { id = R.id.notificationText }
    private val disableText = paragraph().apply { id = R.id.disablePushText }
    private val configure = MaterialActionButton(
        context, MaterialActionButton.Role.FILLED, { if (!retired) onConfigureNotification?.invoke() },
    ).apply { id = R.id.configureNotificationButton }
    private val disable = MaterialActionButton(
        context, MaterialActionButton.Role.NEUTRAL_TEXT, { if (!retired && disableEnabled) onDisablePush?.invoke() },
    ).apply { id = R.id.disablePushButton }
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    init {
        background = backdrop
        isFillViewport = true
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addSection(notificationText, configure)
        addSection(disableText, disable)
        rebindAppearance()
    }

    fun render(appName: String, disableEnabled: Boolean) {
        if (retired) return
        this.appName = appName
        this.disableEnabled = disableEnabled
        notificationText.setPlainText(context.getString(
            R.string.push_info_notification_explanation_text,
            appName,
            context.getString(R.string.push_info_configure_notification_text),
        ))
        disableText.setPlainText(context.getString(R.string.push_info_disable_push_text))
        configure.bind(context.getString(R.string.push_info_configure_notification_action), true, dark)
        disable.bind(context.getString(R.string.push_info_disable_push_action), disableEnabled, dark)
    }

    fun rebindAppearance() {
        if (retired) return
        dark = context.nativeThemeIsDark()
        val colors = context.mailParagraphColors()
        textInk = colors.onSurface
        backdrop.bind(colors.background, dark)
        column.setPadding(dp(16), dp(16), dp(16), dp(16))
        sections.forEach { group ->
            group.background = settingsGroupBackground(context, AppCompatR.attr.isLightTheme)
            group.setPadding(dp(16), dp(16), dp(16), dp(8))
            (group.layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(16)
            group.requestLayout()
        }
        targets.forEach {
            (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
            it.requestLayout()
        }
        listOf(notificationText, disableText).forEach {
            it.animateTextColor(textInk)
        }

        render(appName, disableEnabled)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rebindAppearance()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        rebindAppearance()
    }

    override fun close() {
        if (retired) return
        retired = true
        onConfigureNotification = null
        onDisablePush = null
        configure.close()
        disable.close()
    }

    private fun paragraph() = MailParagraph(context, MailParagraphRole.BODY_LARGE, textInk)

    private fun addSection(text: MailParagraph, button: MaterialActionButton) {
        targets += button
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(button, LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.END })
        }
        sections += body
        body.clipToOutline = true
        column.addView(body, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}

class PushInfoActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.push_info_title)
        setLayout(R.layout.activity_push_info)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        supportActionBar!!.setHomeAsUpIndicator(R.drawable.ic_close)

        if (savedInstanceState == null) {
            supportFragmentManager.commit {
                add(R.id.content_container, PushInfoFragment())
            }
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return if (item.itemId == android.R.id.home) {
            finish()
            true
        } else {
            super.onOptionsItemSelected(item)
        }
    }
}
