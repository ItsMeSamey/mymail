package app.smallthings.email.feature.notification

import android.app.Notification

internal val NotificationLight.defaultColorInt: Int
    get() = Notification.COLOR_DEFAULT

enum class NotificationLight {
    Disabled,
    AccountColor,
    SystemDefaultColor,
    White,
    Red,
    Green,
    Blue,
    Yellow,
    Cyan,
    Magenta,
    ;

    fun toColor(accountColor: Int): Int? {
        return when (this) {
            Disabled -> null
            AccountColor -> accountColor.toArgb()
            SystemDefaultColor -> defaultColorInt
            White -> 0xFFFFFF.toArgb()
            Red -> 0xFF0000.toArgb()
            Green -> 0x00FF00.toArgb()
            Blue -> 0x0000FF.toArgb()
            Yellow -> 0xFFFF00.toArgb()
            Cyan -> 0x00FFFF.toArgb()
            Magenta -> 0xFF00FF.toArgb()
        }
    }

    internal fun Int.toArgb() = this or 0xFF000000L.toInt()
}

/**
 * Describes how a notification should behave.
 */
data class NotificationSettings(
    val isRingEnabled: Boolean = false,
    val ringtone: String? = null,
    val light: NotificationLight = NotificationLight.Disabled,
    val vibration: NotificationVibration = NotificationVibration.DEFAULT,
)

data class NotificationVibration(
    val isEnabled: Boolean,
    val pattern: VibratePattern,
    val repeatCount: Int,
) {
    val systemPattern: LongArray
        get() = getSystemPattern(pattern, repeatCount)

    companion object {
        val DEFAULT = NotificationVibration(isEnabled = false, pattern = VibratePattern.Default, repeatCount = 5)

        fun getSystemPattern(vibratePattern: VibratePattern, repeatCount: Int): LongArray {
            val selectedPattern = vibratePattern.vibrationPattern
            val repeatedPattern = LongArray(selectedPattern.size * repeatCount)
            for (n in 0 until repeatCount) {
                selectedPattern.copyInto(
                    destination = repeatedPattern,
                    destinationOffset = n * selectedPattern.size,
                    startIndex = 0,
                    endIndex = selectedPattern.size,
                )
            }

            // Do not wait before starting the vibration pattern.
            repeatedPattern[0] = 0

            return repeatedPattern
        }
    }
}

@Suppress("MagicNumber")
enum class VibratePattern(
    /**
     * These are "off, on" patterns, specified in milliseconds.
     */
    val vibrationPattern: LongArray,
) {
    Default(vibrationPattern = longArrayOf(300, 200)),
    Pattern1(vibrationPattern = longArrayOf(100, 200)),
    Pattern2(vibrationPattern = longArrayOf(100, 500)),
    Pattern3(vibrationPattern = longArrayOf(200, 200)),
    Pattern4(vibrationPattern = longArrayOf(200, 500)),
    Pattern5(vibrationPattern = longArrayOf(500, 500)),
    ;

    fun serialize(): Int = when (this) {
        Default -> 0
        Pattern1 -> 1
        Pattern2 -> 2
        Pattern3 -> 3
        Pattern4 -> 4
        Pattern5 -> 5
    }

    companion object {
        fun deserialize(value: Int): VibratePattern = when (value) {
            0 -> Default
            1 -> Pattern1
            2 -> Pattern2
            3 -> Pattern3
            4 -> Pattern4
            5 -> Pattern5
            else -> error("Unknown VibratePattern value: $value")
        }
    }
}
