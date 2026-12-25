package app.smallthings.email.legacy.ui.compose

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.TextUtils
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.widget.Toolbar
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.view.MenuItemCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.ui.nativeui.mailTextMetrics
import app.smallthings.email.legacy.FontSizes
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.helper.toCrLf
import app.smallthings.email.legacy.helper.toLf
import app.smallthings.email.legacy.mailstore.AttachmentResolver
import app.smallthings.email.legacy.message.SimpleMessageFormat
import app.smallthings.email.legacy.message.html.DisplayHtmlFactory
import app.smallthings.email.legacy.ui.base.toolbar.MailToolbarBackdrop
import app.smallthings.email.legacy.ui.base.toolbar.NativeMailMenu
import app.smallthings.email.legacy.ui.compose.MailComposerForm.QuoteMode
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.WebViewConfigProvider
import kotlin.math.roundToInt
import org.smallthingz.ui.NativeRichTextView
import org.smallthingz.ui.ToolbarIconAction

/**
 * Native presentation of the existing AppCompat Toolbar/Menu model.
 * AppCompat still owns navigation, title and menu dispatch; no composer action is synthesized.
 */
class NativeComposerToolbar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Toolbar(context, attrs), AutoCloseable {
    private var nativeContent: ComposerTopBarLayout? = null
    private var navigationListener: OnClickListener? = null
    private var currentMenu: Menu? = null
    private val boundItems = mutableMapOf<Int, MenuItem?>()
    private var popup: NativeMailMenu? = null
    private var lifecycle: Lifecycle? = null
    private var closed = false
    private val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP) cancelPendingNativeInput()
        if (event == Lifecycle.Event.ON_DESTROY) close()
    }
    private val titleLabel = label(R.style.TextAppearance_Email_TitleLarge)
    private val subtitleLabel = label(R.style.TextAppearance_Email_BodySmall)
    private val heading = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(titleLabel)
        addView(subtitleLabel)
    }
    private val back = action()
    private val attach = action().apply { id = R.id.add_attachment }
    private val send = action().apply { id = R.id.send }
    private val overflow = action()
    private val actions = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(attach)
        addView(send)
        addView(overflow)
    }
    private val backdrop = MailToolbarBackdrop(this) { ink, muted ->
        titleLabel.setTextColor(ink)
        subtitleLabel.setTextColor(muted)
        listOf(back, attach, send, overflow).forEach { it.bindInk(ink) }
    }

    init {
        setContentInsetsAbsolute(0, 0)
        setContentInsetsRelative(0, 0)
        setTitleMargin(0, 0, 0, 0)
        val content = ComposerTopBarLayout(
            context, back, heading, actions,
            hasHeading = { !title.isNullOrEmpty() || !subtitle.isNullOrEmpty() },
        )
        nativeContent = content
        // findViewById(add_attachment) must select the visible native action, not the hidden
        // ActionMenuView's duplicate item ID retained for AppCompat's model bridge.
        super.addView(content, 0, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        hideFrameworkRenderers()
        rebindEnvironment()
    }

    /** Called after every authoritative Activity onCreate/onPrepareOptionsMenu pass. */
    fun bindMenu(menu: Menu) {
        if (closed) return
        if (currentMenu !== menu) {
            cancelActionInput()
            boundItems.clear()
            popup?.close()
            popup = null
        }
        currentMenu = menu
        bindActions()
        popup?.rebind()
        hideFrameworkRenderers()
        requestLayout()
    }

    private fun label(appearance: Int) = NativeRichTextView(context).apply {
        setTextAppearance(appearance)
        includeFontPadding = false
        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun bindMetrics(label: NativeRichTextView, appearance: Int) {
        val values = context.obtainStyledAttributes(appearance, intArrayOf(android.R.attr.textSize, android.R.attr.lineHeight))
        try {
            val size = TypedValue.complexToFloat(requireNotNull(values.peekValue(0)).data)
            val height = TypedValue.complexToFloat(requireNotNull(values.peekValue(1)).data)
            val metrics = mailTextMetrics(context, size, height)
            label.setTextSize(TypedValue.COMPLEX_UNIT_PX, metrics.fontSizePx)
            label.setLineHeight(metrics.lineHeightPx.roundToInt())
        } finally {
            values.recycle()
        }
    }

    private fun action() = ToolbarIconAction(context, null, "", androidx.appcompat.R.attr.isLightTheme)

    private fun admitted(): Boolean = !closed && isAttachedToWindow && isShown &&
        windowVisibility == View.VISIBLE && hasWindowFocus() &&
        (lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false)

    private fun bindActions() {
        if (nativeContent == null || closed) return
        back.visibility = if (navigationIcon == null) View.GONE else View.VISIBLE
        back.bindGlyph(navigationIcon)
        val backDescription = navigationContentDescription?.toString().orEmpty()
        back.contentDescription = backDescription
        TooltipCompat.setTooltipText(back, backDescription)
        back.bindAction(navigationIcon != null && navigationListener != null) { if (admitted() && navigationIcon != null) navigationListener?.onClick(back) }

        fun bindItem(id: Int, action: ToolbarIconAction) {
            val item = currentMenu?.findItem(id)
            if (boundItems.put(id, item) !== item) action.cancelInput()
            val visible = item?.isVisible == true
            action.visibility = if (visible) View.VISIBLE else View.GONE
            val description = item?.let { MenuItemCompat.getContentDescription(it)?.toString() }
                ?: item?.title?.toString().orEmpty()
            action.contentDescription = description
            TooltipCompat.setTooltipText(action, description)
            action.bindGlyph(item?.icon)
            action.isSelected = item?.isChecked == true
            action.bindAction(visible && item?.isEnabled == true) {
                val authoritative = currentMenu?.findItem(id)
                if (admitted() && authoritative === item && authoritative?.isVisible == true && authoritative.isEnabled) {
                    currentMenu?.performIdentifierAction(id, 0)
                }
            }
        }
        bindItem(R.id.add_attachment, attach)
        bindItem(R.id.send, send)
        val overflowVisible = currentMenu?.let { menu ->
            (0 until menu.size()).any { index ->
                val item = menu.getItem(index)
                item.isVisible && item.itemId != R.id.add_attachment && item.itemId != R.id.send
            }
        } == true
        overflow.visibility = if (overflowVisible) View.VISIBLE else View.GONE
        val description = context.getString(androidx.appcompat.R.string.abc_action_menu_overflow_description)
        overflow.contentDescription = description
        TooltipCompat.setTooltipText(overflow, description)
        overflow.bindGlyph(ContextCompat.getDrawable(context, R.drawable.ic_more_vert))
        overflow.bindAction(overflowVisible) { showOverflowMenu() }
    }

    private fun bindHeading() {
        if (nativeContent == null) return
        titleLabel.setText(title?.toString().orEmpty())
        subtitleLabel.setText(subtitle?.toString().orEmpty())
        subtitleLabel.visibility = if (subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    fun rebindEnvironment() {
        if (closed) return
        backdrop.bind()
        bindMetrics(titleLabel, R.style.TextAppearance_Email_TitleLarge)
        bindMetrics(subtitleLabel, R.style.TextAppearance_Email_BodySmall)
        bindHeading()
        bindActions()
        popup?.rebind()
    }

    override fun setTitle(title: CharSequence?) { super.setTitle(title); bindHeading() }
    override fun setSubtitle(subtitle: CharSequence?) { super.setSubtitle(subtitle); bindHeading() }
    override fun setNavigationIcon(icon: Drawable?) { super.setNavigationIcon(icon); bindActions() }
    override fun setNavigationContentDescription(description: CharSequence?) {
        super.setNavigationContentDescription(description)
        bindActions()
    }
    override fun setNavigationOnClickListener(listener: OnClickListener?) {
        if (nativeContent != null && navigationListener !== listener) back.cancelInput()
        navigationListener = listener
        super.setNavigationOnClickListener(listener)
        bindActions()
    }

    // AppCompat's ToolbarWidgetWrapper queries this inherited bridge. Answer from native
    // content, not the hidden ActionMenuView; there is no public replacement override.
    @SuppressLint("RestrictedApi")
    override fun canShowOverflowMenu(): Boolean = canShowNativeOverflow()

    private fun canShowNativeOverflow(): Boolean = !closed && visibility == View.VISIBLE &&
        currentMenu?.let { menu -> (0 until menu.size()).any { index ->
            menu.getItem(index).let { it.isVisible && it.itemId != R.id.add_attachment && it.itemId != R.id.send }
        } } == true

    override fun showOverflowMenu(): Boolean {
        if (!admitted() || !canShowNativeOverflow()) return false
        popup?.close()
        popup = NativeMailMenu(overflow, checkNotNull(currentMenu), setOf(R.id.add_attachment, R.id.send))
            .also { it.show() }
        return popup?.isShowing == true
    }
    override fun isOverflowMenuShowing(): Boolean = popup?.isShowing == true
    // AppCompat defines this as queued OR already showing. Native opening is synchronous,
    // so only the actual popup state applies; never consult the hidden framework presenter.
    @SuppressLint("RestrictedApi")
    override fun isOverflowMenuShowPending(): Boolean = isOverflowMenuShowing()
    override fun hideOverflowMenu(): Boolean {
        val showing = isOverflowMenuShowing()
        popup?.close()
        popup = null
        return showing
    }
    override fun dismissPopupMenus() {
        hideOverflowMenu()
        super.dismissPopupMenus()
    }

    private fun cancelActionInput() {
        if (nativeContent == null) return
        listOf(back, attach, send, overflow).forEach { it.cancelInput() }
    }

    fun cancelPendingNativeInput() {
        cancelActionInput()
        hideOverflowMenu()
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        if (child !== nativeContent) child.visibility = View.GONE
    }

    private fun hideFrameworkRenderers() {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child !== nativeContent) child.visibility = View.GONE
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val content = nativeContent
        if (content == null) { super.onMeasure(widthMeasureSpec, heightMeasureSpec); return }
        hideFrameworkRenderers()
        val width = MeasureSpec.getSize(widthMeasureSpec)
        content.measure(MeasureSpec.makeMeasureSpec((width - paddingLeft - paddingRight).coerceAtLeast(0), MeasureSpec.EXACTLY),
            getChildMeasureSpec(heightMeasureSpec, paddingTop + paddingBottom, ViewGroup.LayoutParams.WRAP_CONTENT))
        setMeasuredDimension(resolveSize(width, widthMeasureSpec),
            resolveSize(content.measuredHeight + paddingTop + paddingBottom, heightMeasureSpec))
    }
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val content = nativeContent
        if (content == null) { super.onLayout(changed, left, top, right, bottom); return }
        content.layout(paddingLeft, paddingTop, width - paddingRight, paddingTop + content.measuredHeight)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        val owner = findViewTreeLifecycleOwner()?.lifecycle
        if (lifecycle !== owner) {
            lifecycle?.removeObserver(observer)
            lifecycle = owner
            owner?.addObserver(observer)
        }
        rebindEnvironment()
    }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != View.VISIBLE || !isShown) cancelActionInput()
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) cancelActionInput()
    }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) cancelActionInput()
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        cancelPendingNativeInput()
        rebindEnvironment()
    }
    override fun onDetachedFromWindow() {
        cancelPendingNativeInput()
        lifecycle?.removeObserver(observer)
        lifecycle = null
        backdrop.settle()
        super.onDetachedFromWindow()
    }
    override fun close() {
        if (closed) return
        cancelPendingNativeInput()
        closed = true
        lifecycle?.removeObserver(observer)
        lifecycle = null
        navigationListener = null
        boundItems.clear()
        currentMenu = null
        listOf(back, attach, send, overflow).forEach {
            it.bindAction(false) {}
        }
    }
}

