package app.smallthings.email.compat.feature.onboarding.permissions.ui

import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import app.smallthings.email.core.ui.theme.api.NativeIndeterminateProgressView
import app.smallthings.email.compat.feature.onboarding.permissions.R
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.Event
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsContract.State

internal class PermissionsContent(context: Context, brandName: String, onEvent: (Event) -> Unit) : AutoCloseable {
    private val style = PermissionStyle(context)
    private var closed = false
    private var currentState: State? = null
    private val boxes = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val progress = NativeIndeterminateProgressView(context).apply { visibility = View.INVISIBLE }
    private val contacts = PermissionBox(context, style,
        R.string.onboarding_permissions_contacts_title,
        R.string.onboarding_permissions_contacts_description,
        R.drawable.onboarding_permissions_contacts) { onEvent(Event.AllowContactsPermissionClicked) }
    private val notifications = PermissionBox(context, style,
        R.string.onboarding_permissions_notifications_title,
        R.string.onboarding_permissions_notifications_description,
        R.drawable.onboarding_permissions_notifications) { onEvent(Event.AllowNotificationsPermissionClicked) }
    private val next = style.button(context.getString(R.string.onboarding_permissions_next_button), true) {
        if (!closed && currentState?.isNextButtonVisible == true && actions.canActivate(true)) onEvent(Event.NextClicked)
    }.apply { tag = OnboardingPermissionsTestTags.TEST_TAG_BTN_PERMISSIONS_NEXT }
    private val skip = style.button(context.getString(R.string.onboarding_permissions_skip_button), false) {
        if (!closed && currentState?.isNextButtonVisible == false && actions.canActivate(false)) onEvent(Event.NextClicked)
    }.apply { tag = OnboardingPermissionsTestTags.TEST_TAG_BTN_PERMISSIONS_SKIP }

    private val actions: NativePermissionActions = NativePermissionActions(context, next, skip)

    val view: View = object : ScrollView(context) {
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            refreshAppearance()
        }
        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            refreshAppearance()
        }
    }.apply {
        isFillViewport = true
        accessibilityPaneTitle = "${brandName}: ${context.getString(R.string.onboarding_permissions_screen_title)}"
    }
    private val backdrop = style.appearance.backdrops.attachPage(view, style.colors)

    init {
        val inset = style.dp(style.appearance.statusContent.paddingDp)
        val footerRecipe = style.appearance.onboardingFooter
        val body = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = (View.MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(1)
                next.layoutParams.height = next.intrinsicHeight(available)
                skip.layoutParams.height = skip.intrinsicHeight(available)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPaddingRelative(inset, inset, inset, inset)
        }
        body.addView(style.heading(context.getString(R.string.onboarding_permissions_screen_title)),
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = style.dp(style.appearance.detailCards.gapDp) })
        boxes.addView(contacts.view, LinearLayout.LayoutParams(-1, -2))
        boxes.addView(notifications.view, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = style.dp(style.appearance.detailCards.gapDp)
        })
        val content = FrameLayout(context).apply {
            addView(boxes, FrameLayout.LayoutParams(-1, -2))
            val size = style.dp(footerRecipe.minimumPageSpaceDp)
            addView(progress, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        }
        body.addView(content, LinearLayout.LayoutParams(-1, -2))
        body.addView(Space(context), LinearLayout.LayoutParams(1, style.dp(footerRecipe.minimumPageSpaceDp), 1f))
        body.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = style.dp(footerRecipe.actionsTopGapDp) })
        (view as ScrollView).addView(body, FrameLayout.LayoutParams(-1, -1))
        refreshAppearance()
    }

    fun refreshAppearance() {
        if (closed) return
        style.refresh()
        style.appearance.backdrops.bindPage(backdrop, style.colors)
        progress.setProgressColor(style.colors.primary)
        currentState?.let(::bind)
        view.requestLayout()
    }

    fun showProgress() { if (!closed) progress.visibility = View.VISIBLE }

    fun bind(state: State) {
        if (closed) return
        currentState = state
        boxes.visibility = if (state.isLoading) View.INVISIBLE else View.VISIBLE
        if (!state.isLoading) progress.visibility = View.GONE
        contacts.bind(state.contactsPermissionState)
        notifications.bind(state.notificationsPermissionState)
        notifications.view.visibility = if (state.isNotificationsPermissionVisible) View.VISIBLE else View.GONE
        actions.showNext(state.isNextButtonVisible)
    }

    override fun close() {
        if (closed) return
        closed = true
        actions.close()
        contacts.close()
        notifications.close()
        style.close()
    }
}
