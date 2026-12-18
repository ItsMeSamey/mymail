package app.smallthings.email.feature.notification.api.ui

import android.content.Context
import android.view.View
import android.view.MotionEvent
import androidx.lifecycle.LifecycleEventObserver
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import app.smallthings.email.feature.notification.api.content.InAppNotification
import app.smallthings.email.feature.notification.api.receiver.InAppNotificationStream
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.host.DisplayInAppNotificationFlag
import app.smallthings.email.feature.notification.api.ui.host.InAppNotificationHostStateHolder
import app.smallthings.email.feature.notification.api.ui.host.visual.SnackbarVisual
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerGlobalVisual
import app.smallthings.email.feature.notification.api.ui.host.visual.BannerInlineVisual
import org.koin.core.context.GlobalContext

/** Retained native notification surface. Collection follows both attachment and screen lifecycle. */
class NativeInAppNotificationHost(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val onActionClick: (NotificationAction) -> Unit,
    enabled: ImmutableSet<DisplayInAppNotificationFlag> = DisplayInAppNotificationFlag.AllNotifications,
    private val onSnackbarNotificationEvent: suspend (SnackbarVisual) -> Unit = {},
    private val eventFilter: (InAppNotification) -> Boolean = { true },
    private val stream: InAppNotificationStream = GlobalContext.get().get(),
) : LinearLayout(context) {
    private val holder = InAppNotificationHostStateHolder(enabled)
    private var collection: Job? = null
    private var notifications: Set<InAppNotification> = emptySet()
    private val cards = NativeNotificationCards(context)
    private var renderedBanners: Pair<BannerGlobalVisual?, Set<BannerInlineVisual>>? = null
    private var renderGeneration = 0L
    private val motion = NativeBannerMotion(this,
        canAnimate = { lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) },
        clear = { cards.releaseChildren(this) })
    private val motionLifecycle = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP ||
            event == Lifecycle.Event.ON_DESTROY) motion.finish()
    }

    init {
        orientation = VERTICAL
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lifecycleOwner.lifecycle.addObserver(motionLifecycle)
        collection?.cancel()
        collection = lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    stream.notifications.collect { current ->
                        val next = current.filter(eventFilter).toSet()
                        (notifications - next).forEach(holder::dismiss)
                        (next - notifications).forEach(holder::showInAppNotification)
                        notifications = next
                    }
                }
                launch {
                    holder.currentInAppNotificationHostState.collect { state ->
                        val banners = state.bannerGlobalVisual to state.bannerInlineVisuals
                        // Snackbar bookkeeping must not rebuild cards or restart their entry motion.
                        if (renderedBanners != banners) {
                            renderedBanners = banners
                            val generation = ++renderGeneration
                            val action: (NotificationAction) -> Unit = { selected ->
                                if (generation == renderGeneration && !motion.isRetiring &&
                                    isAttachedToWindow &&
                                    lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                    onActionClick(selected)
                                }
                            }
                            val hasContent = banners.first != null || banners.second.isNotEmpty()
                            motion.replace(hasContent) {
                                cards.releaseChildren(this@NativeInAppNotificationHost)
                                banners.first?.let { visual ->
                                    addView(cards.global(visual, action),
                                        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                                }
                                val inline = banners.second
                                val visible = if (inline.size > 2) inline.take(1) else inline.toList()
                                visible.forEach { visual ->
                                    addView(cards.inline(visual, clipped = true, onAction = action), cardLayout())
                                }
                                if (inline.size > 2) addView(cards.summary(action), cardLayout())
                            }
                        }
                    }
                }
                launch {
                    holder.currentInAppNotificationHostState.collect { state ->
                        state.snackbarVisual?.let { visual ->
                            try { onSnackbarNotificationEvent(visual) } finally { holder.dismiss(visual) }
                        }
                    }
                }
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(measuredWidth, resolveSize(motion.measuredHeight(measuredHeight), heightMeasureSpec))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        if (motion.isRetiring) true else super.dispatchTouchEvent(event)

    override fun onDetachedFromWindow() {
        lifecycleOwner.lifecycle.removeObserver(motionLifecycle)
        motion.finish()
        collection?.cancel()
        collection = null
        super.onDetachedFromWindow()
    }

    private fun cardLayout() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        setMargins(cards.dp(16), cards.dp(4), cards.dp(16), 0)
    }
}
