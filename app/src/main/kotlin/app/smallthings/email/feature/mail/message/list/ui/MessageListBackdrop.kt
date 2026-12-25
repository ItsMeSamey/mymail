package app.smallthings.email.legacy.ui.messagelist

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.ProgressBar
import androidx.appcompat.view.ActionMode
import androidx.recyclerview.widget.ItemTouchHelper as Touch
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.preference.display.DisplaySettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.message.list.preferences.MessageListPreferences
import app.smallthings.email.feature.mail.message.list.preferences.MessageListTypography
import app.smallthings.email.legacy.FontSizes
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeWindowBackdrop

/** The list owns its paper through configuration changes, while rows and pull gestures keep their views. */
internal class MessageListBackdrop(private val view: View, color: Int, dark: Boolean) {
    private val paper = NativeWindowBackdrop(color, dark)
    private var fill = color
    private var goal = color
    private var darkWindow = dark
    private var transition: ValueAnimator? = null

    init { view.background = paper }

    fun bind(color: Int, dark: Boolean) {
        if (darkWindow != dark) {
            darkWindow = dark
            paper.bind(fill, dark)
        }
        if (goal == color) return
        transition?.cancel()
        transition = null
        goal = color
        if (!view.isShown || !view.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) {
            paint(color)
            return
        }
        transition = ValueAnimator.ofArgb(fill, goal).apply {
            duration = 160
            interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener { paint(it.animatedValue as Int) }
            start()
        }
    }

    fun retire() {
        transition?.cancel()
        transition = null
    }

    private fun paint(color: Int) {
        fill = color
        paper.bind(color, darkWindow)
    }
}

internal fun SwipeRefreshLayout.bindMessageListIndicator(colors: NativeSemanticPalette) {
    setColorSchemeColors(colors.onSurfaceVariant)
    setProgressBackgroundColorSchemeColor(colors.surfaceContainerHigh)
}

internal fun ProgressBar.bindMessageListProgress(colors: NativeSemanticPalette) {
    val tint = ColorStateList.valueOf(colors.primary)
    progressTintList = tint
    indeterminateTintList = tint
    progressBackgroundTintList = ColorStateList.valueOf((colors.primary and 0x00ffffff) or 0x22000000)
}

/*
 * Copyright 2018 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

/**
 * Android port of the inbox-only parts of our ItemTouchHelper adaptation.
 * Rust owns recognition, thresholds and dispatch. The platform still owns
 * hit testing, animation, translation, elevation and recycling.
 */
