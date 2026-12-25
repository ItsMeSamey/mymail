package app.smallthings.email.compat.feature.widget.unread

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.content.edit
import app.smallthings.email.android.R
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.search.legacy.SearchAccount
import app.smallthings.email.legacy.activity.AccountList
import org.koin.dsl.module

val unreadWidgetModule = module {
    single {
        UnreadWidgetRepository(
            context = get(),
            dataRetriever = get(),
        )
    }
    single {
        UnreadWidgetDataProvider(
            context = get(),
            accountManager = get(),
            messageCountsProvider = get(),
            defaultFolderProvider = get(),
            folderQueryRepository = get(),
            folderNameFormatter = get(),
            coreResourceProvider = get(),
            logger = get(),
        )
    }
    single {
        UnreadWidgetUpdateListener(
            unreadWidgetUpdater = get(),
            logger = get(),
        )
    }
}

class UnreadWidgetChooseAccountActivity : AccountList() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.unread_widget_choose_account_title)
    }

    override fun onAccountSelected(account: Any) {
        val accountUuid = when (account) {
            is SearchAccount -> account.id.toString()
            is LegacyAccount -> account.id.toString()
            else -> error("Unknown account type: $account")
        }

        val intent = Intent().apply {
            putExtra(EXTRA_ACCOUNT_UUID, accountUuid)
        }
        setResult(RESULT_OK, intent)
        finish()
    }

    companion object {
        const val EXTRA_ACCOUNT_UUID: String = "app.smallthings.email.legacy.ChooseAccount_account_uuid"
    }
}

internal class UnreadWidgetChooseAccountResultContract : ActivityResultContract<Unit, AccountId?>() {
    override fun createIntent(context: Context, input: Unit): Intent {
        return Intent(context, UnreadWidgetChooseAccountActivity::class.java)
    }

    override fun parseResult(resultCode: Int, intent: Intent?): AccountId? {
        return intent?.takeIf { resultCode == Activity.RESULT_OK }
            ?.getStringExtra(UnreadWidgetChooseAccountActivity.EXTRA_ACCOUNT_UUID)
            ?.let { accountIdRaw -> runCatching { AccountIdFactory.of(accountIdRaw) }.getOrNull() }
    }
}

data class UnreadWidgetData(
    val configuration: UnreadWidgetConfiguration,
    val title: String,
    val unreadCount: Int,
    val clickIntent: Intent,
)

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

class UnreadWidgetUpdater(
    private val context: Context,
    private val providerClass: Class<out BaseUnreadWidgetProvider>,
) {
    private val appWidgetManager = AppWidgetManager.getInstance(context)

    fun updateAll() {
        val thisWidget = ComponentName(context, providerClass)
        val widgetIds = appWidgetManager.getAppWidgetIds(thisWidget)

        if (widgetIds.isNotEmpty()) {
            updateWidgets(context, widgetIds)
        }
    }

    fun update(widgetId: Int) {
        updateWidgets(context, intArrayOf(widgetId))
    }

    private fun updateWidgets(context: Context, widgetIds: IntArray) {
        val updateIntent = Intent(context, providerClass)
        updateIntent.action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
        updateIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, widgetIds)

        context.sendBroadcast(updateIntent)
    }
}
