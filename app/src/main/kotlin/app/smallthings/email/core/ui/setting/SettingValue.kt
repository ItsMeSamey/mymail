package app.smallthings.email.core.ui.setting

import android.graphics.drawable.Drawable
import kotlinx.collections.immutable.ImmutableList
import app.smallthings.email.core.ui.setting.SettingValue.Select.SelectOption

/**
 * A setting that holds a value of type [T].
 */
sealed interface SettingValue<T> : Setting {
    val value: T

    /**
     * A setting that displays a text value and triggers an action when clicked.
     *
     * This setting does not require an edit view. Instead,
     * the entire setting item acts as a clickable action that can be used
     * for navigation, opening dialogs, launching pickers, or performing
     * custom actions.
     *
     * @param id The unique identifier for the setting.
     * @param title A lambda that returns the title of the setting.
     * @param description A lambda that returns the description of the setting. Default is null.
     * @param icon A lambda that returns the icon of the setting as an [Drawable]. Default is null.
     * @param value The current text value displayed by the setting.
     * @param onClick The action to invoke when the setting is clicked.
     */
    data class ActionText(
        override val id: String,
        val title: () -> String,
        val description: () -> String? = { null },
        val icon: () -> Drawable? = { null },
        override val value: String,
        val onClick: () -> Unit,
    ) : SettingValue<String>

    /**
     * A setting that holds a color value.
     *
     * This requires an edit view to select a color from the provided list of colors.
     *
     * @param id The unique identifier for the setting.
     * @param title A lambda that returns the title of the setting.
     * @param description A lambda that returns the description of the setting. Default is null.
     * @param icon A lambda that returns the icon of the setting as an [Drawable]. Default is null.
     * @param value The current color value of the setting, represented as an integer.
     */
    data class Color(
        override val id: String,
        val title: () -> String,
        val description: () -> String? = { null },
        val icon: () -> Drawable? = { null },
        override val value: Int,
        val colors: ImmutableList<Int>,
    ) : SettingValue<Int>

    /**
     * A setting that allows the user to select a single option from a list of options.
     *
     * The dropdown applies an explicitly selected option directly from the setting row.
     *
     * @param id The unique identifier for the setting.
     * @param title A lambda that returns the title of the setting.
     * @param description A lambda that returns the description of the setting. Default is null.
     * @param icon A lambda that returns the icon of the setting as an [Drawable]. Default is null.
     * @param value The currently selected option.
     * @param options The list of available options to choose from.
     */
    data class Select(
        override val id: String,
        val title: () -> String,
        val description: () -> String? = { null },
        val icon: () -> Drawable? = { null },
        override val value: SelectOption,
        val options: ImmutableList<SelectOption>,
    ) : SettingValue<SelectOption> {
        data class SelectOption(
            val id: String,
            val title: () -> String,
        )
    }
}