/** Keep the native toolbar slots and give the title its own line when the actions fill the window. */
internal class ComposerTopBarLayout(
    context: Context,
    val navigationView: View,
    val titleView: LinearLayout,
    val actionView: View,
    private val hasHeading: () -> Boolean,
) : ViewGroup(context) {
    private var stacked = false
    private var rowHeight = 0
    private var edge = 0
    private var titleInset = 0

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(navigationView)
        addView(titleView)
        addView(actionView)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
        fun atMost(width: Int) = MeasureSpec.makeMeasureSpec(width.coerceAtLeast(0), MeasureSpec.AT_MOST)
        edge = dp(4)
        titleInset = dp(12)
        val childHeight = getChildMeasureSpec(heightMeasureSpec, 0, LayoutParams.WRAP_CONTENT)
        navigationView.measure(atMost(width - edge), childHeight)
        actionView.measure(atMost(width - edge), childHeight)
        val navWidth = if (navigationView.visibility == GONE) 0 else navigationView.measuredWidth
        val inline = (width - navWidth - actionView.measuredWidth - 4 * edge).coerceAtLeast(0)
        val full = (width - 2 * titleInset).coerceAtLeast(0)
        stacked = hasHeading() && (0 until titleView.childCount).any { index ->
            val label = titleView.getChildAt(index) as NativeRichTextView
            label.visibility != GONE && Layout.getDesiredWidth(label.text, label.paint).coerceAtMost(full.toFloat()) > inline
        }
        rowHeight = maxOf(dp(64), actionView.measuredHeight, navigationView.measuredHeight)
        val titleHeight = if (stacked) getChildMeasureSpec(heightMeasureSpec, rowHeight + edge, LayoutParams.WRAP_CONTENT) else childHeight
        titleView.measure(atMost(if (stacked) full else inline), titleHeight)
        val height = if (stacked) rowHeight + titleView.measuredHeight + edge else maxOf(rowHeight, titleView.measuredHeight)
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val lane = if (stacked) rowHeight else height
        place(navigationView, edge, (lane - navigationView.measuredHeight) / 2, rtl)
        place(actionView, edge, (lane - actionView.measuredHeight) / 2, !rtl)
        val start = if (navigationView.visibility == GONE) titleInset else maxOf(titleInset, navigationView.measuredWidth + 2 * edge)
        val room = (width - actionView.measuredWidth - 2 * edge - titleView.measuredWidth).coerceAtLeast(0)
        place(titleView, if (stacked) titleInset else start.coerceAtMost(room), if (stacked) rowHeight else (lane - titleView.measuredHeight) / 2, rtl)
    }

    private fun place(view: View, inset: Int, top: Int, alignRight: Boolean) {
        val left = if (alignRight) width - inset - view.measuredWidth else inset
        view.layout(left, top, left + view.measuredWidth, top + view.measuredHeight)
    }
}

