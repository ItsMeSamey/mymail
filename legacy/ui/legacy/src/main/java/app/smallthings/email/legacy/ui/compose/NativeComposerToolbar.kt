package app.smallthings.email.legacy.ui.compose

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.widget.Toolbar
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.view.MenuItemCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons
import app.smallthings.email.core.ui.theme.api.ReverbUiEnvironment
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.ui.R
import smallthingz.ui.components.NativeCenteredTopBarLayout
import smallthingz.ui.components.NativeTopBarAction
import smallthingz.ui.components.NativeToolbarActionTone
import smallthingz.ui.components.NativeToolbarBackground
import smallthingz.ui.controls.textSurfaceForeground
import smallthingz.ui.controls.textSurfaceRange
import smallthingz.ui.graphics.NoiseDrawable
import smallthingz.ui.text.NativeTypographyRole
import smallthingz.ui.text.style.TextOverflow
import smallthingz.ui.text.view.ParagraphView
import java.util.function.LongSupplier
import kotlin.math.roundToInt

/**
 * Native presentation of the existing AppCompat Toolbar/Menu model.
 * AppCompat still owns navigation, title and menu dispatch; no composer action is synthesized.
 */
class NativeComposerToolbar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Toolbar(context, attrs), AutoCloseable {
    private var nativeContent: NativeCenteredTopBarLayout? = null
    private var navigationListener: OnClickListener? = null
    private var currentMenu: Menu? = null
    private var popup: NativeComposerMenu? = null
    private var lifecycle: Lifecycle? = null
    private var closed = false
    private var ui = context.reverbUiEnvironment()
    private val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP) cancelPendingNativeInput()
        if (event == Lifecycle.Event.ON_DESTROY) close()
    }
    private val titleLabel = label(ui.appearance.toolbars.centeredTitleRole)
    private val subtitleLabel = label(NativeTypographyRole.BODY_SMALL)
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
    private val backdrop = NativeToolbarBackground(
        this, ui.appearance.toolbars, ui.appearance.toolbars.backgroundColor(ui.colors),
    ) {
        titleLabel.invalidate()
        subtitleLabel.invalidate()
    }

    init {
        setContentInsetsAbsolute(0, 0)
        setContentInsetsRelative(0, 0)
        setTitleMargin(0, 0, 0, 0)
        val content = NarrowComposerTopBarLayout(
            context, back, heading, actions,
            environment = { ui },
            hasHeading = { !title.isNullOrEmpty() || !subtitle.isNullOrEmpty() },
        )
        nativeContent = content
        // findViewById(add_attachment) must select the visible native action, not the hidden
        // ActionMenuView's duplicate item ID retained for AppCompat's model bridge.
        super.addView(content, 0, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        hideFrameworkRenderers()
        titleLabel.paintedTextSurface = LongSupplier { (background as? NoiseDrawable)?.paintedTextSurface ?: 0L }
        subtitleLabel.paintedTextSurface = titleLabel.paintedTextSurface
        rebindEnvironment()
    }

    /** Called after every authoritative Activity onCreate/onPrepareOptionsMenu pass. */
    fun bindMenu(menu: Menu) {
        if (closed) return
        if (currentMenu !== menu) {
            popup?.close()
            popup = null
        }
        currentMenu = menu
        bindActions()
        popup?.rebind()
        hideFrameworkRenderers()
        requestLayout()
    }

    private fun label(role: NativeTypographyRole) = ParagraphView(
        context, ui.appearance.typography[role], ui.textDensity, ui.fontResolver, ui.colors.ink,
    ).apply { setTextLayout(softWrap = true, maxLines = 2, overflow = TextOverflow.Ellipsis) }

    private fun action() = NativeTopBarAction(
        context, ui.textDensity.density, { this@NativeComposerToolbar }, "",
        selectionWrapper = true, sharedSurface = true, rolePresent = true, initialTint = ui.colors.ink,
        foreground = { _, tint ->
            textSurfaceForeground(textSurfaceRange(ui.appearance.toolbars.backgroundColor(ui.colors)), tint)
        },
        actionStyle = ui.appearance.toolbars.action,
    )

    private fun admitted(): Boolean = !closed && isAttachedToWindow && isShown &&
        windowVisibility == View.VISIBLE && hasWindowFocus() &&
        (lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false)

    private fun bindActions() {
        if (nativeContent == null || closed) return
        val style = ui.appearance.toolbars
        val tint = style.actionTint(ui.colors, NativeToolbarActionTone.NEUTRAL)
        listOf(back, attach, send, overflow).forEach { it.bindStyle(style.action) }
        back.visibility = if (navigationIcon == null) View.GONE else View.VISIBLE
        navigationIcon?.let { drawable ->
            val glyph = drawable.constantState?.newDrawable()?.mutate() ?: drawable.mutate()
            glyph.setTint(tint)
            back.setGlyph(glyph, tint)
        }
        val backDescription = navigationContentDescription?.toString().orEmpty()
        back.setDescription(backDescription)
        TooltipCompat.setTooltipText(back.accessibilityAction, backDescription)
        back.bindAction(ui.textDensity.density, navigationIcon != null && navigationListener != null,
            tint, tint) { if (admitted() && navigationIcon != null) navigationListener?.onClick(back) }

        fun bindItem(id: Int, action: NativeTopBarAction) {
            val item = currentMenu?.findItem(id)
            val visible = item?.isVisible == true
            action.visibility = if (visible) View.VISIBLE else View.GONE
            val description = item?.let { MenuItemCompat.getContentDescription(it)?.toString() }
                ?: item?.title?.toString().orEmpty()
            action.setDescription(description)
            TooltipCompat.setTooltipText(action.accessibilityAction, description)
            item?.icon?.let { drawable ->
                val glyph = drawable.constantState?.newDrawable()?.mutate() ?: drawable.mutate()
                glyph.setTint(tint)
                action.setGlyph(glyph, tint)
            }
            action.accessibilityAction.isSelected = item?.isChecked == true
            action.bindAction(ui.textDensity.density, visible && item?.isEnabled == true, tint, tint) {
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
        overflow.setDescription(description)
        TooltipCompat.setTooltipText(overflow.accessibilityAction, description)
        ContextCompat.getDrawable(context, Icons.Outlined.MoreVert)?.mutate()?.let { glyph ->
            glyph.setTint(tint)
            overflow.setGlyph(glyph, tint)
        }
        overflow.bindAction(ui.textDensity.density, overflowVisible, tint, tint) { showOverflowMenu() }
    }

    private fun bindHeading() {
        if (nativeContent == null) return
        titleLabel.setText(title?.toString().orEmpty())
        subtitleLabel.setText(subtitle?.toString().orEmpty())
        subtitleLabel.visibility = if (subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    fun rebindEnvironment() {
        if (closed) return
        ui = context.reverbUiEnvironment()
        nativeContent?.bindStyle(ui.textDensity.density, ui.appearance.toolbars)
        backdrop.bind(ui.appearance.toolbars, ui.appearance.toolbars.backgroundColor(ui.colors))
        titleLabel.setTypography(ui.appearance.typography[ui.appearance.toolbars.centeredTitleRole], ui.textDensity, ui.fontResolver)
        subtitleLabel.setTypography(ui.appearance.typography[NativeTypographyRole.BODY_SMALL], ui.textDensity, ui.fontResolver)
        titleLabel.animateTextColor(ui.colors.ink)
        subtitleLabel.animateTextColor(ui.colors.muted)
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
        popup = NativeComposerMenu(overflow, checkNotNull(currentMenu), setOf(R.id.add_attachment, R.id.send))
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
        super.onDetachedFromWindow()
    }
    override fun close() {
        if (closed) return
        cancelPendingNativeInput()
        closed = true
        lifecycle?.removeObserver(observer)
        lifecycle = null
        navigationListener = null
        currentMenu = null
        listOf(back, attach, send, overflow).forEach {
            it.bindAction(ui.textDensity.density, false, ui.colors.ink, ui.colors.ink) {}
        }
    }
}

/** Keep the native toolbar slots and give the title its own line when the actions fill the window. */
private class NarrowComposerTopBarLayout(
    context: Context,
    navigation: View,
    private val heading: LinearLayout,
    actions: View,
    private val environment: () -> ReverbUiEnvironment,
    private val hasHeading: () -> Boolean,
) : NativeCenteredTopBarLayout(
    context, environment().textDensity.density, navigation, heading, actions, environment().appearance.toolbars,
) {
    private var wrapsHeading = false
    private var actionRowHeight = 0
    private var actionInset = 0
    private var headingInset = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val ui = environment()
        val style = ui.appearance.toolbars
        fun dp(value: Float) = (value * ui.textDensity.density).roundToInt()

        actionInset = dp(style.centeredPaddingDp)
        headingInset = dp(style.centeredTitleStartDp)
        val inlineWidth = (measuredWidth - navigationView.measuredWidth - actionView.measuredWidth - 4 * actionInset)
            .coerceAtLeast(0)
        val fullHeadingWidth = (measuredWidth - 2 * headingInset).coerceAtLeast(0)
        wrapsHeading = hasHeading() && (0 until heading.childCount).any { index ->
            val label = heading.getChildAt(index) as ParagraphView
            label.visibility != GONE &&
                (inlineWidth == 0 || label.currentParagraph?.didExceedMaxLines != false) &&
                label.maxIntrinsicTextWidth().coerceAtMost(fullHeadingWidth) > inlineWidth
        }
        if (!wrapsHeading) return

        actionRowHeight = maxOf(dp(style.centeredHeightDp), navigationView.measuredHeight, actionView.measuredHeight)
        titleView.measure(
            MeasureSpec.makeMeasureSpec(fullHeadingWidth, MeasureSpec.AT_MOST),
            getChildMeasureSpec(heightMeasureSpec, actionRowHeight + actionInset, LayoutParams.WRAP_CONTENT),
        )
        setMeasuredDimension(measuredWidth,
            resolveSize(actionRowHeight + titleView.measuredHeight + actionInset, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (!wrapsHeading) {
            super.onLayout(changed, left, top, right, bottom)
            return
        }
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        place(navigationView, actionInset, (actionRowHeight - navigationView.measuredHeight) / 2, rtl)
        place(actionView, actionInset, (actionRowHeight - actionView.measuredHeight) / 2, !rtl)
        place(titleView, headingInset, actionRowHeight, rtl)
    }

    private fun place(view: View, inset: Int, top: Int, alignRight: Boolean) {
        val left = if (alignRight) width - inset - view.measuredWidth else inset
        view.layout(left, top, left + view.measuredWidth, top + view.measuredHeight)
    }
}