internal class InboxSwipeHost(
    private val list: RecyclerView,
    private val callback: MessageListSwipeCallback,
) : RecyclerView.ItemDecoration(), RecyclerView.OnItemTouchListener,
    RecyclerView.OnChildAttachStateChangeListener, View.OnAttachStateChangeListener {
    private external fun capture(dx: Float, dy: Float, slop: Int): Int
    private external fun displacement(dx: Float, allowed: Int, limit: Int): Float
    private external fun release(dx: Float, captured: Int, current: Int, width: Int, threshold: Float,
                                 cancelled: Boolean, removes: Boolean): Int
    private external fun advance(phase: Int, current: Boolean, busy: Boolean): Int

    private companion object {
        const val HELD = -1
        const val CANCEL = 1
        const val OUT = 2
        const val HOLD = 3
        const val DISPATCH_OUT = 4
        const val DISPATCH_RETURN = 5
        const val RETURN = 6
        const val SPENT = 7
    }

    private val slop = ViewConfiguration.get(list.context).scaledTouchSlop
    private val recoveries = ArrayList<Grip>()
    private var active: Grip? = null
    private var pointer = -1
    private var startX = 0f
    private var startY = 0f
    private var closed = false

    init {
        MailNativeLibrary.load()
        list.addItemDecoration(this)
        list.addOnItemTouchListener(this)
        list.addOnChildAttachStateChangeListener(this)
        list.addOnAttachStateChangeListener(this)
    }

    private fun flags(holder: ViewHolder): Int {
        val mask = callback.convertToAbsoluteDirection(callback.getMovementFlags(list, holder), list.layoutDirection)
        return (mask ushr 8) and (Touch.LEFT or Touch.RIGHT)
    }

    private fun attached(holder: ViewHolder) = !closed && list.isAttachedToWindow &&
        holder.itemView.parent === list && holder.absoluteAdapterPosition != RecyclerView.NO_POSITION

    private inner class Grip(val holder: ViewHolder, val token: Any, val allowed: Int, var direction: Int) : Runnable {
        val left = holder.itemView.left
        var dx = 0f
        var x = 0f
        var phase = HELD
        var animator: ValueAnimator? = null
        fun live() = attached(holder) && callback.live(holder, token)

        fun drag(distance: Float) {
            dx = displacement(distance, allowed, Int.MAX_VALUE)
            list.invalidate()
        }

        fun position() {
            val delta = left + dx - holder.itemView.left
            val side = if (delta > 0f) Touch.RIGHT else Touch.LEFT
            x = if (delta == 0f || callback.removes(holder, side)) delta
                else displacement(delta, allowed, callback.getMaxSwipeDistance(list, side))
        }

        fun draw(canvas: Canvas) {
            val count = canvas.save()
            callback.onChildDraw(canvas, list, holder, x, holder.itemView.translationY, Touch.ACTION_STATE_SWIPE,
                phase == HELD || phase == OUT || phase == HOLD || phase == SPENT,
                phase != HELD && phase != CANCEL)
            canvas.restoreToCount(count)
        }

        fun abandon() {
            list.removeCallbacks(this)
            val old = animator
            animator = null
            old?.cancel()
        }

        fun animate(target: Float) {
            val type = if (phase == CANCEL) Touch.ANIMATION_TYPE_SWIPE_CANCEL else Touch.ANIMATION_TYPE_SWIPE_SUCCESS
            val animation = ValueAnimator.ofFloat(x, target)
            animation.duration = callback.getAnimationDuration(list, type, target - x, 0f)
            animation.addUpdateListener {
                if (animator === it) {
                    x = it.animatedValue as Float
                    list.invalidate()
                }
            }
            animation.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(ended: Animator) {
                    holder.setIsRecyclable(true)
                    if (animator !== ended) return
                    animator = null
                    if (phase == OUT) list.postOnAnimation(this@Grip) else retire(this@Grip)
                }
            })
            animator = animation
            holder.setIsRecyclable(false)
            animation.start()
        }

        override fun run() {
            if (phase != OUT && phase != HOLD || this !in recoveries || animator != null) return
            val busy = list.isComputingLayout || list.itemAnimator?.isRunning == true || recoveries.any { it.animator != null }
            phase = advance(phase, live(), busy)
            when (phase) {
                OUT, HOLD -> list.postOnAnimation(this)
                DISPATCH_OUT, DISPATCH_RETURN -> {
                    phase = advance(phase, true, false)
                    callback.onSwiped(holder, direction)
                    // Move/reset, row removal and capability revocation can all tear down this exact grip.
                    if (this !in recoveries) return
                    if (phase == SPENT && callback.owns(holder, token)) callback.onSwipeEnded(holder)
                    else if (phase == RETURN && live()) animate(0f)
                    else retire(this)
                }
                else -> retire(this)
            }
        }
    }

    private fun select(grip: Grip) {
        active = grip
        if (!grip.live()) return retire(grip)
        list.parent?.requestDisallowInterceptTouchEvent(true)
        list.layoutManager?.requestSimpleAnimationsInNextLayout()
        callback.onSelectedChanged(grip.holder, Touch.ACTION_STATE_SWIPE)
        list.invalidate()
    }

    private fun deselect() {
        active = null
        pointer = -1
        list.parent?.requestDisallowInterceptTouchEvent(false)
        callback.onSelectedChanged(null, Touch.ACTION_STATE_IDLE)
        list.invalidate()
    }

    private fun retire(grip: Grip) {
        if (active === grip) deselect() else if (!recoveries.remove(grip)) return
        grip.abandon()
        val holder = grip.holder
        if (callback.owns(holder, grip.token)) callback.onSwipeEnded(holder)
        if (!callback.hasTarget(holder)) callback.clearView(list, holder)
    }

    private fun finish(grip: Grip, cancel: Boolean) {
        val holder = grip.holder
        val now = if (!cancel && grip.live()) flags(holder) else 0
        if (active !== grip) return
        if (!grip.live()) return retire(grip)
        grip.position()
        grip.direction = if (grip.dx > 0f) Touch.RIGHT else Touch.LEFT
        grip.phase = release(grip.dx, grip.allowed, now, list.width, callback.getSwipeThreshold(holder),
            cancel, callback.removes(holder, grip.direction))
        recoveries.add(grip)
        deselect()
        if (grip !in recoveries) return
        when (grip.phase) {
            OUT -> grip.animate(if (grip.dx > 0f) list.width.toFloat() else -list.width.toFloat())
            HOLD -> list.postOnAnimation(grip)
            else -> grip.animate(0f)
        }
    }

    // Never transfer a touch to a different message if the old recovery
    // hit rectangle (translation only) disagrees with the displayed child.
    private fun hit(x: Float, y: Float): View? {
        val child = list.findChildViewUnder(x, y)
        val prior = recoveries.lastOrNull {
            val row = it.holder.itemView
            x >= row.translationX && x <= row.translationX + row.width &&
                y >= row.translationY && y <= row.translationY + row.height
        }
        if (prior != null && prior.holder.itemView !== child) {
            pointer = -1
            return null
        }
        return child
    }

    override fun onInterceptTouchEvent(rv: RecyclerView, event: MotionEvent): Boolean {
        if (closed) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                active?.let(::retire)
                pointer = event.getPointerId(0)
                startX = event.x
                startY = event.y
                val child = hit(startX, startY) ?: return false
                val old = recoveries.lastOrNull { it.holder.itemView === child } ?: return false
                // Never turn cancellation, lost permissions or a short release into a new
                // command. Clear the old animation; this DOWN still has its own zero origin.
                if (old.phase != OUT && old.phase != HOLD) {
                    if (old.phase == CANCEL) retire(old)
                    return false
                }
                if (!old.live()) return false
                val allowed = old.allowed and flags(old.holder)
                if (old !in recoveries || !old.live()) return false
                val side = if (child.translationX > 0f) Touch.RIGHT else Touch.LEFT
                if (child.translationX == 0f || allowed and old.direction == 0 || side != old.direction ||
                    !callback.canResume(old.holder, old.direction)) {
                    retire(old)
                    return false
                }
                recoveries.remove(old)
                old.abandon()
                startX -= child.translationX
                val grip = Grip(old.holder, old.token, allowed, old.direction)
                grip.drag(event.x - startX)
                select(grip)
            }
            MotionEvent.ACTION_MOVE -> {
                if (active != null) return true
                if (pointer < 0) return false
                val index = event.findPointerIndex(pointer)
                if (index != 0 || list.scrollState == RecyclerView.SCROLL_STATE_DRAGGING ||
                    list.layoutManager?.canScrollHorizontally() != false || !callback.isItemViewSwipeEnabled) return false
                val side = capture(event.x - startX, event.y - startY, slop)
                if (side == 0) return false
                val child = hit(event.x, event.y) ?: return false
                val holder = list.getChildViewHolder(child) ?: return false
                if (recoveries.any { it.holder === holder } || callback.hasTarget(holder)) return false
                val allowed = flags(holder)
                if (allowed and side == 0 || !attached(holder) || callback.hasTarget(holder)) return false
                val token = callback.onSwipeStarted(holder, side) ?: return false
                // A selection callback can replace grouping, permissions or the row.
                val supported = allowed and flags(holder)
                val grip = Grip(holder, token, supported, side)
                if (supported and side == 0 || !grip.live()) {
                    if (callback.owns(holder, token)) callback.onSwipeEnded(holder)
                    if (!callback.hasTarget(holder)) callback.clearView(list, holder)
                    return false
                }
                select(grip)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pointer = -1
                active?.let { finish(it, event.actionMasked == MotionEvent.ACTION_CANCEL) }
            }
        }
        return active != null
    }

    override fun onTouchEvent(rv: RecyclerView, event: MotionEvent) {
        val grip = active ?: return
        val index = event.findPointerIndex(pointer)
        if (index < 0 || !grip.live()) return retire(grip)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> grip.drag(event.getX(index) - startX)
            MotionEvent.ACTION_POINTER_UP -> if (index == event.actionIndex) {
                val next = if (index == 0) 1 else 0
                if (next >= event.pointerCount) return finish(grip, true)
                // As in the previous host, record the lifting pointer's delta; the next
                // MOVE uses the replacement pointer relative to the original DOWN.
                grip.drag(event.getX(index) - startX)
                pointer = event.getPointerId(next)
            }
            MotionEvent.ACTION_CANCEL -> finish(grip, true)
            MotionEvent.ACTION_UP -> finish(grip, false)
        }
    }

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (disallowIntercept) active?.let { finish(it, true) }
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val grip = active
        grip?.position()
        if (grip != null && grip.x != 0f) {
            val side = if (grip.x > 0f) Touch.RIGHT else Touch.LEFT
            if (side != grip.direction) {
                grip.direction = side
                callback.onSwipeDirectionChanged(grip.holder, side)
            }
        }
        for (index in recoveries.indices) recoveries[index].draw(canvas)
        if (grip != null && active === grip) grip.draw(canvas)
    }

    fun stopSwipe(holder: ViewHolder) {
        (active?.takeIf { it.holder === holder } ?: recoveries.firstOrNull { it.holder === holder })?.let(::retire)
    }

    override fun onChildViewAttachedToWindow(view: View) = Unit
    override fun onChildViewDetachedFromWindow(view: View) {
        (active?.takeIf { it.holder.itemView === view } ?: recoveries.firstOrNull { it.holder.itemView === view })?.let(::retire)
    }

    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) {
        pointer = -1
        active?.let(::retire)
        while (recoveries.isNotEmpty()) retire(recoveries.last())
    }

    fun close() {
        if (closed) return
        closed = true
        list.removeOnItemTouchListener(this)
        list.removeOnChildAttachStateChangeListener(this)
        list.removeOnAttachStateChangeListener(this)
        list.removeItemDecoration(this)
        onViewDetachedFromWindow(list)
    }
}

