// Modified for MyMail from SmallThingz/native-ui-components 7344e44, Apache-2.0.
package org.smallthingz.ui

object NativeMailChoice {
    @JvmStatic
    fun open(count: Int, selected: Int): NativeChoiceSession {
        require(count in 1..65535 && selected in -1 until count && (count > 1 || selected < 0)) {
            "Invalid choice count or selection"
        }
        return NativeDateChoice(count, selected)
    }
}
