package app.smallthings.email.feature.debug.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.ui.navigation.NativeRouteScope
import app.smallthings.email.core.ui.theme.api.nativeBackIcon
import app.smallthings.email.core.ui.theme.api.nativeButtonPalette
import app.smallthings.email.core.ui.theme.api.nativePalette
import app.smallthings.email.core.ui.theme.api.nativeSwitchPalette
import app.smallthings.email.feature.debug.settings.featureflag.DebugFeatureFlagSectionContract
import app.smallthings.email.feature.debug.settings.featureflag.DebugFeatureFlagSectionViewModel
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsRoute
import app.smallthings.email.feature.debug.settings.notification.DebugNotificationSectionContract
import app.smallthings.email.feature.debug.settings.notification.DebugNotificationSectionViewModel
import app.smallthings.email.feature.notification.api.content.MailNotification
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSettingsRowStyle
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextField
import smallthingz.ui.components.NativeTextFieldStyle
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.controls.ControlStyle
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density
import app.smallthings.email.feature.debug.settings.featureflag.DebugFeatureFlagSectionContract.Event as FlagEvent
import app.smallthings.email.feature.debug.settings.notification.DebugNotificationSectionContract.Event as NotificationEvent

fun SecretDebugSettingsScreen(
    scope: NativeRouteScope,
    starterTab: SecretDebugSettingsRoute.Tab,
    onNavigateBack: () -> Unit,
    onFinish: (SecretDebugSettingsRoute.Tab) -> Unit,
): View = NativeDebugSettingsScreen(scope, starterTab, onNavigateBack, onFinish).view

