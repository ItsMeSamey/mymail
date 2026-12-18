package app.smallthings.email.compat.feature.widget.unread

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory

internal class UnreadWidgetRepository(
    private val context: Context,
    private val dataRetriever: UnreadWidgetDataProvider,
) {
    fun saveWidgetConfiguration(configuration: UnreadWidgetConfiguration) {
        val appWidgetId = configuration.appWidgetId
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        requireCurrentFormat(prefs)
        prefs.edit {
            putInt(PREF_VERSION_KEY, PREFS_VERSION)
            putString(PREF_PREFIX_KEY + appWidgetId, configuration.accountId.toString())
            putString(PREF_PREFIX_KEY + appWidgetId + PREF_FOLDER_ID_SUFFIX_KEY, configuration.folderId?.toString())
        }
    }

    @Suppress("ReturnCount")
    suspend fun getWidgetData(appWidgetId: Int): UnreadWidgetData? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        requireCurrentFormat(prefs)

        val accountIdRaw = prefs.getString(PREF_PREFIX_KEY + appWidgetId, null) ?: return null
        val accountId = runCatching { AccountIdFactory.of(accountIdRaw) }.getOrNull() ?: return null
        val folderId = prefs.getString(PREF_PREFIX_KEY + appWidgetId + PREF_FOLDER_ID_SUFFIX_KEY, null)?.toLongOrNull()

        val configuration = UnreadWidgetConfiguration(appWidgetId, accountId, folderId)

        return dataRetriever.loadUnreadWidgetData(configuration)
    }

    private fun requireCurrentFormat(preferences: SharedPreferences) {
        val supported = if (preferences.contains(PREF_VERSION_KEY)) {
            try {
                preferences.getInt(PREF_VERSION_KEY, -1) == PREFS_VERSION
            } catch (_: ClassCastException) {
                false
            }
        } else {
            val values = preferences.all
            // Earlier current-format saves could omit the version until the widget was first read.
            // Accept that same shape without rewriting it; unknown formats remain untouched.
            values.all { (key, value) ->
                val accountKey = key.removeSuffix(PREF_FOLDER_ID_SUFFIX_KEY)
                WIDGET_ACCOUNT_KEY.matches(accountKey) && value is String &&
                    if (key == accountKey) {
                        runCatching { AccountIdFactory.of(value) }.isSuccess
                    } else {
                        value.toLongOrNull() != null && values.containsKey(accountKey)
                    }
            }
        }
        if (!supported) throw UnsupportedUnreadWidgetFormatException()
    }

    fun deleteWidgetConfiguration(appWidgetId: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            remove(PREF_PREFIX_KEY + appWidgetId)
            remove(PREF_PREFIX_KEY + appWidgetId + PREF_FOLDER_ID_SUFFIX_KEY)
        }
    }

    companion object {
        internal const val PREFS_VERSION = 3
        internal const val PREF_VERSION_KEY = "version"

        private const val PREFS_NAME = "unread_widget_configuration.xml"

        private const val PREF_PREFIX_KEY = "unread_widget."
        private const val PREF_FOLDER_ID_SUFFIX_KEY = ".folder_id"
        private val WIDGET_ACCOUNT_KEY = Regex("unread_widget\\.\\d+")
    }
}

internal class UnsupportedUnreadWidgetFormatException : IllegalStateException("Unread widget settings use an unsupported format")

data class UnreadWidgetConfiguration(val appWidgetId: Int, val accountId: AccountId, val folderId: Long?)
