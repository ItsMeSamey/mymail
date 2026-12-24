// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
package org.smallthingz.ui

/** One opening owns its staged cursor and may return a changed ordinal only once. */
class NativeDateChoice internal constructor(
    private val count: Int,
    private val selected: Int,
) : RetainedChoiceSession {
    private var cursor = selected.coerceAtLeast(0)
    private var staged = selected >= 0
    private var confirmKey: Int? = null
    private var dismissKey: Int? = null

    override fun event(input: Int, argument: Int): Int {
        if (cursor < 0) return -1
        when (input) {
            ChoiceInput.STEP -> browse((cursor + if (argument > 0) 1 else -1).coerceIn(0, count - 1))
            ChoiceInput.BROWSE -> browse(argument)
            ChoiceInput.CONFIRM -> if (argument in 0 until count) return finish(argument)
            ChoiceInput.DISMISS -> return dismiss()
            ChoiceInput.CANCEL -> return finish(null)
            ChoiceInput.ARM, ChoiceInput.RELEASE, ChoiceInput.KEY_CANCEL -> {
                if (argument !in 0..3) {
                    disarm()
                } else if (input == ChoiceInput.ARM) {
                    confirmKey = argument
                } else {
                    val matched = confirmKey == argument
                    confirmKey = null
                    if (matched && input == ChoiceInput.RELEASE) return finish(cursor)
                }
            }
            ChoiceInput.DISMISS_DOWN, ChoiceInput.DISMISS_UP, ChoiceInput.DISMISS_KEY_CANCEL -> {
                if (argument !in 0..1) {
                    disarm()
                } else if (input == ChoiceInput.DISMISS_DOWN) {
                    dismissKey = argument
                } else {
                    val matched = dismissKey == argument
                    dismissKey = null
                    if (matched && input == ChoiceInput.DISMISS_UP) {
                        return if (argument == 0) dismiss() else finish(null)
                    }
                }
            }
            else -> disarm()
        }
        return cursor
    }

    private fun browse(index: Int) {
        if (index !in 0 until count) return
        confirmKey = null
        // A missing selection starts at zero. Simply opening it must not select that row.
        if (index != cursor) {
            cursor = index
            staged = true
        }
    }

    private fun disarm() {
        confirmKey = null
        dismissKey = null
    }

    private fun dismiss() = finish(cursor.takeIf { staged })

    private fun finish(index: Int?): Int {
        cursor = -1
        return if (index == null || index == selected) -1 else -2 - index
    }

    override fun viewport(above: Int, below: Int): Long {
        if (cursor < 0) return 0L
        val rows = ChoiceViewport(count, cursor, above, below)
        return (rows.first.toLong() shl 32) or rows.visible.toLong()
    }

    companion object {
        @JvmStatic
        fun open(selected: Int): NativeDateChoice {
            check(selected in -1..2) { "Unable to open date format choices" }
            return NativeDateChoice(3, selected)
        }
    }
}

/** Complete rows on each side of the anchor, preserving the original finite order. */
internal class ChoiceViewport(count: Int, cursor: Int, above: Int, below: Int) {
    val first = cursor - above.coerceIn(0, cursor)
    val visible = cursor - first + 1 + below.coerceIn(0, count - 1 - cursor)
}
