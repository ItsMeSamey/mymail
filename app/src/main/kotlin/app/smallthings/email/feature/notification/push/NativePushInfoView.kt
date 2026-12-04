package app.smallthings.email.legacy.ui.push

import android.content.Context
import android.content.res.Configuration
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.android.R
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeGroupLayout
import smallthingz.ui.components.NativeMaterialButtonView

/** Retained native presentation; the fragment owns the notification and push actions. */
class NativePushInfoView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ScrollView(context, attrs), AutoCloseable {
    var onConfigureNotification: (() -> Unit)? = null
    var onDisablePush: (() -> Unit)? = null
    private var ui = context.reverbUiEnvironment()
    private var textInk = context.mailParagraphColors().onSurface
    private val appearance = ui.appearance
    private val backdrop = appearance.backdrops.attachPage(this, ui.colors)
    private val groups = mutableListOf<NativeGroupLayout>()
    private val sections = mutableListOf<LinearLayout>()
    private val targets = mutableListOf<NativeButtonTouchTarget>()
    private var appName = ""
    private var disableEnabled = true
    private var retired = false
    private val notificationText = paragraph().apply { id = R.id.notificationText }
    private val disableText = paragraph().apply { id = R.id.disablePushText }
    private val configure = NativeMaterialButtonView(
        context, appearance.buttons.filled, ui.textDensity, ui.fontResolver,
        onClick = { if (!retired) onConfigureNotification?.invoke() },
    ).apply { id = R.id.configureNotificationButton }
    private val disable = NativeMaterialButtonView(
        context, appearance.buttons.neutralText, ui.textDensity, ui.fontResolver,
        onClick = { if (!retired && disableEnabled) onDisablePush?.invoke() },
    ).apply { id = R.id.disablePushButton }
    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    init {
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
        configure.bind(context.getString(R.string.push_info_configure_notification_action), true, ui.colors.buttonPalette)
        disable.bind(context.getString(R.string.push_info_disable_push_action), disableEnabled, ui.colors.buttonPalette)
    }

    fun rebindAppearance() {
        if (retired) return
        ui = context.reverbUiEnvironment()
        textInk = context.mailParagraphColors().onSurface
        ui.appearance.backdrops.bindPage(backdrop, ui.colors)
        column.setPadding(dp(16), dp(16), dp(16), dp(16))
        sections.forEach { it.setPadding(dp(16), dp(16), dp(16), dp(8)) }
        groups.forEach { group ->
            appearance.groupSurfaces.settingsGroup.bind(group, ui.colors)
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
        listOf(configure, disable).forEach { it.bindTypography(ui.textDensity, ui.fontResolver) }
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

    private fun addSection(text: MailParagraph, button: NativeMaterialButtonView) {
        val target = NativeButtonTouchTarget(button)
        targets += target
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(target, LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.END })
        }
        sections += body
        val group = appearance.groupSurfaces.settingsGroup.create(context)
        group.addRow(body, NativeGroupLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        groups += group
        column.addView(group, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
