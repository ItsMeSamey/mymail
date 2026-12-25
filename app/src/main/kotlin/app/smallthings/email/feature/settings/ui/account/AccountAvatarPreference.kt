package app.smallthings.email.legacy.ui.settings.account

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.text.method.LinkMovementMethod
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import androidx.appcompat.R as AppCompatR
import androidx.core.view.children
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.smallthings.email.android.R
import app.smallthings.email.android.R as DesignR
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.ui.dialog.PortableDialogWindow
import app.smallthings.email.core.ui.dialog.SheetContentSlots
import app.smallthings.email.core.ui.dialog.SheetDecision
import app.smallthings.email.core.ui.setting.dialog.SettingsSegments
import app.smallthings.email.core.ui.theme.api.ReverbChoiceContent
import app.smallthings.email.core.ui.theme.api.ReverbChoiceField
import app.smallthings.email.core.ui.theme.api.ReverbDropdownOwner
import app.smallthings.email.core.ui.theme.api.ReverbSheetWindowOwner
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.feature.account.avatar.Avatar
import app.smallthings.email.feature.account.avatar.ui.AvatarColors
import app.smallthings.email.feature.account.avatar.ui.AvatarSize
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.feature.account.avatar.ui.accountAvatarIconTint
import app.smallthings.email.feature.account.settings.api.AvatarEditorTarget
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.job.LegacyMailJobManager
import app.smallthings.email.legacy.notification.NotificationChannelManager
import app.smallthings.email.legacy.notification.NotificationController
import app.smallthings.email.legacy.ui.settings.general.bindNative
import app.smallthings.email.legacy.ui.settings.general.reverbDropdownOwner
import java.util.concurrent.ExecutorService
import java.util.function.Consumer
import kotlin.math.roundToInt
import net.thunderbird.components.core.logging.Logger
import org.openintents.openpgp.util.OpenPgpKeyPreference
import org.smallthingz.ui.MaterialActionButton
import org.smallthingz.ui.NativeSettingsLabel
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.SettingsActionRow
import org.smallthingz.ui.SettingsSwitchMark
import org.smallthingz.ui.SettingsToggleRow
import org.smallthingz.ui.ToolbarIconAction
import org.smallthingz.ui.settingsGroupBackground

class AccountAvatarPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs) {
    private var avatar: Avatar? = null
    private var color: Int = 0
    var onEditAvatar: ((AvatarEditorTarget) -> Unit)? = null

    init {
        isPersistent = false
        isSelectable = false
        layoutResource = R.layout.preference_reverb
    }

    fun bindAvatar(avatar: Avatar, color: Int) {
        if (this.avatar != avatar || this.color != color) {
            this.avatar = avatar
            this.color = color
            notifyChanged()
        }
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.itemView.isClickable = false
        holder.itemView.isFocusable = false
        holder.itemView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        holder.isDividerAllowedAbove = false
        holder.isDividerAllowedBelow = false

        val container = holder.findViewById(R.id.reverb_preference_content) as FrameLayout
        val binding = (container.getChildAt(0) as? AccountAvatarHeader) ?: AccountAvatarHeader(
            container.context,
        ).also {
            container.removeAllViews()
            container.addView(
                it,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT),
            )
        }
        binding.bind(avatar, color, holder.reverbDropdownOwner()) { target ->
            val edit = onEditAvatar ?: return@bind false
            edit(target)
            true
        }
    }
}

