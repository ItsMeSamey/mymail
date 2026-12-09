package app.smallthings.email.legacy.ui.messagelist

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.widget.ImageView
import androidx.core.graphics.withTranslation
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import app.smallthings.email.compat.ui.utils.itemtouchhelper.ItemTouchHelper
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.messagelist.item.NativeMessageViewHolder
import app.smallthings.email.core.ui.theme.api.NativeColorRoles
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.common.action.SwipeActions
import app.smallthings.email.feature.account.AccountId
import java.util.WeakHashMap

@SuppressLint("InflateParams")
@Suppress("LongParameterList")
class MessageListSwipeCallback(
    context: Context,
    scope: CoroutineScope,
    private val resourceProvider: SwipeResourceProvider,
    private val swipeActionSupportProvider: SwipeActionSupportProvider,
    private val swipeActions: StateFlow<Map<AccountId, SwipeActions>>,
    private val adapter: MessageListAdapter,
    private val listener: MessageListSwipeListener,
    accounts: List<LegacyAccount>,
) : ItemTouchHelper.Callback() {
    private val swipePadding = context.resources.getDimension(R.dimen.messageListSwipeIconPadding).toInt()
    private val swipeThreshold = context.resources.getDimension(R.dimen.messageListSwipeThreshold)

    private val swipeRightLayout: View
    private val swipeRightIcon: ImageView
    private val swipeRightText: NativeXmlTextView
    private val swipeLeftLayout: View
    private val swipeLeftIcon: ImageView
    private val swipeLeftText: NativeXmlTextView
    private val swipeRightConfig: MutableMap<AccountId, SwipeActionConfig> = mutableMapOf()
    private val swipeLeftConfig: MutableMap<AccountId, SwipeActionConfig> = mutableMapOf()

    private var maxSwipeRightDistance: Int = -1
    private var maxSwipeLeftDistance: Int = -1
    private var activeTarget: SwipeTarget? = null
    private data class SwipeTarget(
        val item: MessageListItem,
        val actions: SwipeActions,
        val groupingGeneration: Long,
        var restoreSelection: Boolean,
    )
    private val swipes = WeakHashMap<ViewHolder, SwipeTarget>()

    init {
        val layoutInflater = LayoutInflater.from(context)

        swipeRightLayout = layoutInflater.inflate(R.layout.swipe_right_action, null, false)
        swipeLeftLayout = layoutInflater.inflate(R.layout.swipe_left_action, null, false)

        swipeRightIcon = swipeRightLayout.findViewById(R.id.swipe_action_icon)
        swipeRightText = swipeRightLayout.findViewById(R.id.swipe_action_text)

        swipeLeftIcon = swipeLeftLayout.findViewById(R.id.swipe_action_icon)
        swipeLeftText = swipeLeftLayout.findViewById(R.id.swipe_action_text)

        swipeActions
            .onEach { swipeActions ->
                swipeLeftConfig.apply {
                    clear()
                    putAll(
                        swipeActions.setupSwipeActionConfig(
                            accounts = accounts,
                            resourceProvider = resourceProvider,
                            isLeft = true,
                        ),
                    )
                }
                swipeRightConfig.apply {
                    clear()
                    putAll(
                        swipeActions.setupSwipeActionConfig(
                            accounts = accounts,
                            resourceProvider = resourceProvider,
                            isLeft = false,
                        ),
                    )
                }
            }
            .launchIn(scope)
    }

    override fun isFlingEnabled(): Boolean {
        return false
    }

    private fun SwipeTarget.liveAction(direction: Int, now: MessageListItem = item) =
        actions.currentCommand(swipeActions.value[item.account.id], direction, item, now)

    override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: ViewHolder): Int {
        val item = viewHolder.messageListItem ?: return 0
        val (swipeLeftAction, swipeRightAction) = swipeActions.value[item.account.id] ?: return 0

        var swipeFlags = 0
        if (swipeActionSupportProvider.isActionSupported(item, swipeRightAction)) {
            swipeFlags = swipeFlags or ItemTouchHelper.RIGHT
        }
        if (swipeActionSupportProvider.isActionSupported(item, swipeLeftAction)) {
            swipeFlags = swipeFlags or ItemTouchHelper.LEFT
        }

        return makeMovementFlags(0, swipeFlags)
    }

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: ViewHolder,
        target: ViewHolder,
    ): Boolean {
        throw UnsupportedOperationException("not implemented")
    }

    override fun onSwipeStarted(viewHolder: ViewHolder, direction: Int) {
        val item = viewHolder.messageListItem ?: return
        val actions = swipeActions.value[item.account.id] ?: return
        val generation = adapter.groupingGeneration
        val previous = swipes[viewHolder]
        val action = actions.command(direction)
        if (action == SwipeAction.None || !swipeActionSupportProvider.isActionSupported(item, action) ||
            swipes[viewHolder] !== previous || adapter.groupingGeneration != generation || viewHolder.messageListItem !== item ||
            actions.currentCommand(swipeActions.value[item.account.id], direction, item, item) != action) return
        val target = SwipeTarget(item, actions, generation, adapter.isSelected(item))
        swipes[viewHolder] = target
        activeTarget = target
        viewHolder.markAsSwiped(true)
        listener.onSwipeStarted(item, action)
    }

    override fun onSwipeDirectionChanged(viewHolder: ViewHolder, direction: Int) {
        val item = currentSwipeItem(viewHolder) ?: return
        val target = swipes.getValue(viewHolder)
        val action = target.liveAction(direction, item) ?: return
        if (swipeActionSupportProvider.isActionSupported(item, action) && swipes[viewHolder] === target &&
            currentSwipeItem(viewHolder) === item && target.liveAction(direction, item) == action) {
            listener.onSwipeActionChanged(item, action, target.restoreSelection)
        }
    }

    override fun onSwiped(viewHolder: ViewHolder, direction: Int) {
        val target = swipes[viewHolder]
        val item = currentSwipeItem(viewHolder)
        val action = item?.let { target?.liveAction(direction, it) }
        if (target == null || item == null || action == null || !swipeActionSupportProvider.isActionSupported(item, action) ||
            swipes[viewHolder] !== target || currentSwipeItem(viewHolder) !== item || target.liveAction(direction, item) != action) {
            // A capability callback may finish this gesture or start another on the same holder.
            if (swipes[viewHolder] === target) listener.resetObsoleteSwipe(viewHolder)
            return
        }

        if (action.removesItem || action == SwipeAction.ToggleSelection) {
            target.restoreSelection = false
        }
        listener.onSwipeAction(item, action)
    }

    override fun onSwipeEnded(viewHolder: ViewHolder) {
        val item = currentSwipeItem(viewHolder)
        val target = swipes.remove(viewHolder) ?: return
        if (activeTarget === target) activeTarget = null
        listener.onSwipeEnded(item.takeIf { target.restoreSelection })
    }

    private fun currentSwipeItem(holder: ViewHolder): MessageListItem? {
        val target = swipes[holder] ?: return null
        if (target.groupingGeneration != adapter.groupingGeneration) return null
        return holder.messageListItem?.takeIf { it.sameActionIdentity(target.item, adapter.committedThreading == true) }
    }

    override fun clearView(recyclerView: RecyclerView, viewHolder: ViewHolder) {
        super.clearView(recyclerView, viewHolder)
        viewHolder.markAsSwiped(false)
        if (!viewHolder.itemView.isAttachedToWindow || currentSwipeItem(viewHolder) == null) onSwipeEnded(viewHolder)
    }

    override fun getSwipeThreshold(viewHolder: ViewHolder): Float {
        return swipeThreshold / viewHolder.itemView.width
    }

    override fun onChildDraw(
        canvas: Canvas,
        recyclerView: RecyclerView,
        viewHolder: ViewHolder,
        dX: Float,
        dY: Float,
        actionState: Int,
        isCurrentlyActive: Boolean,
        success: Boolean,
    ) {
        val view = viewHolder.itemView
        val viewWidth = view.width
        val viewHeight = view.height

        if (dX != 0F) {
            canvas.withTranslation(x = view.left.toFloat(), y = view.top.toFloat()) {
                val item = currentSwipeItem(viewHolder) ?: return@withTranslation
                val rightward = dX > 0
                val action = swipes[viewHolder]?.liveAction(if (rightward) ItemTouchHelper.RIGHT else ItemTouchHelper.LEFT, item)
                    ?: return@withTranslation
                val config = (if (rightward) swipeRightConfig else swipeLeftConfig)[item.account.id]
                    ?.takeIf { it.action == action } ?: return@withTranslation
                val width = viewWidth.toFloat()
                // The translated row can be transparent. Paint only the strip it exposes.
                val left = if (dX > 0f) 0f else (width + dX).coerceAtLeast(0f)
                val right = if (dX > 0f) dX.coerceAtMost(width) else width
                clipRect(left, 0f, right, viewHeight.toFloat())
                if (isCurrentlyActive || !success) {
                    drawLayout(dX, viewWidth, viewHeight, item, config)
                } else {
                    drawColor(config.backgroundColor)
                }
            }
        }

        super.onChildDraw(canvas, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive, success)
    }

    private fun Canvas.drawLayout(dX: Float, width: Int, height: Int, item: MessageListItem, swipeActionConfig: SwipeActionConfig) {
        val swipeRight = dX > 0
        val swipeThresholdReached = abs(dX) > swipeThreshold
        val swipeLayout = if (swipeRight) swipeRightLayout else swipeLeftLayout
        val swipeAction = swipeActionConfig.action
        val swipeIcon = if (swipeRight) swipeRightIcon else swipeLeftIcon
        val swipeText = if (swipeRight) swipeRightText else swipeLeftText

        val foregroundColor = getForegroundColor(swipeActionConfig, swipeThresholdReached)
        val backgroundColor = getBackgroundColor(swipeActionConfig, swipeThresholdReached)

        swipeLayout.setBackgroundColor(backgroundColor)

        val icon = getIcon(swipeAction, item, swipeActionConfig)
        icon?.setTint(foregroundColor)
        swipeIcon.setImageDrawable(icon)
        swipeIcon.isVisible = icon != null

        val isSelected = adapter.isSelected(item)
        swipeText.text = getActionName(swipeAction, item, isSelected, swipeActionConfig)
        swipeText.setTextColor(foregroundColor)

        if (swipeLayout.isDirty) {
            val widthMeasureSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
            val heightMeasureSpec = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
            swipeLayout.measure(widthMeasureSpec, heightMeasureSpec)
            swipeLayout.layout(0, 0, width, height)

            if (swipeRight) {
                maxSwipeRightDistance = swipeText.right + swipePadding
            } else {
                maxSwipeLeftDistance = swipeLayout.width - swipeText.left + swipePadding
            }
        }

        swipeLayout.draw(this)
    }

    private fun getActionName(
        swipeAction: SwipeAction,
        item: MessageListItem,
        isSelected: Boolean,
        swipeActionConfig: SwipeActionConfig,
    ) = if (swipeAction.isToggled(item) || (swipeAction == SwipeAction.ToggleSelection && isSelected)) {
        swipeActionConfig.actionNameToggled ?: error("action has no toggled name")
    } else {
        swipeActionConfig.actionName
    }

    private fun getIcon(
        swipeAction: SwipeAction,
        item: MessageListItem,
        swipeActionConfig: SwipeActionConfig,
    ): Drawable? = if (swipeAction.isToggled(item)) {
        swipeActionConfig.iconToggled ?: error("action has no toggled icon")
    } else {
        swipeActionConfig.icon
    }

    private fun getForegroundColor(
        swipeActionConfig: SwipeActionConfig,
        swipeThresholdReached: Boolean,
    ) = if (swipeThresholdReached) {
        swipeActionConfig.backgroundColor
    } else {
        swipeActionConfig.foregroundColor
    }

    private fun getBackgroundColor(
        swipeActionConfig: SwipeActionConfig,
        swipeThresholdReached: Boolean,
    ) = if (swipeThresholdReached) {
        swipeActionConfig.foregroundColor
    } else {
        swipeActionConfig.backgroundColor
    }

    override fun getMaxSwipeDistance(recyclerView: RecyclerView, direction: Int): Int {
        return when (direction) {
            ItemTouchHelper.RIGHT -> if (maxSwipeRightDistance > 0) maxSwipeRightDistance else recyclerView.width
            ItemTouchHelper.LEFT -> if (maxSwipeLeftDistance > 0) maxSwipeLeftDistance else recyclerView.width
            else -> recyclerView.width
        }
    }

    override fun shouldAnimateOut(direction: Int): Boolean = activeTarget?.liveAction(direction)?.removesItem == true

    override fun getAnimationDuration(
        recyclerView: RecyclerView,
        animationType: Int,
        animateDx: Float,
        animateDy: Float,
    ): Long {
        val percentage = abs(animateDx) / recyclerView.width
        return (super.getAnimationDuration(recyclerView, animationType, animateDx, animateDy) * percentage).toLong()
    }

    private fun Map<AccountId, SwipeActions>.setupSwipeActionConfig(
        accounts: List<LegacyAccount>,
        resourceProvider: SwipeResourceProvider,
        isLeft: Boolean,
    ): Map<AccountId, SwipeActionConfig> {
        return accounts
            .mapNotNull { account ->
                this[account.id]
                    ?.let { (swipeActionLeft, swipeActionRight) ->
                        if (isLeft) swipeActionLeft else swipeActionRight
                    }
                    ?.takeIf { swipeAction -> swipeAction != SwipeAction.None }
                    ?.let { swipeAction -> account.id to swipeAction }
            }
            .associate { (id, swipeAction) ->
                id to SwipeActionConfig(
                    action = swipeAction,
                    colorRoles = resourceProvider.getActionColorRoles(swipeAction),
                    icon = resourceProvider.getActionIcon(swipeAction),
                    iconToggled = resourceProvider.getActionIconToggled(swipeAction),
                    actionName = resourceProvider.getActionName(swipeAction),
                    actionNameToggled = resourceProvider.getActionNameToggled(swipeAction),
                )
            }
    }

    private val ViewHolder.messageListItem: MessageListItem?
        get() = when (this) {
            is NativeMessageViewHolder -> actionableItem?.let(adapter::currentItem)
            else -> null
        }
}

