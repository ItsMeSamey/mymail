package app.smallthings.email.legacy.view

import org.smallthingz.blitz.ReaderTextContrast as Tone

/** Complete, single-layer shorthand facts used by sender paint and forced reader contrast. */
internal sealed interface ReaderBackgroundShorthand {
    data class Solid(val token: String, val argb: Int, val hasRepeat: Boolean) : ReaderBackgroundShorthand
    data class Image(val source: String) : ReaderBackgroundShorthand
    data class Variable(val name: String) : ReaderBackgroundShorthand
    data object Unproven : ReaderBackgroundShorthand

    fun resolved(variables: Map<String, String>): ReaderBackgroundShorthand {
        if (this !is Variable) return this
        val value = variables[name] ?: return Unproven
        return decode(value, Tone.SUBSTITUTION)
    }

    companion object {
        fun parse(value: String): ReaderBackgroundShorthand = decode(value, Tone.BACKGROUND)

        private fun decode(value: String, mode: Int): ReaderBackgroundShorthand {
            val result = Tone.paint(value, mode)
            if (result == -2L) return Image(value)
            if (result < 0L) return Unproven
            val range = (result ushr 32).toInt()
            val start = (range ushr 8) and 255
            val length = range and 255
            val token = value.substring(start, start + length)
            return if (range and 0x10000 != 0) Variable(token) else Solid(token, result.toInt(), length != value.length)
        }
    }
}
