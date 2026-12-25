package app.smallthings.email.legacy.activity

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.util.AttributeSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.SeekBar
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.AccountManageIdentitiesLauncher
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.ui.nativeui.NativeNotice
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.feature.mcp.api.McpAppNavigation
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.controller.UiDeleteRow
import app.smallthings.email.legacy.controller.UiMessageDeletion
import app.smallthings.email.legacy.ui.messageview.AttachmentLoadingController
import app.smallthings.email.legacy.ui.messageview.DefaultAttachmentLoadingController
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidApplication
import org.koin.dsl.module

val activityModule = module {
    single<McpAppNavigation> {
        LegacyMcpAppNavigation(
            application = androidApplication(),
            activities = get(),
            accounts = get(),
            stores = get(),
            controller = get(),
        )
    }
    single {
        MessageLoaderHelperFactory(
            messageViewInfoExtractorFactory = get(),
            htmlSettingsProvider = get(),
            accountManager = get(),
            localStoreProvider = get(),
        )
    }
    factory<AttachmentLoadingController> {
        DefaultAttachmentLoadingController(messagingController = get())
    }
    single {
        AccountManageIdentitiesLauncher(ManageIdentities.Companion::start)
    }
}

internal class AdaptiveMailPanes @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    ViewGroup(context, attrs) {
    private val panes = MailAdaptivePanes()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var released = false
    var isSplit = false
        private set
    private var reportedSplit: Boolean? = null
    private val reportMode = Runnable {
        if (!released && reportedSplit != isSplit) {
            reportedSplit = isSplit
            onSplitChanged?.invoke(isSplit)
        }
    }
    var onSplitChanged: ((Boolean) -> Unit)? = null
    var folderRailEnabled = true
        set(value) {
            if (field == value) return
            if (!value && divider == MailAdaptivePanes.FOLDER_DIVIDER) finishDrag()
            field = value
            requestLayout()
        }
    var showCompactReader = false
        set(value) {
            if (value != field) {
                field = value
                requestLayout()
            }
        }
    private var divider = -1
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var downX = 0
    private var downY = 0
    private var dragging = false
    private val rtl get() = layoutDirection == LAYOUT_DIRECTION_RTL
    private fun dp(value: Int) = (resources.displayMetrics.density * value).roundToInt().coerceAtLeast(1)

    fun savedWidths(): FloatArray = panes.savedWidths()
    fun restoreWidths(saved: FloatArray?) {
        if (saved?.size == 2) {
            panes.restoreWidths(saved[0], saved[1])
            requestLayout()
        }
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        bindDivider(R.id.folder_rail_divider, MailAdaptivePanes.FOLDER_DIVIDER)
        bindDivider(R.id.message_list_divider, MailAdaptivePanes.FEED_DIVIDER)
        refreshDividerColors()
    }