class QuotedMessageMvpView(messageCompose: MessageCompose) {
    private val displayHtmlFactory = DI.get<DisplayHtmlFactory>()
    private val webViewConfigProvider = DI.get<WebViewConfigProvider>()
    private val reveal = messageCompose.requireViewById<View>(R.id.quoted_text_show)
    private val group = messageCompose.requireViewById<View>(R.id.quoted_text_bar)
    private val edit = messageCompose.requireViewById<View>(R.id.quoted_text_edit)
    private val delete = messageCompose.requireViewById<View>(R.id.quoted_text_delete)
    private val editor = messageCompose.requireViewById<EditText>(R.id.quoted_text)
    private val preview = messageCompose.requireViewById<NativeMessageBodyView>(R.id.quoted_html)
    private val messageContent = messageCompose.requireViewById<EditText>(R.id.message_content)

    init {
        editor.getInputExtras(true)?.putBoolean("allowEmoji", true)
        if (DI.get<GeneralSettingsManager>().getConfig().privacy.isIncognitoKeyboardEnabled) {
            editor.imeOptions = editor.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
    }

    fun setOnClickPresenter(presenter: QuotedMessagePresenter) {
        reveal.setOnClickListener { presenter.onClickShowQuotedText() }
        edit.setOnClickListener { presenter.onClickEditQuotedText() }
        delete.setOnClickListener { presenter.onClickDeleteQuotedText() }
    }

    fun addTextChangedListener(watcher: TextWatcher) {
        editor.addTextChangedListener(watcher)
    }

    fun showOrHideQuotedText(mode: QuoteMode, quotedTextFormat: SimpleMessageFormat?) {
        MailComposerForm.bindQuote(mode, quotedTextFormat == SimpleMessageFormat.HTML, reveal, group, editor, preview, edit)
    }

    fun setFontSizes(fontSizes: FontSizes, fontSize: Int) {
        fontSizes.setViewTextSize(editor, fontSize)
    }

    fun setQuotedHtml(quotedContent: String, attachmentResolver: AttachmentResolver?) {
        val appearance = webViewConfigProvider.current()
        preview.configure(appearance)
        val html = displayHtmlFactory.create(HtmlSettings(appearance.useDarkMode)).wrapMessageContent(quotedContent)
        preview.displayQuote(html, attachmentResolver)
    }

    val quotedText: String get() = editor.text.toCrLf().orEmpty()

    fun setQuotedText(quotedText: String?) {
        editor.setText(quotedText.toLf())
    }

    fun setMessageContentCharacters(text: String?) {
        messageContent.setText(text.toLf())
    }

    fun setMessageContentCursorPosition(position: Int) {
        messageContent.setSelection(position)
    }
}
