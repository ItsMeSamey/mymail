package app.smallthings.email.legacy.ui.settings.general

import android.content.Context

/** Keeps the established local search-history keys; never part of account/credential backup. */
internal class SettingsSearchHistory(context: Context) {
    private val preferences = context.getSharedPreferences("preferenceSearch", Context.MODE_PRIVATE)

    fun read(): List<String> = (0 until preferences.getInt("history_size", 0).coerceIn(0, 5))
        .mapNotNull { preferences.getString("history_$it", null)?.takeIf(String::isNotEmpty) }

    fun remember(query: String) {
        if (query.isEmpty()) return
        val previous = read()
        if (query in previous) return
        save((listOf(query) + previous).take(5))
    }

    fun clear() = save(emptyList())

    private fun save(values: List<String>) {
        preferences.edit().apply {
            putInt("history_size", values.size)
            for (index in 0 until 5) {
                if (index < values.size) putString("history_$index", values[index]) else remove("history_$index")
            }
        }.apply()
    }
}