    private fun part(view: View) = when (view.id) {
        R.id.adaptive_folder_rail -> MailAdaptivePanes.FOLDERS
        R.id.folder_rail_divider -> MailAdaptivePanes.FOLDER_DIVIDER
        R.id.message_list_container -> MailAdaptivePanes.FEED
        R.id.message_list_divider -> MailAdaptivePanes.FEED_DIVIDER
        R.id.message_view_container -> MailAdaptivePanes.READER
        else -> error("Unexpected child in adaptive Mail layout")
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        if (released) return
        val config = resources.configuration
        val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        val split = panes.layout(
            w, h, resources.displayMetrics.density, config.fontScale, rtl, showCompactReader, landscape, folderRailEnabled,
        )
        if (isSplit != split) finishDrag()
        isSplit = split
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val childWidth = panes.width(part(child))
            val visible = if (childWidth > 0) VISIBLE else GONE
            if (child.visibility != visible) child.visibility = visible
            if (childWidth > 0) {
                child.measure(MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (released) return
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val key = part(child)
            val x = panes.left(key)
            child.layout(x, 0, x + panes.width(key), b - t)
        }
        if (reportedSplit != isSplit) {
            removeCallbacks(reportMode)
            post(reportMode)
        }
    }

    fun refreshDividerColors() {
        val colors = context.nativeSemanticPalette()
        val tint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_pressed), intArrayOf()),
            intArrayOf(colors.primary, colors.primary, colors.onSurfaceVariant),
        )
        for (id in intArrayOf(R.id.folder_rail_divider, R.id.message_list_divider)) {
            val line = GradientDrawable().apply { setColor(colors.outlineVariant) }
            val handle = GradientDrawable().apply {
                color = tint
                cornerRadius = dp(2).toFloat()
            }
            findViewById<View>(id).background = LayerDrawable(arrayOf(line, handle)).apply {
                setLayerGravity(0, Gravity.CENTER_HORIZONTAL or Gravity.FILL_VERTICAL)
                setLayerWidth(0, dp(1))
                setLayerGravity(1, Gravity.CENTER)
                setLayerSize(1, dp(4), dp(32))
            }
        }
    }

    private fun bindDivider(id: Int, which: Int) = findViewById<View>(id).apply {
        isFocusable = true
        pointerIcon = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW)
        tooltipText = contentDescription
        setOnKeyListener { _, keyCode, event ->
            val direction = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> -1
                KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                else -> return@setOnKeyListener false
            }
            if (released || !isSplit) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_DOWN) nudge(which, direction * dp(16))
            true
        }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            private val pane = if (which == MailAdaptivePanes.FOLDER_DIVIDER) MailAdaptivePanes.FOLDERS else MailAdaptivePanes.FEED
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (released || !isSplit) return
                info.className = SeekBar::class.java.name
                info.isScrollable = true
                val fraction = panes.width(pane).toFloat() / this@AdaptiveMailPanes.width.coerceAtLeast(1)
                info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0f, 1f, fraction)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (released || !isSplit) return super.performAccessibilityAction(host, action, args)
                val delta = when (action) {
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> dp(16)
                    AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -dp(16)
                    android.R.id.accessibilityActionSetProgress -> {
                        if (args?.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) != true) return false
                        val fraction = args.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)
                        if (!fraction.isFinite()) return false
                        (fraction.coerceIn(0f, 1f) * this@AdaptiveMailPanes.width).roundToInt() - panes.width(pane)
                    }
                    else -> return super.performAccessibilityAction(host, action, args)
                }
                nudge(which, if (rtl) -delta else delta)
                return true
            }
        }
    }

    private fun nudge(which: Int, delta: Int) {
        panes.nudge(which, delta)
        requestLayout()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!isSplit || released) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                finishDrag()
                downX = event.x.roundToInt()
                downY = event.y.roundToInt()
                pointer = event.getPointerId(0)
                val touch = when (event.getToolType(0)) {
                    MotionEvent.TOOL_TYPE_MOUSE, MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_ERASER -> false
                    else -> true
                }
                divider = panes.hitDivider(downX, downY, touch)
                if (divider >= 0 && panes.hitDivider(downX, downY, false) == divider) startDrag()
            }
            MotionEvent.ACTION_MOVE -> maybeStartDrag(event)
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> if (!dragging) finishDrag()
        }
        return dragging
    }

    private fun maybeStartDrag(event: MotionEvent) {
        val index = event.findPointerIndex(pointer)
        if (dragging || divider < 0 || index < 0) return
        val dx = abs(event.getX(index) - downX)
        val dy = abs(event.getY(index) - downY)
        if (dy > slop && dy > dx) finishDrag()
        else if (dx > slop && dx >= dy) startDrag()
    }

    private fun startDrag() {
        panes.beginDrag(divider, downX)
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        dividerView()?.isPressed = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (released || divider < 0) return super.onTouchEvent(event)
        val index = event.findPointerIndex(pointer)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                maybeStartDrag(event)
                if (dragging && index >= 0) {
                    panes.dragTo(event.getX(index).roundToInt())
                    requestLayout()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging && index >= 0) {
                    panes.dragTo(event.getX(index).roundToInt())
                    requestLayout()
                }
                finishDrag()
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == pointer) finishDrag()
            MotionEvent.ACTION_CANCEL -> finishDrag()
        }
        return true
    }

    private fun dividerView(): View? = when (divider) {
        MailAdaptivePanes.FOLDER_DIVIDER -> findViewById(R.id.folder_rail_divider)
        MailAdaptivePanes.FEED_DIVIDER -> findViewById(R.id.message_list_divider)
        else -> null
    }

    private fun finishDrag() {
        if (dragging) {
            panes.endDrag()
            dividerView()?.isPressed = false
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        dragging = false
        pointer = MotionEvent.INVALID_POINTER_ID
        divider = -1
    }

    override fun onDetachedFromWindow() {
        finishDrag()
        removeCallbacks(reportMode)
        super.onDetachedFromWindow()
    }

    fun release() {
        if (released) return
        finishDrag()
        removeCallbacks(reportMode)
        released = true
    }

    companion object {
        fun usesSplit(context: Context): Boolean {
            val config = context.resources.configuration
            val density = context.resources.displayMetrics.density
            return MailAdaptivePanes.usesSplit(
                (config.screenWidthDp * density).roundToInt(), (config.screenHeightDp * density).roundToInt(),
                density, config.fontScale, config.orientation == Configuration.ORIENTATION_LANDSCAPE,
            )
        }
    }
}

