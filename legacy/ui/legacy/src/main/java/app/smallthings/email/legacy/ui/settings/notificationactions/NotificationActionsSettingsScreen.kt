package app.smallthings.email.legacy.ui.settings.notificationactions

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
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
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.core.ui.theme.api.nativePalette
import smallthingz.ui.components.NativeText
import smallthingz.ui.components.NativeTextRole
import smallthingz.ui.components.NativeTextStyle
import smallthingz.ui.controls.ControlStyle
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
    private val palette = context.nativePalette()
    private val style = ControlStyle(context, palette)
    private val controller = NotificationActionsReorderController(initialActions, initialCutoff, onStateChange)
    private val list = RecyclerView(context)
    private val actionAdapter = ActionsAdapter()
    private lateinit var touchHelper: ItemTouchHelper

    init {
        orientation = VERTICAL
        setBackgroundColor(palette.surface)
        addView(NativeText(context, palette, NativeTextStyle(14f, lineHeightSp = 20f)).apply {
            text = description
            setPaddingRelative(dp(16), dp(16), dp(16), dp(8))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        list.id = android.R.id.list
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = actionAdapter
        list.setPadding(0, dp(8), 0, dp(8))
        list.clipToPadding = false
        (list.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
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
                    viewHolder.itemView.alpha = 1f
                    viewHolder.itemView.animate().scaleX(1.02f).scaleY(1.02f).setDuration(150).start()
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
                    viewHolder.itemView.alpha = 1f
                    viewHolder.itemView.elevation = dp(12).toFloat()
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.elevation = 0f
                viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                controller.endDrag()
                actionAdapter.refresh()
            }
        })
        touchHelper.attachToRecyclerView(list)
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    override fun onDetachedFromWindow() {
        controller.endDrag()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value).roundToInt()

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
        private val title = NativeText(context, palette, NativeTextStyle(16f, lineHeightSp = 24f))
        private val up = arrowButton(true)
        private val down = arrowButton(false)

        init {
            row.orientation = HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.minimumHeight = dp(40)
            row.layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            row.setBackgroundColor(palette.surface)
            row.setPaddingRelative(if (cutoff) dp(16) else dp(8), 0, 0, 0)
            if (cutoff) {
                row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                row.addView(View(context).apply {
                    setBackgroundColor(palette.accent)
                    alpha = 0.6f
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LayoutParams(0, dp(2), 1f).apply { marginEnd = dp(8) })
            } else {
                val handle = ImageView(context).apply {
                    setImageResource(LegacyIcons.Outlined.DragHandle)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setOnTouchListener { _, event ->
                        if (event.actionMasked == MotionEvent.ACTION_DOWN && bindingAdapterPosition != RecyclerView.NO_POSITION) {
                            touchHelper.startDrag(this@ActionHolder)
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        true
                    }
                }
                row.addView(handle, LayoutParams(dp(40), dp(40)))
                icon.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                icon.setPadding(dp(8), dp(8), dp(8), dp(8))
                row.addView(icon, LayoutParams(dp(40), dp(40)))
                title.setPaddingRelative(dp(24), 0, dp(8), 0)
                row.addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                val buttons = LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPaddingRelative(0, 0, dp(8), 0)
                    addView(up, LayoutParams(dp(48), dp(48)))
                    addView(down, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(8) })
                }
                row.addView(buttons)
                up.setOnClickListener { move(-1) }
                down.setOnClickListener { move(1) }
            }
        }

        private fun arrowButton(pointsUp: Boolean): ImageButton = ImageButton(context).apply {
            style.configureIcon(this)
            setImageDrawable(ExpandArrowDrawable(pointsUp, palette.muted))
            imageTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(palette.muted, (palette.muted and 0x00ffffff) or 0x61000000),
            )
            background = style.background(radius = 24)
        }

        private fun move(delta: Int) {
            val itemKey = key ?: return
            if (controller.moveByStep(itemKey, delta)) actionAdapter.refresh()
        }

        fun bind(item: NotificationListItem, position: Int) {
            key = item.key
            val dimmed = position > controller.cutoffIndex
            val dragging = controller.draggedKey == item.key
            row.alpha = if (cutoff || dragging || !dimmed) 1f else 0.6f
            if (item !is NotificationListItem.Action) return
            val label = context.getString(item.action.labelRes)
            title.text = label
            icon.setImageResource(item.action.iconRes)
            val state = context.getString(if (dimmed) R.string.notification_actions_hidden_state else R.string.notification_actions_shown_state)
            up.contentDescription = "$state. ${context.getString(R.string.accessibility_move_item_up, label)}"
            down.contentDescription = "$state. ${context.getString(R.string.accessibility_move_item_down, label)}"
            up.isEnabled = controller.canMove(item.key, -1)
            down.isEnabled = controller.canMove(item.key, 1)
        }
    }
}

/** Source Material expand-less/more paths, avoiding a vector-image runtime dependency. */
private class ExpandArrowDrawable(private val up: Boolean, color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    override fun draw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        val path = android.graphics.Path()
        if (up) {
            path.moveTo(12f, 8f); path.lineTo(6f, 14f); path.lineTo(7.41f, 15.41f)
            path.lineTo(12f, 10.83f); path.lineTo(16.59f, 15.41f); path.lineTo(18f, 14f)
        } else {
            path.moveTo(7.41f, 8.59f); path.lineTo(12f, 13.17f); path.lineTo(16.59f, 8.59f)
            path.lineTo(18f, 10f); path.lineTo(12f, 16f); path.lineTo(6f, 10f)
        }
        path.close()
        canvas.drawPath(path, paint)
        canvas.restoreToCount(saved)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth(): Int = 24
    override fun getIntrinsicHeight(): Int = 24
}
