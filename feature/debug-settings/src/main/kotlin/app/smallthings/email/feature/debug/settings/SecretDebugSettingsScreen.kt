package app.smallthings.email.feature.debug.settings

import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.Space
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
import app.smallthings.email.core.ui.theme.api.ReverbSegmentedTouchTarget
import app.smallthings.email.core.ui.theme.api.ReverbStartTopBarLayout
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.ReverbSheetActionRow
import app.smallthings.email.core.ui.theme.api.nativeButtonPalette
import app.smallthings.email.core.ui.theme.api.nativePalette
import app.smallthings.email.core.ui.theme.api.nativeSwitchPalette
import app.smallthings.email.feature.debug.settings.featureflag.DebugFeatureFlagSectionContract
import app.smallthings.email.feature.debug.settings.featureflag.DebugFeatureFlagSectionViewModel
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsRoute
import app.smallthings.email.feature.debug.settings.notification.DebugNotificationSectionContract
import app.smallthings.email.feature.debug.settings.notification.DebugNotificationSectionViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.content.MailNotification
import kotlin.reflect.KClass
import smallthingz.ui.common.DropdownContent
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeFloatingDialog
import smallthingz.ui.components.NativeFloatingDialogContent
import smallthingz.ui.components.NativeFloatingPanelSurface
import smallthingz.ui.components.NativeButtonTouchTarget
import smallthingz.ui.components.NativeChoice
import smallthingz.ui.components.NativeLabeledTextField
import smallthingz.ui.components.NativeToolbarBackground
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeMaterialSwitchView
import smallthingz.ui.components.NativeModalWindowRuntime
import smallthingz.ui.components.NativeSettingsRow
import smallthingz.ui.components.NativeSettingsRowStyle
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.text.view.ParagraphView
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
    private val ui = context.reverbUiEnvironment()
    private val palette = ui.colors.settingsControls
    private val expansionRuntime = NativeModalWindowRuntime(context)
    private var expansionsClosed = false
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
        background = ui.appearance.backdrops.pageBackground(ui.colors)
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }
    private val tabs = ui.appearance.settingsSelectors.createSegmentedControl(context, palette, ui.textDensity.density)
    private val tabTarget = ReverbSegmentedTouchTarget(context, tabs)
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
        addView(NativeButtonTouchTarget(restore), LinearLayout.LayoutParams(0, -2, 1f))
        addView(NativeButtonTouchTarget(apply), LinearLayout.LayoutParams(-2, -2))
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
    private val status = NativeText(context, palette, NativeTextStyle(14f, 20f))
    private val clearLog = button(R.string.debug_settings_notifications_clear_status_log, false) {
        if (acceptsStatusLogInput()) notificationViewModel.event(NotificationEvent.ClearStatusLog)
    }


    private val statusContent = column()
    private val singleMailExpansion = NativeDebugExpansion(
        context,
        notificationViewModel.state.value.selectedSystemNotificationType == MailNotification.NewMailSingleMail::class,
        expansionRuntime.scope,
        singleMailFields,
    ) { acceptsTabInput(SecretDebugSettingsRoute.Tab.Notification) }
    private val statusExpansion = NativeDebugExpansion(
        context,
        notificationViewModel.state.value.notificationStatusLog.isNotEmpty(),
        expansionRuntime.scope,
        statusContent,
    ) { acceptsTabInput(SecretDebugSettingsRoute.Tab.Notification) }
    private val expansionAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = syncExpansionRuntime()
        override fun onViewDetachedFromWindow(view: View) = expansionRuntime.setStarted(false)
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
            override fun onStop(owner: LifecycleOwner) {
                dropdowns.dismiss()
                expansionRuntime.setStarted(false)
            }
            override fun onDestroy(owner: LifecycleOwner) {
                expansionsClosed = true
                view.removeOnAttachStateChangeListener(expansionAttachment)
                accountSelector.close()
                systemSelector.close()
                inAppSelector.close()
                dropdowns.close()
                tabTarget.close()
                singleMailExpansion.close()
                statusExpansion.close()
                retainedFlags.values.forEach { it.close() }
                retainedFlags.clear()
                expansionRuntime.close()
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
        val recipe = ui.appearance.toolbars
        val back = NativeToolbarBackAction(context, ui).apply { bind(ui, onBack = ::requestBack) }
        val title = ParagraphView(context, ui.appearance.typography[recipe.centeredTitleRole], ui.textDensity,
            ui.fontResolver, recipe.contentColor(ui.colors)).apply {
            setText(context.getString(R.string.debug_settings_screen_title))
            isAccessibilityHeading = true
        }
        val bar = ReverbStartTopBarLayout(context, ui.textDensity.density, back, title, Space(context), recipe)
        NativeToolbarBackground(bar, recipe, recipe.backgroundColor(ui.colors))
        view.addView(bar, LinearLayout.LayoutParams(-1, -2))
    }

    private fun createTabs() {
        tabs.onSelectionRequest = { id ->
            val tab = SecretDebugSettingsRoute.Tab.entries.firstOrNull { it.name == id }
            if (tab != null) {
                if (tab != selectedTab) dropdowns.dismiss()
                selectedTab = tab
                bindTab()
            }
            tab != null
        }
        val side = (ui.appearance.settingsSelectors.retentionSection.sideInsetDp * ui.textDensity.density).toInt()
        view.addView(tabTarget, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = side
            marginEnd = side
        })
        flagRows.setPaddingRelative(side, 0, side, 0)
        notifications.setPaddingRelative(side, 0, side, dp(24))
    }

    private fun bindTab() {
        flagScroll.visibility = if (selectedTab == SecretDebugSettingsRoute.Tab.FeatureFlag) View.VISIBLE else View.GONE
        notificationScroll.visibility = if (selectedTab == SecretDebugSettingsRoute.Tab.Notification) View.VISIBLE else View.GONE
        tabs.bind(SecretDebugSettingsRoute.Tab.entries.map { NativeChoice(it.name, context.getString(it.titleRes)) },
            selectedTab.name, palette, ui.textDensity.density)
    }

    private fun bindFlags(state: DebugFeatureFlagSectionContract.State) {
        if (flagActions.parent == null) flagRows.addView(flagActions)
        restore.bind(context.getString(R.string.debug_settings_feature_flag_restore_default_values),
            state.overrides.isNotEmpty() || state.pendingOverrides.isNotEmpty(), context.nativeButtonPalette())
        apply.bind(context.getString(R.string.debug_settings_feature_flag_apply_changes),
            state.pendingOverrides.isNotEmpty(), context.nativeButtonPalette())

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
        private var checked = initialState.pendingOverrides[key] ?: initialState.overrides[key] ?: default
        private val toggle = NativeMaterialSwitchView(context, context.nativeSwitchPalette(), checked)
        private val row = NativeSettingsRow(context, palette, NativeSettingsRowStyle(
            minHeightDp = 64f, horizontalPaddingDp = 16f, verticalPaddingDp = 8f,
            titleWeight = 400, detailSizeSp = 12f, detailGapDp = 4f,
        ))
        private val explanation = NativeText(context, palette, NativeTextStyle(12f, 16f)).apply {
            setPaddingRelative(dp(16), 0, dp(16), dp(8))
        }
        private val reveal = NativeDebugExpansion(
            context,
            (initialState.pendingOverrides[key] ?: initialState.overrides[key])?.let { it != default } == true,
            expansionRuntime.scope,
            explanation,
        ) { acceptsTabInput(SecretDebugSettingsRoute.Tab.FeatureFlag) }
        val container = column().apply {
            addView(row, LinearLayout.LayoutParams(-1, -2))
            addView(reveal, LinearLayout.LayoutParams(-1, -2))
            addView(View(context).apply { setBackgroundColor(palette.outline) }, LinearLayout.LayoutParams(-1, dp(1)))
        }

        init {
            row.setAccessory(toggle, FrameLayout.LayoutParams(dp(52), dp(32)))
            row.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Switch"
                    info.isCheckable = true
                    info.isChecked = checked
                }
            }
        }

        fun bind(state: DebugFeatureFlagSectionContract.State, default: Boolean) {
            if (retired) return
            checked = state.pendingOverrides[key] ?: state.overrides[key] ?: default
            val changed = key in state.pendingOverrides
            val overridden = (state.pendingOverrides[key] ?: state.overrides[key])?.let { it != default } == true
            row.applyPalette(context.nativePalette())
            row.bind(
                title = (if (changed) context.getString(R.string.debug_settings_feature_flag_modified_indicator) else "") + key.key,
                detail = key.description,
                onClick = {
                    if (!retired && acceptsTabInput(SecretDebugSettingsRoute.Tab.FeatureFlag) &&
                        key in flagViewModel.state.value.defaults
                    ) {
                        flagViewModel.event(FlagEvent.OnToggle(key))
                    }
                },
            )
            toggle.setPalette(context.nativeSwitchPalette())
            toggle.setState(checked, enabled = true)
            explanation.text = context.getString(R.string.debug_settings_feature_flag_overridden) + " " +
                context.getString(R.string.debug_settings_feature_flag_default_value, default)
            reveal.bindVisible(overridden)
        }

        override fun close() {
            if (retired) return
            retired = true
            row.isEnabled = false
            reveal.close()
        }
    }

    private fun createNotificationPanel() {
        notifications.addView(accountSelector)
        notifications.addView(systemSelector)
        notifications.addView(NativeButtonTouchTarget(systemTrigger))
        singleMailFields.addView(ui.appearance.joinedFields.createGroup(context, ui.colors, sender, subject, summary, preview).view)
        notifications.addView(singleMailExpansion)
        notifications.addView(inAppSelector)
        notifications.addView(NativeButtonTouchTarget(inAppTrigger))
        statusContent.addView(heading(R.string.debug_settings_notification_status_log))
        statusContent.addView(status)
        statusContent.addView(NativeButtonTouchTarget(clearLog))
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
            state.selectedAccount != null && state.selectedSystemNotificationType != null, context.nativeButtonPalette())
        inAppTrigger.bind(context.getString(R.string.debug_settings_notifications_trigger_notification),
            state.selectedAccount != null && state.selectedInAppNotificationType != null, context.nativeButtonPalette())
        val singleMailVisible = state.selectedSystemNotificationType == MailNotification.NewMailSingleMail::class
        singleMailExpansion.bindVisible(singleMailVisible)
        listOf(sender, subject, summary, preview).forEach { it.isEnabled = singleMailVisible }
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
            statusVisible, context.nativeButtonPalette())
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
        expansionRuntime.setStarted(
            !expansionsClosed && view.isAttachedToWindow &&
                scope.lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
        )
    }

    private fun requestBack() {
        if (dropdowns.isExpanded) {
            dropdowns.dismiss()
            return
        }
        if (flagViewModel.state.value.pendingOverrides.isEmpty()) {
            onNavigateBack()
            return
        }
        showDialog(context.getString(R.string.debug_settings_feature_flag_unsaved_changes)) { content, dismiss ->
            val recipe = ui.appearance.floatingWindowRecipe
            val message = context.getString(R.string.debug_settings_feature_flag_unsaved_changes_content_text)
            content.addView(ParagraphView(content.context, ui.appearance.typography[recipe.summaryRole],
                ui.textDensity, ui.fontResolver, ui.colors.onSurfaceVariant).apply {
                setText(message)
                contentDescription = message
            })
            val leave = button(R.string.debug_settings_feature_flag_unsaved_changes_leave_button, false) {
                dismiss(); onNavigateBack()
            }
            val stay = button(R.string.debug_settings_feature_flag_unsaved_changes_stay_button, true) { dismiss() }
            content.addView(ReverbSheetActionRow(content.context, listOf(leave, stay)), LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(ui.appearance.modals.sheet.actionsGapDp)
            })
        }
    }

    private inner class DebugChoice<T : Any>(titleRes: Int, onSelected: (T) -> Unit) :
        FrameLayout(this@NativeDebugSettingsScreen.context), AutoCloseable {
        private val label = context.getString(titleRes)
        private val loading = context.getString(R.string.debug_settings_notifications_loading)
        private val readOnly = NativeSettingsRow(context, palette)
        private val field = dropdowns.field(context, DropdownContent<T?>(label, null, emptyList()) { loading }) { value ->
            if (value != null) onSelected(value)
        }

        init {
            addView(readOnly)
            addView(field.view)
        }

        fun bind(selected: T?, options: List<T>, name: (T) -> String) {
            val content = DropdownContent<T?>(label, selected, options) { it?.let(name) ?: loading }
            field.bind(content)
            val fixed = options.none { it != selected }
            readOnly.visibility = if (fixed) View.VISIBLE else View.GONE
            readOnly.bind(title = label, detail = content.optionLabel(selected))
        }

        override fun close() = field.close()
    }

    private fun showDialog(title: String, build: (LinearLayout, () -> Unit) -> Unit) {
        if (dialog != null) return
        lateinit var window: NativeFloatingDialog
        window = NativeFloatingDialog(view, context.resources.displayMetrics.density, onDismiss = {
            window.dismiss()
            dialog = null
        }) { dialogContext, _, dismiss ->
            val recipe = ui.appearance.floatingWindowRecipe
            val content = LinearLayout(dialogContext).apply { orientation = LinearLayout.VERTICAL }
            content.addView(ParagraphView(dialogContext, ui.appearance.typography[recipe.headlineRole],
                ui.textDensity, ui.fontResolver, ui.colors.onSurface).apply {
                setText(title)
                isAccessibilityHeading = true
                contentDescription = title
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(recipe.headingGapDp) })
            val firstDialogButton = buttons.size
            build(content) { dismiss(); dialog = null }
            val ownedButtons = buttons.drop(firstDialogButton)
            val viewport = ScrollView(dialogContext).apply {
                setPadding(dp(recipe.horizontalPaddingDp.toFloat()), dp(recipe.topPaddingDp.toFloat()),
                    dp(recipe.horizontalPaddingDp.toFloat()), dp(recipe.bottomPaddingDp.toFloat()))
                addView(content)
            }
            val panel = object : NativeFloatingPanelSurface(dialogContext, ui.textDensity.density, recipe, ui.colors) {
                init { setPanelViewport(viewport) }
            }
            NativeFloatingDialogContent(
                panel,
                bindWindowAccessibility = { it.contentDescription = title },
                dispose = {
                    ownedButtons.forEach { it.close(); buttons.remove(it) }
                },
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

    private fun textField(label: Int, changed: (String) -> Unit): NativeLabeledTextField =
        ui.appearance.joinedFields.createField(context, ui.colors, context.getString(label)).apply {
            editor.hint = context.getString(label)
            editor.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (!bindingFields && acceptsSingleMailInput()) changed(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    private fun dp(value: Float) = (value * context.resources.displayMetrics.density + 0.5f).toInt()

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
