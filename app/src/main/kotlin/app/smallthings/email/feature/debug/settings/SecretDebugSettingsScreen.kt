package app.smallthings.email.feature.debug.settings

import app.smallthings.email.core.ui.nativeui.MailParagraph
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.android.R
import android.widget.EditText
import app.smallthings.email.compat.core.android.common.activity.findActivity
import app.smallthings.email.core.ui.dialog.NativeSheetEdge
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.setting.dialog.SettingsSegments
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativePageBackground
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import org.smallthingz.ui.MailFormEditor
import org.smallthingz.ui.MailFormGroup
import org.smallthingz.ui.SettingsActionRow

import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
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
import app.smallthings.email.core.ui.theme.api.NativeToolbarBackAction
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.debug.settings.featureflag.DebugFeatureFlagSectionContract
import app.smallthings.email.feature.debug.settings.featureflag.DebugFeatureFlagSectionViewModel
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsRoute
import app.smallthings.email.feature.debug.settings.notification.DebugNotificationSectionContract
import app.smallthings.email.feature.debug.settings.notification.DebugNotificationSectionViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.content.MailNotification
import kotlin.reflect.KClass
import app.smallthings.email.core.ui.theme.api.ReverbChoiceContent
import org.koin.core.context.GlobalContext
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow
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
    private val palette = context.nativeSemanticPalette()
    private var expansionsClosed = false
    private val buttons = mutableListOf<MaterialActionButton>()
    private val flagViewModel = scope.debugViewModel<DebugFeatureFlagSectionViewModel>()
    private val notificationViewModel = scope.debugViewModel<DebugNotificationSectionViewModel>()
    private var dialog: PortableDialogWindow? = null
    private var bindingFields = false
    private var selectedTab = scope.savedStateRegistryOwner.savedStateRegistry
        .consumeRestoredStateForKey(SAVED_STATE)?.getString("tab")
        ?.let { name -> SecretDebugSettingsRoute.Tab.entries.find { it.name == name } } ?: starterTab
    val view = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = context.nativePageBackground()
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    private val tabs = SettingsSegments(context)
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
    private val flagActions = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(restore, LinearLayout.LayoutParams(0, -2, 1f))
        addView(apply, LinearLayout.LayoutParams(-2, -2))
    }
    private val retainedFlags = linkedMapOf<FeatureFlagKey, FlagRow>()
    private val dropdowns = ReverbDropdownOwner(view) {
        acceptsTabInput(SecretDebugSettingsRoute.Tab.Notification) && dialog == null
    }
    private val accountSelector = DebugChoice<AccountId>(R.string.debug_settings_notifications_common_notification_information) { id ->
        notificationViewModel.state.value.accounts.find { it.id == id }?.let {
            notificationViewModel.event(NotificationEvent.SelectAccount(it))
        }
    }
    private val systemSelector = DebugChoice<KClass<out Notification>>(R.string.debug_settings_notifications_system_notification) { type ->
        if (type in notificationViewModel.state.value.systemNotificationTypes) {
            notificationViewModel.event(NotificationEvent.SelectNotificationType(type))
        }
    }
    private val inAppSelector = DebugChoice<KClass<out Notification>>(R.string.debug_settings_notifications_in_app_notification) { type ->
        if (type in notificationViewModel.state.value.inAppNotificationTypes) {
            notificationViewModel.event(NotificationEvent.SelectNotificationType(type))
        }
    }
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
    private val status = MailParagraph(context, MailParagraphRole.BODY_MEDIUM, palette.onSurface)
    private val clearLog = button(R.string.debug_settings_notifications_clear_status_log, false) {
        if (acceptsStatusLogInput()) notificationViewModel.event(NotificationEvent.ClearStatusLog)
    }

    private val statusContent = column()
    private val singleMailExpansion = NativeDebugExpansion(
        context,
        notificationViewModel.state.value.selectedSystemNotificationType == MailNotification.NewMailSingleMail::class,
        singleMailFields,
    ) { acceptsTabInput(SecretDebugSettingsRoute.Tab.Notification) }
    private val statusExpansion = NativeDebugExpansion(
        context,
        notificationViewModel.state.value.notificationStatusLog.isNotEmpty(),
        statusContent,
    ) { acceptsTabInput(SecretDebugSettingsRoute.Tab.Notification) }
    private val expansionAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = syncExpansionRuntime()
        override fun onViewDetachedFromWindow(view: View) = setExpansionsStarted(false)
    }

    init {
        view.addOnAttachStateChangeListener(expansionAttachment)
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
            override fun onStart(owner: LifecycleOwner) = syncExpansionRuntime()
            override fun onResume(owner: LifecycleOwner) { dialog?.setOwnerResumed(true) }
            override fun onPause(owner: LifecycleOwner) { dialog?.setOwnerResumed(false) }
            override fun onStop(owner: LifecycleOwner) {
                dropdowns.dismiss()
                setExpansionsStarted(false)
            }
            override fun onDestroy(owner: LifecycleOwner) {
                expansionsClosed = true
                view.removeOnAttachStateChangeListener(expansionAttachment)
                accountSelector.close()
                systemSelector.close()
                inAppSelector.close()
                dropdowns.close()
                tabs.close()
                singleMailExpansion.close()
                statusExpansion.close()
                retainedFlags.values.forEach { it.close() }
                retainedFlags.clear()
                dialog?.let { it.close(); it.dialog.dismiss() }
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
        val back = NativeToolbarBackAction(context)
        back.bind(onBack = { requestBack(NativeSheetEdge.fromTrigger(back)) })
        val title = MailParagraph(context, MailParagraphRole.TITLE_LARGE, palette.onSurface).apply {
            setPlainText(context.getString(R.string.debug_settings_screen_title))
            isAccessibilityHeading = true
        }
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPaddingRelative(dp(4), 0, dp(16), 0)
            addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        }
        view.addView(bar, LinearLayout.LayoutParams(-1, -2))
    }

    private fun createTabs() {
        val side = dp(16)
        view.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = side
            marginEnd = side
        })
        flagRows.setPaddingRelative(side, 0, side, 0)
        notifications.setPaddingRelative(side, 0, side, dp(24))
    }

    private fun bindTab() {
        flagScroll.visibility = if (selectedTab == SecretDebugSettingsRoute.Tab.FeatureFlag) View.VISIBLE else View.GONE
        notificationScroll.visibility = if (selectedTab == SecretDebugSettingsRoute.Tab.Notification) View.VISIBLE else View.GONE
        tabs.bind(SecretDebugSettingsRoute.Tab.entries.map { it.name to context.getString(it.titleRes) },
            selectedTab.name, true) { id ->
            val next = SecretDebugSettingsRoute.Tab.valueOf(id)
            if (next != selectedTab) dropdowns.dismiss()
            selectedTab = next
            bindTab()
        }
    }

    private fun bindFlags(state: DebugFeatureFlagSectionContract.State) {
        if (flagActions.parent == null) flagRows.addView(flagActions)
        restore.bind(context.getString(R.string.debug_settings_feature_flag_restore_default_values),
            state.overrides.isNotEmpty() || state.pendingOverrides.isNotEmpty(), context.nativeThemeIsDark())
        apply.bind(context.getString(R.string.debug_settings_feature_flag_apply_changes),
            state.pendingOverrides.isNotEmpty(), context.nativeThemeIsDark())

        (retainedFlags.keys - state.defaults.keys).forEach { key ->
            retainedFlags.remove(key)?.let { item ->
                item.close()
                flagRows.removeView(item.container)
            }
        }
        state.defaults.forEach { (key, default) ->
            val item = retainedFlags.getOrPut(key) { FlagRow(key, default, state) }
            item.bind(state, default)
            if (item.container.parent == null) flagRows.addView(item.container, LinearLayout.LayoutParams(-1, -2))
        }
        val ordered = state.defaults.keys.map { retainedFlags.getValue(it).container }
        if (ordered.indices.any { flagRows.getChildAt(it + 1) !== ordered[it] }) {
            // Preserve retained Views even if a future catalog publishes a different order.
            ordered.forEach(flagRows::bringChildToFront)
        }
    }

    private inner class FlagRow(
        private val key: FeatureFlagKey,
        default: Boolean,
        initialState: DebugFeatureFlagSectionContract.State,
    ) : AutoCloseable {
        private var retired = false
        private val title = MailParagraph(context, MailParagraphRole.BODY_LARGE, palette.onSurface)
        private val detail = MailParagraph(context, MailParagraphRole.BODY_SMALL, palette.onSurfaceVariant)
        private val row = SettingsToggleRow(
            context, title, detail, SettingsSwitchMark(context, darkTheme = context.nativeThemeIsDark()),
            onChanged = {
                if (!retired && acceptsTabInput(SecretDebugSettingsRoute.Tab.FeatureFlag) &&
                    key in flagViewModel.state.value.defaults
                ) {
                    flagViewModel.event(FlagEvent.OnToggle(key))
                }
            },
        )
        private val explanation = MailParagraph(context, MailParagraphRole.BODY_SMALL, palette.onSurface).apply {
            setPaddingRelative(dp(16), 0, dp(16), dp(8))
        }
        private val reveal = NativeDebugExpansion(
            context,
            (initialState.pendingOverrides[key] ?: initialState.overrides[key])?.let { it != default } == true,
            explanation,
        ) { acceptsTabInput(SecretDebugSettingsRoute.Tab.FeatureFlag) }
        val container = column().apply {
            addView(row, LinearLayout.LayoutParams(-1, -2))
            addView(reveal, LinearLayout.LayoutParams(-1, -2))
            addView(View(context).apply { setBackgroundColor(palette.outline) }, LinearLayout.LayoutParams(-1, dp(1)))
        }

        fun setStarted(started: Boolean) = reveal.setStarted(started)

        fun bind(state: DebugFeatureFlagSectionContract.State, default: Boolean) {
            setStarted(view.isAttachedToWindow && scope.lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
            if (retired) return
            val checked = state.pendingOverrides[key] ?: state.overrides[key] ?: default
            val changed = key in state.pendingOverrides
            val overridden = (state.pendingOverrides[key] ?: state.overrides[key])?.let { it != default } == true
            val colors = context.nativeSemanticPalette()
            title.animateTextColor(colors.onSurface)
            detail.animateTextColor(colors.onSurfaceVariant)
            title.text = (if (changed) context.getString(R.string.debug_settings_feature_flag_modified_indicator) else "") + key.key
            detail.text = key.description
            detail.visibility = if (key.description.isNullOrEmpty()) View.GONE else View.VISIBLE
            row.bindToggle(checked, true, context.nativeThemeIsDark())
            explanation.text = context.getString(R.string.debug_settings_feature_flag_overridden) + " " +
                context.getString(R.string.debug_settings_feature_flag_default_value, default)
            reveal.bindVisible(overridden)
        }

        override fun close() {
            if (retired) return
            retired = true
            row.close()
            reveal.close()
        }
    }

    private fun createNotificationPanel() {
        notifications.addView(accountSelector)
        notifications.addView(systemSelector)
        notifications.addView(systemTrigger)
        singleMailFields.addView(MailFormGroup(context).apply {
            bindPalette(context.nativeReaderPalette(), context.nativeThemeIsDark())
            listOf(sender, subject, summary, preview).forEach { addView(it.field) }
        })
        notifications.addView(singleMailExpansion)
        notifications.addView(inAppSelector)
        notifications.addView(inAppTrigger)
        statusContent.addView(heading(R.string.debug_settings_notification_status_log))
        statusContent.addView(status)
        statusContent.addView(clearLog)
        notifications.addView(statusExpansion)
    }

    private fun bindNotifications(state: DebugNotificationSectionContract.State) {
        dropdowns.bindTheme()
        val accounts = state.accounts.associateBy { it.id }
        accountSelector.bind(state.selectedAccount?.id, accounts.keys.toList()) { id ->
            val value = id.toString()
            value.take(4) + ".." + value.takeLast(4) + " - " + accounts[id]?.name.orEmpty()
        }
        systemSelector.bind(state.selectedSystemNotificationType, state.systemNotificationTypes) { it.simpleName.orEmpty() }
        inAppSelector.bind(state.selectedInAppNotificationType, state.inAppNotificationTypes) { it.simpleName.orEmpty() }
        systemTrigger.bind(context.getString(R.string.debug_settings_notifications_trigger_notification),
            state.selectedAccount != null && state.selectedSystemNotificationType != null, context.nativeThemeIsDark())
        inAppTrigger.bind(context.getString(R.string.debug_settings_notifications_trigger_notification),
            state.selectedAccount != null && state.selectedInAppNotificationType != null, context.nativeThemeIsDark())
        val singleMailVisible = state.selectedSystemNotificationType == MailNotification.NewMailSingleMail::class
        singleMailExpansion.bindVisible(singleMailVisible)
        listOf(sender, subject, summary, preview).forEach { it.field.setEditorEnabled(singleMailVisible) }
        bindingFields = true
        listOf(sender to state.singleNotificationData.sender, subject to state.singleNotificationData.subject,
            summary to state.singleNotificationData.summary, preview to state.singleNotificationData.preview).forEach { (field, value) ->
            if (field.editor.text.toString() != value) field.editor.setText(value)
        }
        bindingFields = false
        status.text = context.getString(R.string.debug_settings_notifications_status) + "\n" +
            state.notificationStatusLog.joinToString("\n")
        val statusVisible = state.notificationStatusLog.isNotEmpty()
        statusExpansion.bindVisible(statusVisible)
        clearLog.bind(context.getString(R.string.debug_settings_notifications_clear_status_log),
            statusVisible, context.nativeThemeIsDark())
    }

    private fun acceptsTabInput(tab: SecretDebugSettingsRoute.Tab): Boolean =
        !expansionsClosed && selectedTab == tab && view.isAttachedToWindow && view.isShown && view.hasWindowFocus() &&
            scope.lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun acceptsSingleMailInput(): Boolean =
        acceptsTabInput(SecretDebugSettingsRoute.Tab.Notification) &&
            notificationViewModel.state.value.selectedSystemNotificationType == MailNotification.NewMailSingleMail::class &&
            singleMailExpansion.acceptsNativeInput

    private fun acceptsStatusLogInput(): Boolean =
        acceptsTabInput(SecretDebugSettingsRoute.Tab.Notification) &&
            notificationViewModel.state.value.notificationStatusLog.isNotEmpty() && statusExpansion.acceptsNativeInput

    private fun syncExpansionRuntime() {
        setExpansionsStarted(
            !expansionsClosed && view.isAttachedToWindow &&
                scope.lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
        )
    }

    private fun setExpansionsStarted(started: Boolean) {
        singleMailExpansion.setStarted(started)
        statusExpansion.setStarted(started)
        retainedFlags.values.forEach { it.setStarted(started) }
    }

    private fun requestBack(entryEdge: NativeSheetEdge? = null) {
        if (dropdowns.isExpanded) {
            dropdowns.dismiss()
            return
        }
        if (flagViewModel.state.value.pendingOverrides.isEmpty()) {
            onNavigateBack()
            return
        }
        if (dialog != null) return
        val activity = context.findActivity() ?: return
        val window = PortableDialogWindow(context, activity.window,
            context.getString(R.string.debug_settings_feature_flag_unsaved_changes),
            context.getString(R.string.debug_settings_feature_flag_unsaved_changes_content_text),
            context.getString(R.string.debug_settings_feature_flag_unsaved_changes_leave_button),
            context.getString(R.string.debug_settings_feature_flag_unsaved_changes_stay_button),
            androidx.appcompat.R.attr.isLightTheme, edge = entryEdge ?: NativeSheetEdge.BOTTOM,
            dismissBeforeDecision = true, takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
        ) { decision -> if (decision == SheetDecision.SECONDARY) onNavigateBack() }
        dialog = window
        window.dialog.setOnDismissListener {
            window.close()
            if (dialog === window) dialog = null
        }
        window.setOwnerResumed(scope.lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        if (entryEdge == null) window.dialog.window?.setGravity(Gravity.CENTER)
        window.dialog.show()
    }

    private inner class DebugChoice<T : Any>(titleRes: Int, onSelected: (T) -> Unit) :
        FrameLayout(this@NativeDebugSettingsScreen.context), AutoCloseable {
        private val label = context.getString(titleRes)
        private val loading = context.getString(R.string.debug_settings_notifications_loading)
        private val readOnly = SettingsActionRow(context, androidx.appcompat.R.attr.isLightTheme)
        private val field = dropdowns.field(context, ReverbChoiceContent<T?>(label, null, emptyList()) { loading }) { value ->
            if (value != null) onSelected(value)
        }

        init {
            addView(readOnly)
            addView(field.view)
        }

        fun bind(selected: T?, options: List<T>, name: (T) -> String) {
            val content = ReverbChoiceContent<T?>(label, selected, options) { it?.let(name) ?: loading }
            field.bind(content)
            val fixed = options.none { it != selected }
            readOnly.visibility = if (fixed) View.VISIBLE else View.GONE
            readOnly.bind(label, content.optionLabel(selected), null)
            field.view.visibility = if (fixed) View.GONE else View.VISIBLE
        }

        override fun close() = field.close()
    }

    private fun button(text: Int, filled: Boolean, onClick: () -> Unit): MaterialActionButton =
        MaterialActionButton(
            context,
            if (filled) MaterialActionButton.Role.FILLED else MaterialActionButton.Role.TEXT,
            onClick,
        ).apply {
            bind(context.getString(text), true, context.nativeThemeIsDark())
            buttons.add(this)
        }

    private fun heading(title: Int) = MailParagraph(context, MailParagraphRole.TITLE_SMALL, palette.onSurface).apply {
        text = context.getString(title)
        setPadding(0, dp(24), 0, dp(12))
    }

    private class DebugEditor(val editor: EditText, val field: MailFormEditor)

    private fun textField(label: Int, changed: (String) -> Unit): DebugEditor {
        val title = context.getString(label)
        val editor = EditText(context).apply {
            id = View.generateViewId()
            hint = title
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (!bindingFields && acceptsSingleMailInput()) changed(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        val field = MailFormEditor(context, title, editor, R.style.TextAppearance_Email_BodySmall,
            R.style.TextAppearance_Email_BodyLarge).apply { bindPalette(context.nativeReaderPalette(), palette.error) }
        return DebugEditor(editor, field)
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
