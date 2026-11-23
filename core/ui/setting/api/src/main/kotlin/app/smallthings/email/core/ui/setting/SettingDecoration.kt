package app.smallthings.email.core.ui.setting

import android.content.Context
import android.view.View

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

    /**
     * A setting that displays a divider.
     */
    data class SectionDivider(
        override val id: String,
    ) : SettingDecoration
}
