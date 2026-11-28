package app.smallthings.email.readerqa

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.MenuProvider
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
import app.smallthings.email.core.ui.nativeui.NativeXmlTextView
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.base.BaseActivity
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext

private const val QA_PACKAGE = "app.smallthings.email.readerqa"
private const val LAST_CAPTURE = "last_capture_id"
private const val EXTRA_FAIL_FIRST = "reader_qa_fail_first"
private const val PREF_DARK = "dark"
private const val PREF_LARGE = "large"
private const val PREF_FAIL_FIRST = "fail_first"

private fun Context.qaPreferences() = getSharedPreferences("reader_qa", Context.MODE_PRIVATE)

class ReaderQaLauncherActivity : BaseActivity() {
    private lateinit var themeControl: NativeXmlButton
    private lateinit var textScale: NativeXmlButton
    private lateinit var recovery: NativeXmlButton
    private lateinit var openInbox: NativeXmlButton

    private lateinit var captureReceipt: NativeXmlTextView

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
        captureReceipt = NativeXmlTextView(this).also {
            list.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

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

    override fun onResume() {
        super.onResume()
        val saved = qaPreferences().getString(LAST_CAPTURE, null)
        val id = saved?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val path = id?.let {
            val directory = File(cacheDir, "$CAPTURE_DIRECTORY/$it")
            File(directory, "$it.png").takeIf { png -> png.isFile && File(directory, "$it.json").isFile }?.path
        }
        captureReceipt.visibility = if (path == null) View.GONE else View.VISIBLE
        if (path != null) captureReceipt.text = getString(R.string.reader_qa_last_capture, path)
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
                inboxIntent.putExtra(EXTRA_FAIL_FIRST, failFirst)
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
    private var captureJob: Job? = null
    private var captureTitle = R.string.reader_qa_capture

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val command = View.generateViewId()
        addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                menu.add(Menu.NONE, command, Menu.NONE, captureTitle)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            }

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                if (menuItem.itemId != command) return false
                if (captureJob?.isCompleted != false && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val sourceIntent = intent
                    val failFirst = if (sourceIntent.hasExtra(EXTRA_FAIL_FIRST)) {
                        sourceIntent.getBooleanExtra(EXTRA_FAIL_FIRST, true)
                    } else {
                        null
                    }
                    captureJob = lifecycleScope.launch {
                        val saved = captureReaderWindow(
                            sourceIntent = sourceIntent,
                            failFirst = failFirst,
                            onPublished = { id -> qaPreferences().edit().putString(LAST_CAPTURE, id).apply() },
                        )
                        captureTitle = if (saved) R.string.reader_qa_capture_saved else R.string.reader_qa_capture_failed
                        invalidateMenu()
                        window.decorView.announceForAccessibility(getText(captureTitle))
                    }
                }
                return true
            }
        }, this)
    }

    override fun onPause() {
        captureJob?.cancel()
        super.onPause()
    }

    override fun attachBaseContext(baseContext: Context) {
        val fontScale = if (baseContext.qaPreferences().getBoolean(PREF_LARGE, false)) 2f else 1f
        val scaled = baseContext.createConfigurationContext(Configuration().apply { this.fontScale = fontScale })
        super.attachBaseContext(scaled)
    }
}