fun interface SwipeActionSupportProvider {
    fun isActionSupported(item: MessageListItem, action: SwipeAction): Boolean
}

interface MessageListSwipeListener {
    fun onSwipeStarted(item: MessageListItem, action: SwipeAction)
    fun onSwipeActionChanged(item: MessageListItem, action: SwipeAction, initiallySelected: Boolean)
    fun onSwipeAction(item: MessageListItem, action: SwipeAction)
    fun onSwipeEnded(restoreSelection: MessageListItem?)
    fun resetObsoleteSwipe(holder: ViewHolder)
}

private fun SwipeActions.command(direction: Int) = when (direction) {
    ItemTouchHelper.RIGHT -> rightAction
    ItemTouchHelper.LEFT -> leftAction
    else -> error("Unsupported direction: $direction")
}

private fun SwipeAction.isToggled(item: MessageListItem) = when (this) {
    SwipeAction.ToggleRead -> item.isRead
    SwipeAction.ToggleStar -> item.isStarred
    else -> false
}

// A deferred release must still mean the command shown for that direction, not
// its opposite after another window changed the flag on the same message.
internal fun SwipeActions.currentCommand(current: SwipeActions?, direction: Int, started: MessageListItem, now: MessageListItem): SwipeAction? =
    command(direction).takeIf { it != SwipeAction.None && it == current?.command(direction) && it.isToggled(started) == it.isToggled(now) }

private data class SwipeActionConfig(
    val action: SwipeAction,
    private val colorRoles: NativeColorRoles,
    val icon: Drawable?,
    val iconToggled: Drawable? = null,
    val actionName: String,
    val actionNameToggled: String? = null,
) {
    val foregroundColor = colorRoles.accent
    val backgroundColor = colorRoles.onAccent
}

private fun ViewHolder.markAsSwiped(value: Boolean) {
    itemView.setTag(R.id.message_list_swipe_tag, if (value) true else null)
}

val ViewHolder.wasSwiped
    get() = itemView.getTag(R.id.message_list_swipe_tag) == true