private class NativeDebugSettingsScreen(
    private val scope: NativeRouteScope,
    starterTab: SecretDebugSettingsRoute.Tab,
    private val onNavigateBack: () -> Unit,
    private val onFinish: (SecretDebugSettingsRoute.Tab) -> Unit,
) {
    private val context = scope.context
    private val palette = context.nativePalette()
    private val buttons = mutableListOf<NativeMaterialButtonView>()
    private val flagViewModel = scope.debugViewModel<DebugFeatureFlagSectionViewModel>()
    private val notificationViewModel = scope.debugViewModel<DebugNotificationSectionViewModel>()
    private var dialog: NativeFloatingDialog? = null
    private var bindingFields = false
    private var selectedTab = scope.savedStateRegistryOwner.savedStateRegistry
        .consumeRestoredStateForKey(SAVED_STATE)?.getString("tab")
        ?.let { name -> SecretDebugSettingsRoute.Tab.entries.find { it.name == name } } ?: starterTab
    val view = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(palette.surface)
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    private val tabLabels = mutableMapOf<SecretDebugSettingsRoute.Tab, NativeText>()
    private val tabIndicators = mutableMapOf<SecretDebugSettingsRoute.Tab, View>()
    private val panels = FrameLayout(context)
    private val flagRows = column()
    private val notifications = column()
    private val flagScroll = ScrollView(context).apply { addView(flagRows) }
    private val notificationScroll = ScrollView(context).apply { addView(notifications) }
    private val restore = button(R.string.debug_settings_feature_flag_restore_default_values, false) {
        flagViewModel.event(FlagEvent.RestoreDefaults)
    }
    private val apply = button(R.string.debug_settings_feature_flag_apply_changes, true) {
        flagViewModel.event(FlagEvent.ApplyChanges)
    }
    private val accountSelector = NativeSettingsRow(context, palette)
    private val systemSelector = NativeSettingsRow(context, palette)
    private val inAppSelector = NativeSettingsRow(context, palette)
    private val systemTrigger = button(R.string.debug_settings_notifications_trigger_notification, true) {
        notificationViewModel.event(NotificationEvent.TriggerSystemNotification)
    }
    private val inAppTrigger = button(R.string.debug_settings_notifications_trigger_notification, true) {
        notificationViewModel.event(NotificationEvent.TriggerInAppNotification)
    }
    private val singleMailFields = column()
    private val sender = textField(R.string.debug_settings_notifications_single_mail_sender) {
        notificationViewModel.event(NotificationEvent.OnSenderChange(it))
    }
    private val subject = textField(R.string.debug_settings_notifications_single_mail_subject) {
        notificationViewModel.event(NotificationEvent.OnSubjectChange(it))
    }
    private val summary = textField(R.string.debug_settings_notifications_single_mail_summary) {
        notificationViewModel.event(NotificationEvent.OnSummaryChange(it))
    }
    private val preview = textField(R.string.debug_settings_notifications_single_mail_preview) {
        notificationViewModel.event(NotificationEvent.OnPreviewChange(it))
    }
    private val status = NativeText(context, palette, NativeTextStyle(14f, 20f))
    private val clearLog = button(R.string.debug_settings_notifications_clear_status_log, false) {
        notificationViewModel.event(NotificationEvent.ClearStatusLog)
    }

    init {
        createToolbar()
        createTabs()
        view.addView(panels, LinearLayout.LayoutParams(-1, 0, 1f))
        panels.addView(notificationScroll, FrameLayout.LayoutParams(-1, -1))
        panels.addView(flagScroll, FrameLayout.LayoutParams(-1, -1))
        createNotificationPanel()
        bindTab()
        bindFlags(flagViewModel.state.value)
        bindNotifications(notificationViewModel.state.value)
        scope.savedStateRegistryOwner.savedStateRegistry.registerSavedStateProvider(SAVED_STATE) {
            Bundle().apply { putString("tab", selectedTab.name) }
        }
        context.backDispatcherOwner()?.onBackPressedDispatcher?.addCallback(
            scope.lifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = requestBack()
            },
        )
        scope.lifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                dialog?.dismiss()
                dialog = null
                buttons.forEach { it.close() }
                scope.savedStateRegistryOwner.savedStateRegistry.unregisterSavedStateProvider(SAVED_STATE)
            }
        })
        scope.lifecycleOwner.lifecycleScope.launch {
            scope.lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { flagViewModel.state.collect(::bindFlags) }
                launch { notificationViewModel.state.collect(::bindNotifications) }
                launch {
                    flagViewModel.effect.collect { effect ->
                        if (effect == DebugFeatureFlagSectionContract.Effect.RestartMainActivity) {
                            onFinish(SecretDebugSettingsRoute.Tab.FeatureFlag)
                        }
                    }
                }
            }
        }
    }

    private fun createToolbar() {
        val bar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        val back = ImageButton(context).apply {
            setImageDrawable(context.nativeBackIcon())
            imageTintList = ColorStateList.valueOf(palette.content)
            background = ControlStyle(context, palette).background(radius = 24)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            contentDescription = context.getString(android.R.string.cancel)
            setOnClickListener { requestBack() }
        }
        bar.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(NativeText(context, palette, NativeTextStyle(22f, 28f)).apply {
            text = context.getString(R.string.debug_settings_screen_title)
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(24); marginEnd = dp(16) })
        view.addView(bar, LinearLayout.LayoutParams(-1, dp(64)))
    }

    private fun createTabs() {
        val tabs = LinearLayout(context)
        SecretDebugSettingsRoute.Tab.entries.forEach { tab ->
            val group = column()
            val label = NativeText(context, palette, NativeTextStyle(14f, 20f, weight = 500)).apply {
                text = context.getString(tab.titleRes)
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setOnClickListener { selectedTab = tab; bindTab() }
            }
            val indicator = View(context)
            group.addView(label, LinearLayout.LayoutParams(-1, dp(46)))
            group.addView(indicator, LinearLayout.LayoutParams(-1, dp(2)))
            tabs.addView(group, LinearLayout.LayoutParams(0, dp(48), 1f))
            tabLabels[tab] = label
            tabIndicators[tab] = indicator
        }
        view.addView(tabs)
    }

    private fun bindTab() {
        flagScroll.visibility = if (selectedTab == SecretDebugSettingsRoute.Tab.FeatureFlag) View.VISIBLE else View.GONE
        notificationScroll.visibility = if (selectedTab == SecretDebugSettingsRoute.Tab.Notification) View.VISIBLE else View.GONE
        tabLabels.forEach { (tab, label) ->
            label.isSelected = tab == selectedTab
            label.setTextColor(if (tab == selectedTab) palette.accent else palette.muted)
            tabIndicators.getValue(tab).setBackgroundColor(if (tab == selectedTab) palette.accent else palette.outline)
        }
    }

    private fun bindFlags(state: DebugFeatureFlagSectionContract.State) {
        flagRows.removeAllViews()
        val actions = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        (restore.parent as? ViewGroup)?.removeView(restore)
        (apply.parent as? ViewGroup)?.removeView(apply)
        actions.addView(restore, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(apply, LinearLayout.LayoutParams(-2, -2))
        flagRows.addView(actions)
        restore.bind(context.getString(R.string.debug_settings_feature_flag_restore_default_values),
            state.overrides.isNotEmpty() || state.pendingOverrides.isNotEmpty(), context.nativeButtonPalette())
        apply.bind(context.getString(R.string.debug_settings_feature_flag_apply_changes),
            state.pendingOverrides.isNotEmpty(), context.nativeButtonPalette())
        state.defaults.forEach { (key, default) -> addFlag(state, key, default) }
    }

    private fun addFlag(state: DebugFeatureFlagSectionContract.State, key: FeatureFlagKey, default: Boolean) {
        val checked = state.pendingOverrides[key] ?: state.overrides[key] ?: default
        val changed = key in state.pendingOverrides
        val overridden = (state.pendingOverrides[key] ?: state.overrides[key])?.let { it != default } == true
        val detail = listOfNotNull(
            key.description,
            if (overridden) context.getString(R.string.debug_settings_feature_flag_overridden) +
                context.getString(R.string.debug_settings_feature_flag_default_value, default) else null,
        ).joinToString("\n")
        val toggle = NativeMaterialSwitchView(context, context.nativeSwitchPalette(), checked)
        val row = NativeSettingsRow(context, palette, NativeSettingsRowStyle(
            minHeightDp = 64f, horizontalPaddingDp = 16f, verticalPaddingDp = 8f,
            titleWeight = 400, detailSizeSp = 12f, detailGapDp = 4f,
        )).apply {
            setAccessory(toggle, FrameLayout.LayoutParams(dp(52), dp(32)))
            bind(
                title = (if (changed) context.getString(R.string.debug_settings_feature_flag_modified_indicator) else "") + key.key,
                detail = detail,
                onClick = { flagViewModel.event(FlagEvent.OnToggle(key)) },
            )
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Switch"
                    info.isCheckable = true
                    info.isChecked = checked
                }
            }
        }
        flagRows.addView(row, LinearLayout.LayoutParams(-1, -2))
        flagRows.addView(View(context).apply { setBackgroundColor(palette.outline) }, LinearLayout.LayoutParams(-1, dp(1)))
    }

    private fun createNotificationPanel() {
        notifications.setPadding(dp(16), dp(16), dp(16), dp(24))
        notifications.addView(heading(R.string.debug_settings_notifications_common_notification_information))
        notifications.addView(accountSelector)
        notifications.addView(heading(R.string.debug_settings_notifications_system_notification))
        notifications.addView(systemSelector)
        notifications.addView(systemTrigger)
        listOf(sender, subject, summary, preview).forEach { singleMailFields.addView(it, LinearLayout.LayoutParams(-1, -2)) }
        notifications.addView(singleMailFields)
        notifications.addView(heading(R.string.debug_settings_notifications_in_app_notification))
        notifications.addView(inAppSelector)
        notifications.addView(inAppTrigger)
        notifications.addView(heading(R.string.debug_settings_notification_status_log))
        notifications.addView(status)
        notifications.addView(clearLog)
    }

    private fun bindNotifications(state: DebugNotificationSectionContract.State) {
        val loading = context.getString(R.string.debug_settings_notifications_loading)
        accountSelector.bind(title = state.selectedAccount?.let { it.id.toString().take(4) + ".." +
            it.id.toString().takeLast(4) + " - " + it.name } ?: loading, onClick = {
            val accounts = notificationViewModel.state.value.accounts
            choose(context.getString(R.string.debug_settings_notifications_common_notification_information),
                accounts.map { it.name }) { index -> notificationViewModel.event(NotificationEvent.SelectAccount(accounts[index])) }
        })
        systemSelector.bind(title = state.selectedSystemNotificationType?.simpleName ?: loading, onClick = {
            val types = notificationViewModel.state.value.systemNotificationTypes
            choose(context.getString(R.string.debug_settings_notifications_system_notification),
                types.map { it.simpleName.orEmpty() }) { index ->
                notificationViewModel.event(NotificationEvent.SelectNotificationType(types[index]))
            }
        })
        inAppSelector.bind(title = state.selectedInAppNotificationType?.simpleName ?: loading, onClick = {
            val types = notificationViewModel.state.value.inAppNotificationTypes
            choose(context.getString(R.string.debug_settings_notifications_in_app_notification),
                types.map { it.simpleName.orEmpty() }) { index ->
                notificationViewModel.event(NotificationEvent.SelectNotificationType(types[index]))
            }
        })
        systemTrigger.bind(context.getString(R.string.debug_settings_notifications_trigger_notification),
            state.selectedAccount != null && state.selectedSystemNotificationType != null, context.nativeButtonPalette())
        inAppTrigger.bind(context.getString(R.string.debug_settings_notifications_trigger_notification),
            state.selectedAccount != null && state.selectedInAppNotificationType != null, context.nativeButtonPalette())
        singleMailFields.visibility =
            if (state.selectedSystemNotificationType == MailNotification.NewMailSingleMail::class) View.VISIBLE else View.GONE
        bindingFields = true
        listOf(sender to state.singleNotificationData.sender, subject to state.singleNotificationData.subject,
            summary to state.singleNotificationData.summary, preview to state.singleNotificationData.preview).forEach { (field, value) ->
            if (field.text.toString() != value) field.setText(value)
        }
        bindingFields = false
        status.text = context.getString(R.string.debug_settings_notifications_status) + "\n" +
            state.notificationStatusLog.joinToString("\n")
        status.visibility = if (state.notificationStatusLog.isEmpty()) View.GONE else View.VISIBLE
        clearLog.visibility = status.visibility
    }

    private fun requestBack() {
        if (flagViewModel.state.value.pendingOverrides.isEmpty()) {
            onNavigateBack()
            return
        }
        showDialog(context.getString(R.string.debug_settings_feature_flag_unsaved_changes)) { content, dismiss ->
            content.addView(NativeText(context, palette, NativeTextStyle(14f, 20f)).apply {
                text = context.getString(R.string.debug_settings_feature_flag_unsaved_changes_content_text)
            })
            val actions = LinearLayout(context).apply { gravity = Gravity.END }
            actions.addView(button(R.string.debug_settings_feature_flag_unsaved_changes_leave_button, false) {
                dismiss(); onNavigateBack()
            })
            actions.addView(button(R.string.debug_settings_feature_flag_unsaved_changes_stay_button, false) { dismiss() })
            content.addView(actions)
        }
    }

    private fun choose(title: String, items: List<String>, onSelect: (Int) -> Unit) {
        if (items.isEmpty()) return
        showDialog(title) { content, dismiss ->
            val choices = column()
            items.forEachIndexed { index, label ->
                choices.addView(NativeSettingsRow(context, palette).apply {
                    bind(title = label, onClick = { dismiss(); onSelect(index) })
                })
            }
            content.addView(ScrollView(context).apply { addView(choices) },
                LinearLayout.LayoutParams(-1, minOf(dp(400), dp(56) * items.size)))
        }
    }

    private fun showDialog(title: String, build: (LinearLayout, () -> Unit) -> Unit) {
        if (dialog != null) return
        lateinit var window: NativeFloatingDialog
        window = NativeFloatingDialog(view, context.resources.displayMetrics.density, onDismiss = {
            window.dismiss()
            dialog = null
        }) { dialogContext, _, dismiss ->
            val content = LinearLayout(dialogContext).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(24), dp(24), dp(24))
                background = ControlStyle(dialogContext, palette).shape(palette.raised, radius = 28)
            }
            content.addView(NativeText(dialogContext, palette, NativeTextStyle(24f, 32f)).apply { text = title })
            val firstDialogButton = buttons.size
            build(content) { dismiss(); dialog = null }
            val ownedButtons = buttons.drop(firstDialogButton)
            NativeFloatingDialogContent(
                content,
                bindWindowAccessibility = { it.contentDescription = title },
                dispose = { ownedButtons.forEach { it.close(); buttons.remove(it) } },
            )
        }
        dialog = window
        window.show()
        window.window?.setGravity(Gravity.CENTER)
    }

    private fun button(text: Int, filled: Boolean, onClick: () -> Unit): NativeMaterialButtonView =
        NativeMaterialButtonView(
            context,
            if (filled) NativeUiAppearance.Default.buttons.filled else NativeUiAppearance.Default.buttons.text,
            Density(context),
            createFontFamilyResolver(context),
            onClick = onClick,
        ).apply {
            bind(context.getString(text), true, context.nativeButtonPalette())
            buttons.add(this)
        }

    private fun heading(title: Int) = NativeText(context, palette, NativeTextStyle(16f, 24f, weight = 500)).apply {
        text = context.getString(title)
        setPadding(0, dp(24), 0, dp(12))
    }

    private fun textField(label: Int, changed: (String) -> Unit): NativeTextField =
        NativeTextField(context, palette, NativeTextFieldStyle(minHeightDp = 56f, radiusDp = 4f)).apply {
            hint = context.getString(label)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (!bindingFields) changed(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    companion object {
        private const val SAVED_STATE = "native_debug_settings"
    }
}

private inline fun <reified T : ViewModel> NativeRouteScope.debugViewModel(): T {
    val factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <V : ViewModel> create(modelClass: Class<V>): V = GlobalContext.get().get<T>() as V
    }
    return ViewModelProvider(viewModelStoreOwner, factory)[T::class.java]
}

private fun Context.backDispatcherOwner(): OnBackPressedDispatcherOwner? {
    var current = this
    while (current is ContextWrapper) {
        if (current is OnBackPressedDispatcherOwner) return current
        current = current.baseContext
    }
    return current as? OnBackPressedDispatcherOwner
}
