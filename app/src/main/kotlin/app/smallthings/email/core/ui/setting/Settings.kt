package app.smallthings.email.core.ui.setting

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.View
import app.smallthings.email.core.ui.setting.SettingValue.Select.SelectOption
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * A immutable list of settings.
 */
typealias Settings = ImmutableList<Setting>

/**
 * Returns an empty list of settings.
 */
fun emptySettings(): Settings = persistentListOf()

/**
 * A setting that can be displayed in a setting screen.
 */
sealed interface Setting {
    val id: String
}

/**
 * A setting decoration could be used for enhancing the UI of a settings screen. It does not hold any value.
 *
 * Examples include section headers, dividers, or custom UI components.
 */
sealed interface SettingDecoration : Setting {

    /**
     * A setting that displays custom UI.
     */
    data class Custom(
        override val id: String,
        /** Returns true when the existing child was updated without replacing it. */
        val bindUi: ((View, Context) -> Boolean)? = null,
        val customUi: (Context) -> View,
    ) : SettingDecoration

    /**
     * A setting that displays a section header.
     */
    data class SectionHeader(
        override val id: String,
        val title: () -> String,
        val color: () -> Int? = { null },
    ) : SettingDecoration
}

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

/** Creates a native settings surface without retaining an Activity or any composition runtime. */
interface SettingViewProvider {
    fun createView(
        context: Context,
        title: String,
        settings: Settings,
        onSettingValueChange: (SettingValue<*>) -> Unit,
        onBack: () -> Unit,
        subtitle: String? = null,
        actions: List<View> = emptyList(),
    ): View

    /** Rebinds a compatible retained surface; providers may fall back to replacement. */
    fun bindView(
        existingView: View?,
        context: Context,
        title: String,
        settings: Settings,
        onSettingValueChange: (SettingValue<*>) -> Unit,
        onBack: () -> Unit,
        subtitle: String? = null,
        actions: List<View> = emptyList(),
    ): View = createView(context, title, settings, onSettingValueChange, onBack, subtitle, actions)
}
