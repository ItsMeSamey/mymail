// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
package org.smallthingz.ui

/** Each event returns the current row, -1 on discard/no change, or -(changed ordinal + 2). */
interface NativeChoiceSession {
    fun event(input: Int, argument: Int): Int
    fun viewport(above: Int, below: Int): Long
}

/** The SDK-owned session accepts native Back/Escape sequencing and uses the standard viewport. */
internal interface RetainedChoiceSession : NativeChoiceSession

internal object ChoiceInput {
    const val STEP = 1
    const val BROWSE = 2
    const val CONFIRM = 3
    const val DISMISS = 4
    const val CANCEL = 5
    const val ARM = 6
    const val RELEASE = 7
    const val KEY_CANCEL = 8
    const val DISARM = 9
    const val DISMISS_DOWN = 10
    const val DISMISS_UP = 11
    const val DISMISS_KEY_CANCEL = 12
}