internal class DeleteUndoNotice(private val anchor: View, private val model: DeleteUndoViewModel) :
    View.OnAttachStateChangeListener {
    private var current: NativeNotice? = null
    private var chooserVisible = false
    private val attachedSheets = mutableSetOf<View>()

    override fun onViewAttachedToWindow(view: View) {
        attachedSheets.add(view)
        abandonCoveredOutbox()
    }

    override fun onViewDetachedFromWindow(view: View) {
        attachedSheets.remove(view)
        if (attachedSheets.isEmpty()) showFailures()
    }

    private fun abandonCoveredOutbox(): Boolean {
        if ((!chooserVisible && attachedSheets.isEmpty()) || model.current?.holdsOutbox != true) return false
        detach()
        model.abandon()
        return true
    }

    fun setChooserVisible(visible: Boolean) {
        if (chooserVisible == visible) return
        chooserVisible = visible
        if (visible) detach()
        show()
        if (!visible) showFailures()
    }

    fun detach() {
        val notice = current
        current = null
        notice?.dismiss()
    }

    fun show() {
        val group = model.current ?: return
        if (abandonCoveredOutbox() || chooserVisible) return
        detach()
        val text = anchor.resources.getQuantityString(R.plurals.mail_delete_pending, group.count, group.count)
        val notice = NativeNotice.make(anchor, text, 5000)
        current = notice
        notice.setAction(R.string.mail_delete_undo) { if (model.current === group) model.undo() }
        notice.addCallback(object : NativeNotice.Callback() {
            override fun onDismissed(notice: NativeNotice, event: Int) {
                if (current !== notice) return
                current = null
                if (model.current === group) {
                    if (event == NativeNotice.Callback.DISMISS_EVENT_TIMEOUT || event == NativeNotice.Callback.DISMISS_EVENT_SWIPE) {
                        model.submit()
                    } else {
                        model.abandon()
                    }
                }
                showFailures()
            }
        })
        notice.show()
    }

    fun showFailures() {
        if (current != null || chooserVisible || attachedSheets.isNotEmpty()) return
        val failed = model.consumeFailures()
        if (failed == 0) return
        val text = anchor.resources.getQuantityString(R.plurals.mail_delete_unavailable, failed, failed)
        NativeNotice.make(anchor, text, NativeNotice.LENGTH_LONG).show()
    }
}

/** Only live window state. Process recreation cannot replay an uncommitted deletion. */
internal class DeleteUndoViewModel : ViewModel() {
    class Group(val entries: List<UiMessageDeletion>) {
        val count = entries.flatMap { it.rows }.toSet().size
        val holdsOutbox = entries.any { it.holdsOutbox }
    }

    var current: Group? = null
        private set