interface MessageListFragmentListener {
    fun setMessageListProgressEnabled(fragment: LegacyMessageListFragment, enable: Boolean)
    fun ownsMessageList(fragment: LegacyMessageListFragment): Boolean = false
    fun setRemoteMessageListProgressEnabled(fragment: LegacyMessageListFragment, enable: Boolean) = Unit
    fun setMessageListProgress(fragment: LegacyMessageListFragment, level: Int)
    fun showThread(accountId: AccountId, threadRootId: Long)
    fun openMessage(messageReference: MessageReference)
    fun openMessageAsPlainText(messageReference: MessageReference)
    fun canStageRowDocument(): Boolean = false
    fun readerOwnsDocument(reference: MessageReference, item: MessageListItem, list: RecyclerView?): Boolean = false
    fun setMessageListTitle(title: String, subtitle: String? = null)
    fun onCompose(accountId: AccountId?)
    fun startSearch(query: String, accountId: AccountId?, folderId: Long?): Boolean
    fun startSupportActionMode(callback: ActionMode.Callback): ActionMode?
    fun goBack()

    companion object {
        const val MAX_PROGRESS = 10000
    }
}

/** Screen-owned row settings. Grouping follows the list the adapter has actually committed. */
internal class MessageListRowSettings(private val fonts: FontSizes, private val showAccountIndicator: Boolean) {
    private lateinit var flat: MessageListPreferences
    private lateinit var threaded: MessageListPreferences

    private var fontRevision = 0L

    val dateTimeFormat: MessageListDateTimeFormat get() = flat.dateTimeFormat

    fun forGrouping(grouped: Boolean): MessageListPreferences {
        val published = if (grouped) threaded else flat
        // Legacy imports may mutate fonts before the next settings update/resume. A rebind must see them,
        // but must not consume the change notification for other, already-mounted holders.
        if (fontRevision == fonts.messageListChanges.value) return published
        return published.copy(typography = MessageListTypography(fonts))
    }

    fun update(display: DisplaySettings): Boolean {
        val settings = display.visualSettings.messageListSettings
        val revision = fonts.messageListChanges.value
        val next = MessageListPreferences(
            typography = MessageListTypography(fonts),
            excerptLines = settings.previewLines,
            senderAboveSubject = display.inboxSettings.isMessageListSenderAboveSubject,
            showMessageAvatar = settings.isShowContactPicture,
            groupConversations = false,
            showAccountIndicator = showAccountIndicator,
            dateTimeFormat = settings.dateTimeFormat,
        )
        fontRevision = revision
        if (::flat.isInitialized && flat == next) return false
        flat = next
        threaded = next.copy(groupConversations = true)
        return true
    }
}
