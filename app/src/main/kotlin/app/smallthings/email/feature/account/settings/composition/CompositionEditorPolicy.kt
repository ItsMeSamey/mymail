package app.smallthings.email.legacy.activity.setup

import app.smallthings.email.backend.MailNativeLibrary

/** Cached Rust plans never receive text, account data or Android render objects. */
internal object CompositionEditorPolicy {
    const val NAME = 0
    const val ADDRESS = 1
    const val BCC = 2
    const val ENABLED = 3
    const val POSITION = 4
    const val SIGNATURE = 5
    const val SAVE = 6
    const val BACK = 7
    const val FORMAT = 8
    const val APPEARANCE = 9

    const val DROP_BLANK = 1
    const val VALIDATE_ADDRESS = 2
    const val REFRESH_PREVIEW = 4
    const val SAVE_ACCOUNT = 8
    const val EXIT = 16
    const val BEFORE_QUOTE = 32

    const val VISIBLE = 1
    const val ACTIVE = 2
    const val RETIRE = 4
    const val CONFIGURE = 1
    const val SCHEDULE = 2

    private const val EDIT_SIZE = 20
    private const val PREVIEW_SIZE = 16
    private val table: IntArray

    init {
        MailNativeLibrary.load()
        table = tablesV1()
    }

    fun edit(event: Int, fact: Boolean = false): Int = table[(event shl 1) or bit(fact)]
    fun preview(enabled: Boolean, html: Boolean, config: Boolean, requested: Boolean): Int =
        table[EDIT_SIZE + (bit(enabled) or (bit(html) shl 1) or (bit(config) shl 2) or (bit(requested) shl 3))]

    fun rebind(htmlMatches: Boolean, configMatches: Boolean): Int =
        table[EDIT_SIZE + PREVIEW_SIZE + (bit(htmlMatches) or (bit(configMatches) shl 1))]

    private fun bit(value: Boolean): Int = if (value) 1 else 0
    private external fun tablesV1(): IntArray
}
