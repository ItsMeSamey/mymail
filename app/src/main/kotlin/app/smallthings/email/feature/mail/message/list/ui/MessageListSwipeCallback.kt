package app.smallthings.email.legacy.ui.messagelist

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.widget.ImageView
import androidx.core.graphics.withTranslation
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import androidx.recyclerview.widget.ItemTouchHelper
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.messagelist.item.NativeMessageViewHolder
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.common.action.SwipeActions
import app.smallthings.email.core.common.action.SwipePolicy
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

    // A drawable belongs to one ImageView, so share across accounts but never
    // between directions. Rebind on a new projection, not on every pixel moved.
    private class Strip(val view: View) {
        val icon: ImageView = view.findViewById(R.id.swipe_action_icon)
        val text: NativeXmlTextView = view.findViewById(R.id.swipe_action_text)
        val configs = arrayOfNulls<SwipeActionConfig>(SwipeAction.entries.size)
        var drawn: SwipeActionConfig? = null
        var drawKey = -1
        var distance = -1

        fun prepare(action: SwipeAction, provider: SwipeResourceProvider) {
            if (action != SwipeAction.None && configs[action.ordinal] == null) {
                configs[action.ordinal] = provider.resolve(action)
            }
        }
    }

    private val leftStrip: Strip
    private val rightStrip: Strip
    private val visibleAccounts = accounts.mapTo(mutableSetOf()) { it.id }
    private data class SwipeTarget(
        val item: MessageListItem,
        val actions: SwipeActions,
        val groupingGeneration: Long,
        var restoreSelection: Boolean,
    )
    private val swipes = WeakHashMap<ViewHolder, SwipeTarget>()

    init {
        val layoutInflater = LayoutInflater.from(context)
        rightStrip = Strip(layoutInflater.inflate(R.layout.swipe_right_action, null, false))
        leftStrip = Strip(layoutInflater.inflate(R.layout.swipe_left_action, null, false))
        swipeActions.onEach { actions ->
            leftStrip.configs.fill(null)
            rightStrip.configs.fill(null)
            for (id in visibleAccounts) {
                val pair = actions[id] ?: continue
                leftStrip.prepare(pair.leftAction, resourceProvider)
                rightStrip.prepare(pair.rightAction, resourceProvider)
            }
        }.launchIn(scope)
    }

    internal fun owns(holder: ViewHolder, token: Any) = swipes[holder] === token
    internal fun live(holder: ViewHolder, token: Any) = owns(holder, token) && currentSwipeItem(holder) != null
    internal fun hasTarget(holder: ViewHolder) = swipes.containsKey(holder)
    internal fun canResume(holder: ViewHolder, direction: Int) =
        currentSwipeItem(holder)?.let { swipes[holder]?.liveAction(direction, it) } != null

    private fun SwipeTarget.livePlan(direction: Int, now: MessageListItem = item, selected: Boolean = false, dx: Float = 0f) =
        actions.plan(swipeActions.value[item.account.id], direction, item, now, selected, dx, swipeThreshold)

    private fun SwipeTarget.liveAction(direction: Int, now: MessageListItem) = livePlan(direction, now).action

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

    internal fun onSwipeStarted(viewHolder: ViewHolder, direction: Int): Any? {
        val item = viewHolder.messageListItem ?: return null
        val actions = swipeActions.value[item.account.id] ?: return null
        val generation = adapter.groupingGeneration
        val previous = swipes[viewHolder]
        val action = actions.command(direction)
        if (action == SwipeAction.None || !swipeActionSupportProvider.isActionSupported(item, action) ||
            swipes[viewHolder] !== previous || adapter.groupingGeneration != generation || viewHolder.messageListItem !== item ||
            actions.currentCommand(swipeActions.value[item.account.id], direction, item, item) != action) return null
        val target = SwipeTarget(item, actions, generation, adapter.isSelected(item))
        swipes[viewHolder] = target
        viewHolder.markAsSwiped(true)
        listener.onSwipeStarted(item, action)
        return target.takeIf { owns(viewHolder, it) }
    }

    fun onSwipeDirectionChanged(viewHolder: ViewHolder, direction: Int) {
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
        val plan = item?.let { target?.livePlan(direction, it) }
        val action = plan?.action
        if (target == null || item == null || plan == null || action == null || !swipeActionSupportProvider.isActionSupported(item, action) ||
            swipes[viewHolder] !== target || currentSwipeItem(viewHolder) !== item || target.liveAction(direction, item) != action) {
            // A capability callback may finish this gesture or start another on the same holder.
            if (swipes[viewHolder] === target) listener.resetObsoleteSwipe(viewHolder)
            return
        }

        if (plan.consumeSelection) {
            target.restoreSelection = false
        }
        listener.onSwipeAction(item, action)
    }

    fun onSwipeEnded(viewHolder: ViewHolder) {
        val item = currentSwipeItem(viewHolder)
        val target = swipes.remove(viewHolder) ?: return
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

    fun onChildDraw(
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
                val target = swipes[viewHolder] ?: return@withTranslation
                val direction = if (rightward) ItemTouchHelper.RIGHT else ItemTouchHelper.LEFT
                if (item.account.id !in visibleAccounts) return@withTranslation
                val showLabel = isCurrentlyActive || !success
                val plan = target.livePlan(direction, item, showLabel && adapter.isSelected(item), dX)
                val action = plan.action ?: return@withTranslation
                val strip = if (rightward) rightStrip else leftStrip
                val config = strip.configs[action.ordinal] ?: return@withTranslation
                val width = viewWidth.toFloat()
                // The translated row can be transparent. Paint only the strip it exposes.
                val left = if (dX > 0f) 0f else (width + dX).coerceAtLeast(0f)
                val right = if (dX > 0f) dX.coerceAtMost(width) else width
                clipRect(left, 0f, right, viewHeight.toFloat())
                if (showLabel) {
                    drawLayout(strip, viewWidth, viewHeight, plan, config)
                } else {
                    drawColor(config.backgroundColor)
                }
            }
        }

        super.onChildDraw(canvas, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
    }

    private fun Canvas.drawLayout(strip: Strip, width: Int, height: Int, plan: SwipePolicy.Plan, config: SwipeActionConfig) {
        val layout = strip.view
        val changed = strip.drawn !== config || strip.drawKey != plan.drawKey
        if (changed) {
            val ink = if (plan.reverseColors) config.backgroundColor else config.foregroundColor
            layout.setBackgroundColor(if (plan.reverseColors) config.foregroundColor else config.backgroundColor)
            val icon = if (plan.toggledIcon) checkNotNull(config.iconToggled) else config.icon
            icon?.setTint(ink)
            strip.icon.setImageDrawable(icon)
            strip.icon.isVisible = icon != null
            strip.text.text = if (plan.toggledLabel) checkNotNull(config.actionNameToggled) else config.actionName
            strip.text.setTextColor(ink)
            strip.drawn = config
            strip.drawKey = plan.drawKey
        }
        if (changed || layout.isLayoutRequested || layout.width != width || layout.height != height) {
            val widthMeasureSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY)
            val heightMeasureSpec = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
            layout.measure(widthMeasureSpec, heightMeasureSpec)
            layout.layout(0, 0, width, height)
            strip.distance = (if (strip === rightStrip) strip.text.right else width - strip.text.left) + swipePadding
        }
        layout.draw(this)
    }

    fun getMaxSwipeDistance(recyclerView: RecyclerView, direction: Int): Int {
        return when (direction) {
            ItemTouchHelper.RIGHT -> rightStrip.distance.takeIf { it > 0 } ?: recyclerView.width
            ItemTouchHelper.LEFT -> leftStrip.distance.takeIf { it > 0 } ?: recyclerView.width
            else -> recyclerView.width
        }
    }

    internal fun removes(holder: ViewHolder, direction: Int): Boolean = swipes[holder]?.livePlan(direction)?.animateOut == true

    override fun getAnimationDuration(
        recyclerView: RecyclerView,
        animationType: Int,
        animateDx: Float,
        animateDy: Float,
    ): Long {
        val percentage = abs(animateDx) / recyclerView.width
        return (super.getAnimationDuration(recyclerView, animationType, animateDx, animateDy) * percentage).toLong()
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

private fun SwipeActions.plan(
    current: SwipeActions?, direction: Int, started: MessageListItem, now: MessageListItem, selected: Boolean,
    dx: Float = 0f, threshold: Float = 0f,
) = SwipePolicy.plan(
    command(direction), current?.command(direction), started.isRead, started.isStarred, now.isRead, now.isStarred, selected,
    dx, threshold,
)

// A deferred release must still mean the command shown for that direction, not
// its opposite after another window changed the flag on the same message.
internal fun SwipeActions.currentCommand(current: SwipeActions?, direction: Int, started: MessageListItem, now: MessageListItem): SwipeAction? =
    plan(current, direction, started, now, false).action

private fun ViewHolder.markAsSwiped(value: Boolean) {
    itemView.setTag(R.id.message_list_swipe_tag, if (value) true else null)
}

val ViewHolder.wasSwiped
    get() = itemView.getTag(R.id.message_list_swipe_tag) == true
