package app.smallthings.email.legacy.ui.messagelist.item

import android.content.Context
import org.smallthingz.ui.NativeInboxRow
import org.smallthingz.ui.NativeSemanticPalette
import app.smallthings.email.core.ui.theme.api.nativeSemanticPalette
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import app.smallthings.email.feature.mail.message.list.ui.component.organism.NativeMessageItemView
import app.smallthings.email.legacy.contacts.ContactPictureLoader
import app.smallthings.email.legacy.ui.messagelist.MessageListAppearance
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.ui.messagelist.sameActionIdentity
import app.smallthings.email.core.ui.theme.api.FeatureThemeProvider

/** RecyclerView bridge for the native message row. */
@Suppress("LongParameterList")
class NativeMessageViewHolder(
    private val container: FrameLayout,
    private val onClick: (MessageListItem) -> Unit,
    private val onLongClick: (MessageListItem) -> Unit,
    private val onAvatarClick: (MessageListItem) -> Unit,
    private val onFavouriteClick: (MessageListItem) -> Unit,
    private val appearance: () -> MessageListAppearance,
    private val contactsPictureLoader: ContactPictureLoader,
    private val resolveColors: (Context) -> NativeSemanticPalette = { it.nativeSemanticPalette() },
    private val groupingGeneration: () -> Long = { 0L },
    private val onRowDown: (MessageListItem) -> (() -> Unit)? = { null },
    private val onRowUp: (() -> Unit) -> Unit = {},
) : ViewHolder(container) {
    var uniqueId: Long = -1L
        private set
    private var boundItem: MessageListItem? = null
    private var boundGeneration = -1L
    internal val actionableItem: MessageListItem?
        get() = boundItem.takeIf { boundGeneration == groupingGeneration() }
    private var row: NativeMessageItemView? = null
    private val rowProjection = if (NativeInboxRow.isAvailable()) NativeInboxRow() else null
    private var cancelPress: (() -> Unit)? = null
    private var downX = 0f
    private var downY = 0f
    private val slop = ViewConfiguration.get(container.context).scaledTouchSlop
    internal fun retirePress() {
        cancelPress?.invoke()
        cancelPress = null
    }
    private val click = {
        // A same-message rebind can turn this click into selection or opening a thread.
        // A committed reader has already claimed the press, so its cancellation callback is inert.
        try {
            actionableItem?.let(onClick)
        } finally {
            retirePress()
        }
        Unit
    }
    private val longClick = { retirePress(); actionableItem?.let(onLongClick); Unit }
    private val avatarClick = { actionableItem?.let(onAvatarClick); Unit }
    private val favouriteClick: (Boolean) -> Unit = { actionableItem?.let(onFavouriteClick); Unit }

    fun bind(item: MessageListItem, isActive: Boolean, isSelected: Boolean, formattedReceivedAt: String) {
        val previous = boundItem
        val generation = groupingGeneration()
        val settings = appearance()
        val identityChanged = boundGeneration != generation || previous == null || previous.uniqueId != item.uniqueId ||
            !previous.sameActionIdentity(item, settings.showingThreadedList)
        if (identityChanged) {
            retirePress()
            boundItem = null
            row?.cancelBindingInput()
        }
        boundItem = item
        boundGeneration = generation
        uniqueId = item.uniqueId
        val retained = row
        val updated = MessageItemContent(
            context = container.context, item = item, isActive = isActive, isSelected = isSelected,
            formattedReceivedAt = formattedReceivedAt, contactsPictureLoader = contactsPictureLoader,
            onClick = click, onLongClick = longClick, onAvatarClick = avatarClick,
            onFavouriteClick = favouriteClick, appearance = settings, recycledView = retained,
            resolveColors = resolveColors, projection = rowProjection,
        )
        row = updated
        if (retained == null) {
            // A child owning the event (avatar/star) bypasses the row touch listener.
            updated.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        retirePress()
                        downX = event.x
                        downY = event.y
                        cancelPress = actionableItem?.let(onRowDown)
                    }
                    MotionEvent.ACTION_UP -> cancelPress?.let(onRowUp)
                    MotionEvent.ACTION_MOVE -> if (kotlin.math.abs(event.x - downX) > slop ||
                        kotlin.math.abs(event.y - downY) > slop) retirePress()
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> retirePress()
                }
                false
            }
            container.addView(updated, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
    }

    internal fun restoreKeyboardFocus(reference: MessageReference): Boolean =
        actionableItem?.messageReference == reference && row?.requestFocus() == true

    fun recycle() {
        retirePress()
        boundItem = null
        uniqueId = -1L
        row?.unbind()
    }

    companion object {
        @Suppress("LongParameterList", "UNUSED_PARAMETER")
        fun create(
            context: Context,
            themeProvider: FeatureThemeProvider,
            contactsPictureLoader: ContactPictureLoader,
            onClick: (MessageListItem) -> Unit,
            onLongClick: (MessageListItem) -> Unit,
            onFavouriteClick: (MessageListItem) -> Unit,
            onAvatarClick: (MessageListItem) -> Unit,
            appearance: () -> MessageListAppearance,
            resolveColors: (Context) -> NativeSemanticPalette = { it.nativeSemanticPalette() },
            groupingGeneration: () -> Long = { 0L },
            onRowDown: (MessageListItem) -> (() -> Unit)? = { null },
            onRowUp: (() -> Unit) -> Unit = {},
        ): NativeMessageViewHolder {
            val container = FrameLayout(context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return NativeMessageViewHolder(
                container, onClick, onLongClick, onAvatarClick, onFavouriteClick, appearance,
                contactsPictureLoader, resolveColors, groupingGeneration, onRowDown, onRowUp,
            ).also { container.tag = it }
        }
    }
}
