package app.smallthings.email.legacy.ui.settings.notificationactions

import android.content.Context
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import app.smallthings.email.compat.core.ui.legacy.designsystem.atom.icon.Icons as LegacyIcons
import app.smallthings.email.android.R
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import smallthingz.ui.components.NativeForeground
import smallthingz.ui.controls.ControlStyle
import app.smallthings.email.core.ui.nativeui.MailParagraphRole
import app.smallthings.email.core.ui.nativeui.mailParagraphColors
import app.smallthings.email.core.ui.nativeui.MailParagraph
import kotlin.math.roundToInt

internal fun NotificationActionsSettingsScreen(
    context: Context,
    description: String,
    initialActions: List<MessageNotificationAction>,
    initialCutoff: Int,
    onStateChange: (List<MessageNotificationAction>, Int) -> Unit,
): View = NotificationActionsSettingsView(context, description, initialActions, initialCutoff, onStateChange)

private class NotificationActionsSettingsView(
    context: Context,
    description: String,
    initialActions: List<MessageNotificationAction>,
    initialCutoff: Int,
    onStateChange: (List<MessageNotificationAction>, Int) -> Unit,
) : LinearLayout(context) {
    private val ui = context.reverbUiEnvironment()
    private val paragraphColors = context.mailParagraphColors()
    private val palette = ui.colors.settingsControls
    private val style = ControlStyle(context, palette)
    private val spacing = ui.appearance.settingsSelectors.retentionSection
    private val side = (spacing.sideInsetDp * ui.textDensity.density).roundToInt()
    private val gap = (spacing.stackedGapDp * ui.textDensity.density).roundToInt()
    private val controller = NotificationActionsReorderController(initialActions, initialCutoff, onStateChange)
    private val list = RecyclerView(context)
    private val actionAdapter = ActionsAdapter()
    private lateinit var touchHelper: ItemTouchHelper
    private val animationsEnabled: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()

    init {
        orientation = VERTICAL
        background = ui.appearance.backdrops.pageBackground(ui.colors)
        addView(paragraph(MailParagraphRole.BODY_MEDIUM).apply {
            setPlainText(description)
            setTextColor(paragraphColors.onSurfaceVariant)
            setPaddingRelative(side, gap, side, 0)
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        list.id = android.R.id.list
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = actionAdapter
        list.setPaddingRelative(side, gap, side, gap)
        list.clipToPadding = false
        if (animationsEnabled) {
            (list.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        } else {
            list.itemAnimator = null
        }
        touchHelper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
            override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int =
                if (actionAdapter.itemAt(viewHolder.bindingAdapterPosition) is NotificationListItem.Action) {
                    makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0)
                } else 0

            override fun isLongPressDragEnabled(): Boolean = false
            override fun isItemViewSwipeEnabled(): Boolean = false

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder,
            ): Boolean {
                val targetPosition = target.bindingAdapterPosition
                if (targetPosition == RecyclerView.NO_POSITION || !controller.moveDraggedTo(targetPosition)) return false
                actionAdapter.refresh()
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                    actionAdapter.itemAt(viewHolder.bindingAdapterPosition)?.let { controller.startDrag(it.key) }
                    if (animationsEnabled) {
                        viewHolder.itemView.animate().scaleX(1.02f).scaleY(1.02f).setDuration(150).start()
                    }
                }
                super.onSelectedChanged(viewHolder, actionState)
            }

            override fun onChildDraw(
                canvas: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean,
            ) {
                super.onChildDraw(canvas, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
                if (isCurrentlyActive) {
                    viewHolder.itemView.elevation = dp(12).toFloat()
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.elevation = 0f
                viewHolder.itemView.animate().cancel()
                if (animationsEnabled) {
                    viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                } else {
                    viewHolder.itemView.scaleX = 1f
                    viewHolder.itemView.scaleY = 1f
                }
                controller.endDrag()
                actionAdapter.refresh()
            }

            override fun getAnimationDuration(recyclerView: RecyclerView, animationType: Int, animateDx: Float,
                animateDy: Float): Long = if (animationsEnabled) {
                super.getAnimationDuration(recyclerView, animationType, animateDx, animateDy)
            } else 0L
        })
        touchHelper.attachToRecyclerView(list)
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    override fun onDetachedFromWindow() {
        controller.endDrag()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value).roundToInt()

    private fun paragraph(role: MailParagraphRole) =
        MailParagraph(context, role, paragraphColors.onSurface)

    private inner class ActionsAdapter : RecyclerView.Adapter<ActionHolder>() {
        private var displayed = controller.items.toList()

        init { setHasStableIds(true) }

        fun itemAt(position: Int): NotificationListItem? = displayed.getOrNull(position)

        override fun getItemCount(): Int = displayed.size

        override fun getItemId(position: Int): Long = when (val item = displayed[position]) {
            is NotificationListItem.Action -> item.action.ordinal.toLong() + 1
            NotificationListItem.Cutoff -> 0
        }

        override fun getItemViewType(position: Int): Int =
            if (displayed[position] is NotificationListItem.Cutoff) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ActionHolder = ActionHolder(viewType == 1)

        override fun onBindViewHolder(holder: ActionHolder, position: Int) = holder.bind(displayed[position], position)

        override fun onBindViewHolder(holder: ActionHolder, position: Int, payloads: MutableList<Any>) =
            holder.bind(displayed[position], position)

        fun refresh() {
            val previous = displayed
            val next = controller.items.toList()
            displayed = next
            DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = previous.size
                override fun getNewListSize(): Int = next.size
                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                    previous[oldItemPosition].key == next[newItemPosition].key
                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean = true
            }).dispatchUpdatesTo(this)
            notifyItemRangeChanged(0, itemCount, "position")
        }
    }

    private inner class ActionHolder(private val cutoff: Boolean) : RecyclerView.ViewHolder(LinearLayout(context)) {
        private val row = itemView as LinearLayout
        private var key: String? = null
        private val icon = ImageView(context)
        private val title = paragraph(MailParagraphRole.BODY_LARGE)
        private val up = arrowButton(true)
        private val down = arrowButton(false)

        init {
            row.orientation = HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            if (cutoff) {
                row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                row.setPaddingRelative(0, gap, 0, gap)
                row.addView(paragraph(MailParagraphRole.BODY_SMALL).apply {
                    setPlainText(context.getString(R.string.notification_actions_hidden_state))
                    setTextColor(paragraphColors.onSurfaceVariant)
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                row.addView(View(context).apply {
                    setBackgroundColor(ui.colors.border)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LayoutParams(0, dp(1), 1f).apply { marginStart = gap })
            } else {
                row.minimumHeight = dp(48)
                row.background = NativeForeground.foregroundBackground(palette, ui.colors.surface)
                val handle = ImageView(context).apply {
                    setImageResource(LegacyIcons.Outlined.DragHandle)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setColorFilter(palette.muted)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setOnTouchListener { _, event ->
                        if (event.actionMasked == MotionEvent.ACTION_DOWN && bindingAdapterPosition != RecyclerView.NO_POSITION) {
                            touchHelper.startDrag(this@ActionHolder)
                        }
                        true
                    }
                }
                row.addView(handle, LayoutParams(dp(48), dp(48)))
                icon.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                icon.scaleType = ImageView.ScaleType.CENTER_INSIDE
                row.addView(icon, LayoutParams(dp(24), dp(24)))
                row.addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = gap
                })
                row.addView(up, LayoutParams(dp(48), dp(48)))
                row.addView(down, LayoutParams(dp(48), dp(48)))
                up.setOnClickListener { move(-1) }
                down.setOnClickListener { move(1) }
            }
        }

        private fun arrowButton(pointsUp: Boolean): ImageButton = ImageButton(context).apply {
            style.configureIcon(this)
            setImageResource(if (pointsUp) LegacyIcons.Outlined.ExpandLess else LegacyIcons.Outlined.ExpandMore)
            style.applyIcon(this, radius = 24)
        }

        private fun move(delta: Int) {
            val itemKey = key ?: return
            if (controller.moveByStep(itemKey, delta)) actionAdapter.refresh()
        }

        fun bind(item: NotificationListItem, position: Int) {
            key = item.key
            val dimmed = position > controller.cutoffIndex
            if (item !is NotificationListItem.Action) return
            val label = context.getString(item.action.labelRes)
            val ink = if (dimmed) paragraphColors.onSurfaceVariant else paragraphColors.onSurface
            title.setPlainText(label)
            title.setTextColor(ink)
            icon.setImageResource(item.action.iconRes)
            icon.setColorFilter(ink)
            val state = context.getString(if (dimmed) R.string.notification_actions_hidden_state else R.string.notification_actions_shown_state)
            up.contentDescription = "$state. ${context.getString(R.string.accessibility_move_item_up, label)}"
            down.contentDescription = "$state. ${context.getString(R.string.accessibility_move_item_down, label)}"
            up.isEnabled = controller.canMove(item.key, -1)
            down.isEnabled = controller.canMove(item.key, 1)
        }
    }
}
