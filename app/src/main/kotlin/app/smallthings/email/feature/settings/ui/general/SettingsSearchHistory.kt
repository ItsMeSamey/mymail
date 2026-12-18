package app.smallthings.email.legacy.ui.settings.general

import android.content.Context

/** Keeps the established local search-history keys; never part of account/credential backup. */
internal class SettingsSearchHistory(context: Context) {
    private val preferences = context.getSharedPreferences("preferenceSearch", Context.MODE_PRIVATE)

    private fun snapshot() = Array(preferences.getInt("history_size", 0).coerceIn(0, keys.size)) {
        preferences.getString(keys[it], null)
    }

    fun read(): List<String> = checkNotNull(SettingsSearchNative.historyV1(snapshot(), null)).asList()

    fun remember(query: String) {
        // Don't read or normalize an existing snapshot on an empty commit.
        if (query.isNotEmpty()) SettingsSearchNative.historyV1(snapshot(), query)?.let(::save)
    }

    fun clear() = save(emptyArray())

    private fun save(values: Array<String>) {
        preferences.edit().apply {
            putInt("history_size", values.size)
            keys.forEachIndexed { index, key ->
                val value = values.getOrNull(index)
                if (value == null) remove(key) else putString(key, value)
            }
        }.apply()
    }

    private companion object {
        val keys = Array(5) { "history_$it" }
    }
}