    fun add(ticket: UiMessageDeletion) {
        ticket.publish()
        current = Group(current?.entries.orEmpty() + ticket)
    }

    val failures = MutableLiveData(0)

    fun recordFailures(count: Int) {
        if (count > 0) failures.value = (failures.value ?: 0) + count
    }

    fun consumeFailures(): Int {
        if (current != null) return 0
        val count = failures.value ?: 0
        if (count != 0) failures.value = 0
        return count
    }

    fun undo() {
        val group = current ?: return
        current = null
        group.entries.forEach { ticket ->
            ticket.undo { failed -> if (failed > 0) viewModelScope.launch { recordFailures(failed) } }
        }
    }

    fun abandon() {
        val group = current ?: return
        current = null
        group.entries.forEach { it.abandon() }
    }

    fun submit() {
        val group = current ?: return
        current = null
        val submitted = mutableSetOf<UiDeleteRow>()
        group.entries.forEach { ticket ->
            val selected = ticket.rows.filterTo(mutableSetOf(), submitted::add)
            ticket.submit(selected) { failed -> if (failed > 0) viewModelScope.launch { recordFailures(failed) } }
        }
    }

    fun hostStopped(changingConfigurations: Boolean) {
        if (!changingConfigurations && current?.holdsOutbox == true) abandon()
    }

    override fun onCleared() = abandon()
}

data class MessageListActivityConfig(
    val appTheme: AppTheme,
    val isShowCorrespondentNames: Boolean,
    val isMessageListSenderAboveSubject: Boolean,
    val isShowContactName: Boolean,
    val isShowContactPicture: Boolean,
    val messageListPreviewLines: Int,
    val fontSizeMessageListSubject: Int,
    val fontSizeMessageListSender: Int,
    val fontSizeMessageListDate: Int,
    val fontSizeMessageListPreview: Int,
    val fontSizeMessageViewSender: Int,
    val fontSizeMessageViewRecipients: Int,
    val fontSizeMessageViewSubject: Int,
    val fontSizeMessageViewDate: Int,
    val fontSizeMessageViewContentAsPercent: Int,
    val swipeRightAction: SwipeAction,
    val swipeLeftAction: SwipeAction,
    val generalSettingsManager: GeneralSettingsManager,
) {

    companion object {
        fun create(
            generalSettingsManager: GeneralSettingsManager,
        ): MessageListActivityConfig {
            val settings = generalSettingsManager.getConfig()
            val interactionSettings = generalSettingsManager.getConfig().interaction
            val messageListPreferences = settings.display.visualSettings.messageListSettings
            return MessageListActivityConfig(
                appTheme = settings.display.coreSettings.appTheme,
                isShowCorrespondentNames = messageListPreferences.isShowCorrespondentNames,
                isMessageListSenderAboveSubject = settings.display.inboxSettings.isMessageListSenderAboveSubject,
                isShowContactName = messageListPreferences.isShowContactName,
                isShowContactPicture = messageListPreferences.isShowContactPicture,
                messageListPreviewLines = messageListPreferences.previewLines,
                fontSizeMessageListSubject = LegacyMail.fontSizes.messageListSubject,
                fontSizeMessageListSender = LegacyMail.fontSizes.messageListSender,
                fontSizeMessageListDate = LegacyMail.fontSizes.messageListDate,
                fontSizeMessageListPreview = LegacyMail.fontSizes.messageListPreview,
                fontSizeMessageViewSender = LegacyMail.fontSizes.messageViewSender,
                fontSizeMessageViewRecipients = LegacyMail.fontSizes.messageViewRecipients,
                fontSizeMessageViewSubject = LegacyMail.fontSizes.messageViewSubject,
                fontSizeMessageViewDate = LegacyMail.fontSizes.messageViewDate,
                fontSizeMessageViewContentAsPercent = LegacyMail.fontSizes.messageViewContentAsPercent,
                swipeRightAction = interactionSettings.swipeActions.rightAction,
                swipeLeftAction = interactionSettings.swipeActions.leftAction,
                generalSettingsManager = generalSettingsManager,
            )
        }
    }
}
