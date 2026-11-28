package app.smallthings.email.readerqa

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.Process
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider
import app.smallthings.email.core.featureflag.provider.evaluator.MultiFeatureFlagProviderEvaluator
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.SplitViewMode
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.update
import app.smallthings.email.core.ui.nativeui.NativeXmlButton
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.base.BaseActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext

private const val QA_PACKAGE = "app.smallthings.email.readerqa"
private const val PREF_DARK = "dark"
private const val PREF_LARGE = "large"
private const val PREF_FAIL_FIRST = "fail_first"

private fun Context.qaPreferences() = getSharedPreferences("reader_qa", Context.MODE_PRIVATE)

class ReaderQaLauncherActivity : BaseActivity() {
    private lateinit var themeControl: NativeXmlButton
    private lateinit var textScale: NativeXmlButton
    private lateinit var recovery: NativeXmlButton
    private lateinit var openInbox: NativeXmlButton

    override fun onCreate(savedInstanceState: Bundle?) {
        assertFixture()
        super.onCreate(savedInstanceState)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        themeControl = list.addControl {
            setOption(PREF_DARK, !qaPreferences().getBoolean(PREF_DARK, false))
        }
        textScale = list.addControl {
            setOption(PREF_LARGE, !qaPreferences().getBoolean(PREF_LARGE, false))
        }
        recovery = list.addControl {
            setOption(PREF_FAIL_FIRST, !qaPreferences().getBoolean(PREF_FAIL_FIRST, true))
        }
        openInbox = list.addControl(::prepareInbox)
        openInbox.setText(R.string.reader_qa_open)
        bindOptions()

        val scroll = ScrollView(this).apply { addView(list) }
        val padding = (16 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(insets.left + padding, insets.top + padding, insets.right + padding, insets.bottom + padding)
            windowInsets
        }
        setContentView(scroll)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::openInbox.isInitialized) {
            listOf(themeControl, textScale, recovery, openInbox).forEach(NativeXmlButton::rebindAppearance)
        }
    }

    private fun LinearLayout.addControl(action: () -> Unit): NativeXmlButton =
        NativeXmlButton(this@ReaderQaLauncherActivity).also { button ->
            addView(button, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            button.setOnClickListener { action() }
        }

    private fun setOption(name: String, value: Boolean) {
        qaPreferences().edit().putBoolean(name, value).apply()
        bindOptions()
    }

    private fun bindOptions() {
        val preferences = qaPreferences()
        themeControl.setText(
            if (preferences.getBoolean(PREF_DARK, false)) R.string.reader_qa_dark else R.string.reader_qa_light,
        )
        textScale.setText(
            if (preferences.getBoolean(PREF_LARGE, false)) R.string.reader_qa_large else R.string.reader_qa_regular,
        )
        recovery.setText(
            if (preferences.getBoolean(PREF_FAIL_FIRST, true)) R.string.reader_qa_fail_once
            else R.string.reader_qa_delay_only,
        )
    }

    private fun prepareInbox() {
        val controls = listOf(themeControl, textScale, recovery, openInbox)
        controls.forEach { it.isEnabled = false }
        openInbox.setText(R.string.reader_qa_preparing)
        val failFirst = qaPreferences().getBoolean(PREF_FAIL_FIRST, true)
        val dark = qaPreferences().getBoolean(PREF_DARK, false)
        lifecycleScope.launch {
            try {
                val evaluator = GlobalContext.get().get<MultiFeatureFlagProviderEvaluator>()
                checkNotNull(withTimeoutOrNull(5_000L) {
                    evaluator.state.first { it == CatalogFeatureFlagProvider.State.Resolved }
                })
                check(evaluator.provide(GeneratedFeatureFlagKey.USE_NEW_MESSAGE_READER_CSS_STYLES).isEnabled())
                check(evaluator.provide(GeneratedFeatureFlagKey.DISABLE_FONT_SIZE_CONFIG).isEnabled())
                val inbox = withContext(Dispatchers.IO) { ReaderQaMailbox.prepare(failFirst) }
                GlobalContext.get().get<DisplayCoreSettingsPreferenceManager>().update {
                    it.copy(
                        appTheme = if (dark) AppTheme.DARK else AppTheme.LIGHT,
                        splitViewMode = SplitViewMode.NEVER,
                    )
                }
                val search = LocalMessageSearch().apply {
                    addAccountId(readerQaAccountId)
                    addAllowedFolder(inbox)
                }
                val inboxIntent = MessageHomeActivity.intentDisplaySearch(
                    context = this@ReaderQaLauncherActivity,
                    search = search,
                    noThreading = true,
                    newTask = false,
                    clearTop = false,
                ).setClass(this@ReaderQaLauncherActivity, ReaderQaHomeActivity::class.java)
                startActivity(inboxIntent)
                openInbox.setText(R.string.reader_qa_open)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                openInbox.setText(R.string.reader_qa_retry_inbox)
            } finally {
                controls.forEach { it.isEnabled = true }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun assertFixture() {
        check(BuildConfig.DEBUG && BuildConfig.BUILD_TYPE == "readerUiQa")
        check(packageName == QA_PACKAGE && Process.myUid() == applicationInfo.uid)
        check(
            Manifest.permission.INTERNET !in packageManager
                .getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions.orEmpty(),
        )
    }
}

/** The fixture enters the standard list and reader in one ordinary Android task. */
class ReaderQaHomeActivity : MessageHomeActivity() {
    override val isDrawerEnabled = false

    override fun attachBaseContext(baseContext: Context) {
        val fontScale = if (baseContext.qaPreferences().getBoolean(PREF_LARGE, false)) 2f else 1f
        val scaled = baseContext.createConfigurationContext(Configuration().apply { this.fontScale = fontScale })
        super.attachBaseContext(scaled)
    }
}
