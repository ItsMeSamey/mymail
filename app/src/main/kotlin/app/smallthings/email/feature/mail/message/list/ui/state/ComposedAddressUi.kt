package app.smallthings.email.feature.mail.message.list.ui.state

import androidx.annotation.ColorInt

/** Android retains the styled sender text and the avatar request for this row. */
data class ComposedAddressUi(
    val displayName: CharSequence,
    val avatar: Avatar? = null,
    @ColorInt val color: Int? = null,
)