private class AccountAvatarHeader(context: Context) :
    LinearLayout(context), DefaultLifecycleObserver {
    private var dark = context.nativeThemeIsDark()
    private var hasBound = false
    private val editLabel = context.getString(R.string.account_settings_avatar)
    private val colorLabel = context.getString(R.string.account_settings_notification_light_account_color)
    private val colorSwatch = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val colorAction = ToolbarIconAction(context, colorSwatch, colorLabel, AppCompatR.attr.isLightTheme)
    private val editAction = ToolbarIconAction(context, context.getDrawable(DesignR.drawable.ic_edit), editLabel, AppCompatR.attr.isLightTheme)
    private val preview = NativeAvatarView(context).apply {
        contentDescription = context.getString(R.string.account_settings_avatar_preview)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private val types = linkedMapOf(
        AvatarEditorTarget.MONOGRAM to R.string.account_settings_avatar_mode_monogram,
        AvatarEditorTarget.ICON to R.string.account_settings_avatar_mode_icon,
        AvatarEditorTarget.IMAGE to R.string.account_settings_avatar_mode_image,
    )
    private val selector = SettingsSegments(context)
    private var selectorWidth: Int? = null
    private var dropdownOwner: ReverbDropdownOwner? = null
    private var dropdown: ReverbChoiceField<AvatarEditorTarget>? = null
    private var pendingResize: Runnable? = null
    private var needsDropdown = false
    private var owner: LifecycleOwner? = null
    private var avatar: Avatar? = null
    private var color = 0
    private var onEdit: (AvatarEditorTarget) -> Boolean = { false }

    private val selectedMode: AvatarEditorTarget
        get() = when (avatar) {
            is Avatar.Image -> AvatarEditorTarget.IMAGE
            is Avatar.Icon -> AvatarEditorTarget.ICON
            else -> AvatarEditorTarget.MONOGRAM
        }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPaddingRelative(dp(16), dp(16), dp(16), dp(12))
        val hero = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(colorAction, LayoutParams(dp(48), dp(48)))
            addView(preview, LayoutParams(dp(64), dp(64)).apply { marginStart = dp(16) })
            addView(editAction, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(16) })
        }
        addView(hero, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(selector, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })

    }

    fun bind(
        avatar: Avatar?,
        color: Int,
        dropdownOwner: ReverbDropdownOwner?,
        onEdit: (AvatarEditorTarget) -> Boolean,
    ) {
        this.onEdit = onEdit
        val appearanceChanged = dark != context.nativeThemeIsDark()
        if (hasBound && !appearanceChanged && this.dropdownOwner === dropdownOwner &&
            this.avatar == avatar && this.color == color
        ) return

        selector.children.filterIsInstance<MaterialActionButton>().forEach { it.cancelInput() }
        retireDropdown()
        this.dropdownOwner = dropdownOwner
        hasBound = true
        this.avatar = avatar
        this.color = color
        bindAppearance()
    }

    private fun bindAppearance() {
        dark = context.nativeThemeIsDark()
        val palette = context.nativeSemanticPalette(dark)
        selectorWidth = null
        dropdownOwner?.bindTheme()
        dropdown?.let {
            it.bind(dropdownContent())
            it.enabled = avatar != null
        }
        colorSwatch.setColor(color)
        colorSwatch.setStroke(dp(1), palette.outline)
        colorAction.bindGlyph(colorSwatch, 24f)
        colorAction.bindInk(color)
        colorAction.bindAction(avatar != null) { onEdit(AvatarEditorTarget.COLOR) }
        editAction.bindInk(palette.onSurface)
        editAction.bindAction(avatar != null) { onEdit(AvatarEditorTarget.CURRENT) }
        avatar?.let {
            preview.bind(
                it, color, AvatarSize.LARGE,
                colors = AvatarColors(
                    monogramSurface = palette.surface,
                    iconTint = accountAvatarIconTint(color, palette.surface, palette.onSurface),
                ),
            )
        }
        selector.bind(types.map { (target, label) -> target.name to context.getString(label) },
            selectedMode.name, avatar != null) { id ->
            val target = AvatarEditorTarget.valueOf(id)
            if (target != selectedMode && selector.isShown && hasWindowFocus()) onEdit(target)
        }
        requestLayout()
    }

    private fun dropdownContent() = ReverbChoiceContent(
        context.getString(R.string.account_settings_avatar_type),
        selectedMode,
        types.keys.toList(),
    ) { context.getString(types.getValue(it)) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val rowWidth = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val fieldOwner = dropdownOwner
        needsDropdown = fieldOwner != null && widthMode != MeasureSpec.UNSPECIFIED && rowWidth < preferredWidth()
        val field = dropdown
        if (pendingResize == null) {
            if (!needsDropdown && field != null && fieldOwner?.isExpanded == true) {
                deferResize(fieldOwner, field)
            } else {
                updatePresentation(inLayout = true)
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun deferResize(fieldOwner: ReverbDropdownOwner, field: ReverbChoiceField<AvatarEditorTarget>) {
        // Closing the field can remove a sibling from the ancestor currently measuring this row.
        val priorFocus = field.beforeOpenFocus
        val transition = Runnable {
            pendingResize = null
            if (isAttachedToWindow && dropdownOwner === fieldOwner && dropdown === field) {
                updatePresentation(inLayout = false, replaceField = true)
                val restore = if (priorFocus === field.trigger) {
                    selector.children.firstOrNull { it.isSelected }
                } else priorFocus
                if (restore != null && restore.isShown && restore.isAttachedToWindow && !restore.hasFocus()) {
                    restore.requestFocusFromTouch()
                }
                requestLayout()
            }
        }
        pendingResize = transition
        field.suspendInput()
        post(transition)
    }

    private fun updatePresentation(inLayout: Boolean, replaceField: Boolean = false) {
        val hadFocus = selector.hasFocus() || dropdown?.view?.hasFocus() == true
        val focusReturnedToField = (replaceField || !needsDropdown) && retireDropdown(inLayout)
        if (needsDropdown) {
            if (selector.visibility != GONE) {
                selector.children.filterIsInstance<MaterialActionButton>().forEach { it.cancelInput() }
                selector.visibility = GONE
            }
            if (dropdown == null) {
                val fieldOwner = checkNotNull(dropdownOwner)
                val field = fieldOwner.field(context, dropdownContent()) { target ->
                    if (pendingResize == null && dropdownOwner === fieldOwner && dropdown?.view?.isShown == true &&
                        isAttachedToWindow && hasWindowFocus() && avatar != null && target != selectedMode
                    ) onEdit(target)
                }
                dropdown = field
                field.enabled = avatar != null
                field.view.filterTouchesWhenObscured = true
                val params = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
                if (inLayout) addViewInLayout(field.view, -1, params, true) else addView(field.view, params)
            }
        } else {
            selector.visibility = VISIBLE
        }
        if ((hadFocus || focusReturnedToField) && isShown && hasWindowFocus()) {
            // Removing the previous target can give another action in this header default focus.
            val destination = if (needsDropdown) dropdown?.trigger else selector.children.firstOrNull { it.isSelected }
            if (destination != null && !destination.hasFocus()) destination.requestFocus(View.FOCUS_FORWARD)
        }
    }

    private fun preferredWidth(): Int {
        selectorWidth?.let { return it }
        // Measure the actual equal-width cells with their localized labels and native typography.
        val unlimited = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val widest = selector.children.maxOfOrNull { button ->
            button.measure(unlimited, unlimited)
            button.measuredWidth
        }
        return (maxOf(dp(72), widest ?: 0) * selector.childCount).also { selectorWidth = it }
    }

    private fun retireDropdown(inLayout: Boolean = false): Boolean {
        pendingResize?.let { removeCallbacks(it) }
        pendingResize = null
        val field = dropdown ?: return false
        dropdown = null
        val trigger = field.trigger
        var returnFocus = trigger.hasFocus()
        // The modal restores the previous focus before closing its trigger. A sibling keeps its own focus.
        val previousListener = trigger.onFocusChangeListener
        trigger.onFocusChangeListener = OnFocusChangeListener { view, focused ->
            if (view.isEnabled && view.isFocusable) returnFocus = focused
            previousListener?.onFocusChange(view, focused)
        }
        try {
            field.close()
        } finally {
            trigger.onFocusChangeListener = previousListener
            if (inLayout) removeViewInLayout(field.view) else removeView(field.view)
        }
        return returnFocus
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestLayout()
        val next = findViewTreeLifecycleOwner()
        if (owner !== next) {
            owner?.lifecycle?.removeObserver(this)
            owner = next
            next?.lifecycle?.addObserver(this)
        }
    }

    override fun onDetachedFromWindow() {
        retireDropdown()
        super.onDetachedFromWindow()
    }

    override fun onResume(owner: LifecycleOwner) {
        if (dark != context.nativeThemeIsDark()) bindAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindAppearance()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        owner.lifecycle.removeObserver(this)
        this.owner = null
        onEdit = { false }
        retireDropdown()
        dropdownOwner = null
        selector.close()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
}

/** Retains provider choices and preference drafts for the lifetime of the Fragment's dialog. */
class AccountCryptoPrompt(private val activity: Activity, private val title: String, private val onDismiss: Runnable) : AutoCloseable {
    private val light = AppCompatR.attr.isLightTheme
    private val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val choices = mutableListOf<SettingsActionRow>()
    private val toggles = mutableListOf<SettingsToggleRow>()
    private val bindColors = mutableListOf<() -> Unit>()
    private data class Action(val label: String, val run: Runnable)
    private var primary: Action? = null
    private var secondary: Action? = null
    private var window: PortableDialogWindow? = null
    private val lifecycle = (activity as LifecycleOwner).lifecycle
    private val observer = LifecycleEventObserver { _, event ->
        window?.setOwnerResumed(event.targetState.isAtLeast(Lifecycle.State.RESUMED))
    }
    private var closed = false
    val dialog: Dialog get() = checkNotNull(window).dialog
    private fun dark() = NativeSurfaceMaterial.isDark(activity, light)
    private fun acceptsInput() = !closed && window?.acceptsContentAction() == true

    fun addMessage(text: CharSequence, links: Boolean) {
        check(window == null && !closed)
        val message = NativeSettingsLabel(activity, NativeSettingsLabel.Role.ACTION_TITLE, light).apply {
            setLabel(text)
            if (links) movementMethod = LinkMovementMethod.getInstance()
            val density = resources.displayMetrics.density
            val horizontal = (16 * density).roundToInt()
            val vertical = (8 * density).roundToInt()
            setPaddingRelative(horizontal, vertical, horizontal, vertical)
        }
        if (links) bindColors += {
            message.setLinkTextColor(NativeSurfaceMaterial.color(activity, dark(), NativeSurfaceMaterial.FILLED_FILL))
        }
        body.addView(message, -1, -2)
    }

    fun addChoice(label: String, icon: Drawable?, selected: Boolean, onSelected: Runnable) {
        check(window == null && !closed)
        val row = SettingsActionRow(activity, light).apply {
            bind(label, null, icon) { if (acceptsInput()) onSelected.run() }
            isSelected = selected
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = RadioButton::class.java.name
                    info.isCheckable = true
                    info.isChecked = selected
                }
            }
        }
        choices += row
        body.addView(row, -1, -2)
    }

    fun addToggle(label: String, checked: Boolean, onChanged: Consumer<Boolean>) {
        check(window == null && !closed)
        var current = checked
        val caption = NativeSettingsLabel(activity, NativeSettingsLabel.Role.ACTION_TITLE, light).apply { setLabel(label) }
        lateinit var row: SettingsToggleRow
        row = SettingsToggleRow(activity, caption, null, SettingsSwitchMark(activity, checked, darkTheme = dark())) { value ->
            if (acceptsInput()) {
                current = value
                row.bindToggle(value, true, dark())
                onChanged.accept(value)
            }
        }
        toggles += row
        bindColors += { row.bindToggle(current, true, dark()) }
        body.addView(row, -1, -2)
    }

    fun addAction(label: String, primary: Boolean, action: Runnable) {
        check(window == null && !closed)
        val entry = Action(label, action)
        if (primary) this.primary = entry else secondary = entry
    }

    fun build(): Dialog {
        check(window == null && !closed)
        choices.forEachIndexed { index, row -> row.setEdges(index == 0, index == choices.lastIndex) }
        fun bind() {
            body.background = settingsGroupBackground(activity, light)
            body.clipToOutline = true
            bindColors.forEach { it() }
        }
        bind()
        val slots = if (primary == null && secondary == null) SheetContentSlots(body, onEnvironmentChanged = ::bind)
            else SheetContentSlots.withWindowActions(body, ::bind)
        window = PortableDialogWindow(activity, activity.window, title, "", secondary?.label.orEmpty(), primary?.label, light,
            takeover = (activity as? ReverbSheetWindowOwner)?.sheetWindowListener,
            contentSlots = slots,
        ) { decision ->
            if (!closed) when (decision) {
                SheetDecision.PRIMARY -> primary?.run?.run()
                SheetDecision.SECONDARY -> secondary?.run?.run()
                SheetDecision.CANCEL -> onDismiss.run()
            }
        }
        lifecycle.addObserver(observer)
        window?.setOwnerResumed(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        return dialog
    }

    override fun close() {
        if (closed) return
        closed = true
        lifecycle.removeObserver(observer)
        toggles.forEach(SettingsToggleRow::close)
        window?.close()
    }
}

class AccountNamePreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : EditTextPreference(context, attrs) {
    init {
        layoutResource = R.layout.preference_reverb
        setOnPreferenceChangeListener { _, value ->
            value is String && validationError(value) == null
        }
    }

    internal fun configureEditor(editor: EditText) {
        editor.setSingleLine(true)
        editor.filters += InputFilter.LengthFilter(MAX_NAME_LENGTH)
    }

    internal fun validationError(value: CharSequence): String? =
        if (value.isBlank() || value.length > MAX_NAME_LENGTH) {
            context.getString(R.string.account_settings_account_name_error, MAX_NAME_LENGTH)
        } else {
            null
        }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this, forceAction = true)
    }

    private companion object {
        const val MAX_NAME_LENGTH = 254
    }
}

/** Keeps provider-owned key selection/results while replacing only the app-owned preference row. */
class AccountOpenPgpKeyPreference(context: Context, attrs: AttributeSet?) : OpenPgpKeyPreference(context, attrs) {
    init { layoutResource = R.layout.preference_reverb }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        bindNative(holder, this, forceAction = true)
    }
}

class AccountSettingsDataStoreFactory(
    private val accountManager: LegacyAccountManager,
    private val jobManager: Lazy<LegacyMailJobManager>,
    private val executorService: ExecutorService,
    private val notificationChannelManager: NotificationChannelManager,
    private val notificationController: NotificationController,
    private val messagingController: MessagingController,
    private val logger: Logger,
) {
    fun create(account: LegacyAccount, saveImmediately: Boolean = false): AccountSettingsDataStore {
        return AccountSettingsDataStore(
            accountManager,
            executorService,
            account,
            jobManager,
            notificationChannelManager,
            notificationController,
            messagingController,
            logger,
            saveImmediately,
        )
    }
}
