package app.smallthings.email.feature.notification.api.ui.dialog

import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.lifecycle.LifecycleOwner
import kotlinx.collections.immutable.ImmutableSet
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.feature.notification.api.R
import smallthingz.ui.text.TextStyle
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.text.view.ParagraphView
import smallthingz.ui.unit.Density
import smallthingz.ui.unit.sp
import app.smallthings.email.feature.notification.api.ui.NativeNotificationCards
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerInlineVisual

/** Full error list, shared by the Fragment host and native notification scaffold. */
class NativeErrorNotificationsView(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    onDismiss: () -> Unit,
    private val onNotificationActionClick: (NotificationAction) -> Unit,
) : LinearLayout(context) {
    private val cards = NativeNotificationCards(context)
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    init {
        orientation = VERTICAL
        val ui = context.reverbUiEnvironment()
        background = ui.appearance.backdrops.pageBackground(ui.colors)
        val toolbar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = cards.dp(64)
            setPaddingRelative(cards.dp(8), 0, cards.dp(16), 0)
            addView(ImageButton(context).apply {
                setImageResource(R.drawable.email_notification_close)
                setColorFilter(resolveForeground())
                setBackgroundColor(Color.TRANSPARENT)
                contentDescription = context.getString(android.R.string.cancel)
                setOnClickListener { onDismiss() }
            }, LayoutParams(cards.dp(48), cards.dp(48)))
            addView(ParagraphView(context, TextStyle(fontSize = 22.sp, lineHeight = 28.sp),
                Density(context), createFontFamilyResolver(context), resolveForeground()).apply {
                setText("Error Notifications")
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(toolbar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        list.setPadding(cards.dp(16), cards.dp(8), cards.dp(16), cards.dp(16))
        addView(ScrollView(context).apply { addView(list) }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun submit(visuals: ImmutableSet<BannerInlineVisual>) {
        cards.releaseChildren(list)
        visuals.forEach {
            list.addView(cards.inline(it, clipped = false, onAction = onNotificationActionClick),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = cards.dp(8) })
        }
    }

    private fun resolveForeground(): Int = context.nativeColorScheme().onSurface
}
