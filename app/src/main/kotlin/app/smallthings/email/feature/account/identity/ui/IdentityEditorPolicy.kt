package app.smallthings.email.legacy.activity

import app.smallthings.email.backend.MailNativeLibrary

/** Static Rust decisions; no address, identity, signature or account is passed to JNI. */
internal object IdentityEditorPolicy {
    const val TITLE_CREATE = 1
    const val RESTORED = 2
    const val ARGUMENT = 4

    const val SAVE_ENABLED = 1
    const val PRIMARY_REQUIRED = 2
    const val PRIMARY_INVALID = 4
    const val REPLY_INVALID = 8

    const val SHOW_SIGNATURE = 1
    const val SHOW_PREVIEW = 2
    const val LOAD_SIGNATURE = 4
    const val KEEP_SIGNATURE = 8

    const val APPEND = 1
    const val REPLACE = 2
    const val FINISH = 1

    private val table: IntArray
    init {
        MailNativeLibrary.load()
        table = tableV1()
    }

    fun entry(create: Boolean, restored: Boolean): Int = table[bit(create) or (bit(restored) shl 1)]

    fun validation(email: Boolean, replyTo: Boolean, emailFocus: Boolean, replyFocus: Boolean, touched: Boolean, blank: Boolean): Int =
        table[4 + (bit(email) or (bit(replyTo) shl 1) or (bit(emailFocus) shl 2) or (bit(replyFocus) shl 3) or
            (bit(touched) shl 4) or (bit(blank) shl 5))]

    fun signature(enabled: Boolean, html: Boolean, loaded: Boolean): Int =
        table[68 + (bit(enabled) or (bit(html) shl 1) or (bit(loaded) shl 2))]

    fun write(create: Boolean, sameLatest: Boolean): Int = table[76 + (bit(create) or (bit(sameLatest) shl 1))]

    fun settle(accountGone: Boolean, applied: Boolean): Int = table[80 + (bit(accountGone) or (bit(applied) shl 1))]

    private fun bit(value: Boolean): Int = if (value) 1 else 0
    private external fun tableV1(): IntArray
}
