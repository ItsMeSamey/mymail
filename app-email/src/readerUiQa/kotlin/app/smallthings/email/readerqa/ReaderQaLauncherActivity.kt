package app.smallthings.email.readerqa

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.view.Display
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.android.R
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.common.view.ReaderHandlerQaTiming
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
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.activity.compose.MessageActions
import app.smallthings.email.legacy.ui.R as LegacyUiR
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.messagelist.MessageListFragmentBridgeContract
import app.smallthings.email.legacy.ui.messageview.ReaderPagerQaTiming
import app.smallthings.email.legacy.ui.messageview.ReaderPressPreparationQa
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import java.io.File
import java.io.FileDescriptor
import java.io.PrintWriter
import java.lang.ref.WeakReference
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.context.GlobalContext

private const val LAST_CAPTURE = "last_capture_id"
private const val EXTRA_FAIL_FIRST = "reader_qa_fail_first"
private const val EXTRA_ARCHIVE = "readerQaOwnedArchiveId"
private const val EXTRA_HANDLER_INBOX = "reader_qa_handler_inbox"
private const val HANDLER_BUDGET_NANOS = 5_000_000_000L
private const val ARM_BUDGET_NANOS = 30_000_000_000L
private const val PREF_DARK = "dark"
private const val PREF_LARGE = "large"
private const val PREF_FAIL_FIRST = "fail_first"

private fun Context.qaPreferences() = getSharedPreferences("reader_qa", Context.MODE_PRIVATE)

class ReaderQaLauncherActivity : BaseActivity() {
    private val windowDiagnostic = ReaderQaWindowDiagnostic()

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) windowDiagnostic.cancel()
        super.onWindowFocusChanged(hasFocus)
    }

    override fun dump(prefix: String, fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {
        val handled = windowDiagnostic.handle(this, args, writer) { qaPreferences().getBoolean(PREF_FAIL_FIRST, true) }
        if (!handled) super.dump(prefix, fd, writer, args)
    }

    override fun onPause() {
        windowDiagnostic.cancel()
        super.onPause()
    }

    private lateinit var themeControl: NativeXmlButton
    private lateinit var textScale: NativeXmlButton
    private lateinit var recovery: NativeXmlButton
    private lateinit var openInbox: NativeXmlButton
    private lateinit var openArchive: NativeXmlButton
    private var openSettings: NativeXmlButton? = null
    private var openCompose: NativeXmlButton? = null
    private var preparedAccount = false
    private var openingValidationRoute = false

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
        openInbox = list.addControl { prepareFolder(archive = false) }
        openInbox.setText(R.string.reader_qa_open)
        openArchive = list.addControl { prepareFolder(archive = true) }
        openArchive.setText(R.string.reader_qa_open_archive)
        if (packageName == READER_QA_VALIDATION_PACKAGE) {
            openSettings = list.addControl { openValidationRoute { SettingsActivity.launch(this) } }.apply {
                setText(R.string.reader_qa_open_settings)
            }
            openCompose = list.addControl { openValidationRoute(::launchValidationCompose) }.apply {
                setText(R.string.reader_qa_open_compose)
            }
            updateValidationButtons()
        }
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
            listOf(themeControl, textScale, recovery, openInbox, openArchive).forEach(NativeXmlButton::rebindAppearance)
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

    private fun prepareFolder(archive: Boolean) {
        if (openingValidationRoute) return
        val button = if (archive) openArchive else openInbox
        val controls = listOfNotNull(themeControl, textScale, recovery, openInbox, openArchive, openSettings, openCompose)
        controls.forEach { it.isEnabled = false }
        button.setText(if (archive) R.string.reader_qa_preparing_archive else R.string.reader_qa_preparing)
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
                val folder = withContext(Dispatchers.IO) { ReaderQaMailbox.prepare(failFirst, archive) }
                if (packageName == READER_QA_VALIDATION_PACKAGE) preparedAccount = true
                GlobalContext.get().get<DisplayCoreSettingsPreferenceManager>().update {
                    it.copy(
                        appTheme = if (dark) AppTheme.DARK else AppTheme.LIGHT,
                        splitViewMode = SplitViewMode.NEVER,
                    )
                }
                val search = LocalMessageSearch().apply {
                    addAccountId(readerQaAccountId)
                    addAllowedFolder(folder)
                }
                val inboxIntent = MessageHomeActivity.intentDisplaySearch(
                    context = this@ReaderQaLauncherActivity,
                    search = search,
                    noThreading = true,
                    newTask = false,
                    clearTop = false,
                ).setClass(this@ReaderQaLauncherActivity, ReaderQaHomeActivity::class.java)
                inboxIntent.putExtra(EXTRA_FAIL_FIRST, failFirst)
                inboxIntent.putExtra(if (archive) EXTRA_ARCHIVE else EXTRA_HANDLER_INBOX, folder)
                startActivity(inboxIntent)
                button.setText(if (archive) R.string.reader_qa_open_archive else R.string.reader_qa_open)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                button.setText(if (archive) R.string.reader_qa_retry_archive else R.string.reader_qa_retry_inbox)
            } finally {
                controls.forEach { it.isEnabled = true }
                updateValidationButtons()
            }
        }
    }

    private fun updateValidationButtons() {
        val available = preparedAccount && !openingValidationRoute
        openSettings?.isEnabled = available
        openCompose?.isEnabled = available
    }

    private fun openValidationRoute(action: () -> Unit) {
        if (packageName != READER_QA_VALIDATION_PACKAGE || !preparedAccount || openingValidationRoute ||
            !openInbox.isEnabled || !hasWindowFocus()
        ) return
        openingValidationRoute = true
        updateValidationButtons()
        lifecycleScope.launch {
            try {
                preparedAccount = withContext(Dispatchers.IO) { ReaderQaMailbox.hasPreparedAccount() }
                if (!preparedAccount || !hasWindowFocus() || isFinishing || isDestroyed ||
                    !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                ) return@launch
                assertFixture()
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                preparedAccount = false
                openInbox.setText(R.string.reader_qa_retry_inbox)
            } finally {
                openingValidationRoute = false
                updateValidationButtons()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun launchValidationCompose() {
        check(packageName == READER_QA_VALIDATION_PACKAGE)
        val component = ComponentName(this, MessageCompose::class.java)
        val info = packageManager.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
        check(info.packageName == packageName && info.applicationInfo.uid == Process.myUid() && !info.exported)
        val enabled = packageManager.getComponentEnabledSetting(component)
        if (enabled != PackageManager.COMPONENT_ENABLED_STATE_ENABLED &&
            (enabled != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT || !info.enabled)
        ) {
            packageManager.setComponentEnabledSetting(
                component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP,
            )
        }
        MessageActions.actionCompose(this, readerQaAccountId)
    }

    @Suppress("DEPRECATION")
    private fun assertFixture() {
        check(BuildConfig.DEBUG && BuildConfig.BUILD_TYPE == "readerUiQa")
        check(packageName == BuildConfig.READER_QA_PACKAGE && Process.myUid() == applicationInfo.uid)
        check(
            Manifest.permission.INTERNET !in packageManager
                .getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions.orEmpty(),
        )
    }
}

/** The fixture enters the standard list and reader in one ordinary Android task. */
class ReaderQaHomeActivity : MessageHomeActivity() {
    private val windowDiagnostic = ReaderQaWindowDiagnostic()
    private val paintProbe = ReaderQaPaintProbe()

    private enum class FullFixture(val label: String, val uid: String) {
        PLAIN("plain", "reader-qa-plain"),
        HTML("html", "reader-qa-html"),
    }

    private enum class BindingFailure { ARM_EXPIRED, INTERRUPTED, WRONG_FIXTURE, HANDLER_THROWN }

    private class HandlerAttempt(
        val id: UUID,
        val fixture: FullFixture,
        val expected: MessageReference,
        window: IBinder,
        val armedNanos: Long,
        val capturePreCommit: Boolean,
    ) {
        val preparation = if (capturePreCommit) ReaderPressPreparationQa(expected, window) else null
        var ownsPreparation = false
        val window = WeakReference(window)
        var enteredNanos: Long? = null
        var failure: BindingFailure? = null
        var timing: ReaderHandlerQaTiming? = null
        var terminalRead = false
        val pending: Boolean get() = failure == null && timing?.result == null
    }

    private var handlerAttempt: HandlerAttempt? = null

    private class PagerAttempt(val id: UUID, val label: String, val timing: ReaderPagerQaTiming) {
        var terminalLine: String? = null
    }

    private var pagerAttempt: PagerAttempt? = null

    private fun timingSlotAvailable() = !paintProbe.reserved && handlerAttempt?.terminalRead != false && (pagerAttempt == null || pagerAttempt?.terminalLine != null)

    private fun handlePagerTimingDump(verb: String, argument: String, writer: PrintWriter) {
        if (verb == "reader-qa-swipe-status") {
            val attempt = pagerAttempt
            if (attempt != null && attempt.id.toString() == argument) writePagerStatus(attempt, writer)
            else writer.println("Reader QA swipe unknown")
            return
        }
        val from = when (argument) {
            "plain-to-html" -> FullFixture.PLAIN
            "html-to-plain" -> FullFixture.HTML
            else -> null
        }
        val inbox = fixtureInboxId
        val token = ownedTimingWindow()
        if (from == null || inbox <= 0 || token == null || !timingSlotAvailable()) {
            writer.println("Reader QA swipe unavailable")
            return
        }
        val to = if (from == FullFixture.PLAIN) FullFixture.HTML else FullFixture.PLAIN
        val timing = ReaderPagerQaTiming(
            MessageReference(readerQaAccountId, inbox, from.uid), MessageReference(readerQaAccountId, inbox, to.uid),
            System.nanoTime(), ARM_BUDGET_NANOS, HANDLER_BUDGET_NANOS, token,
        )
        if (!armReaderPagerQa(timing)) {
            writer.println("Reader QA swipe unavailable")
            return
        }
        val attempt = PagerAttempt(UUID.randomUUID(), argument, timing)
        handlerAttempt = null
        pagerAttempt = attempt
        writer.println("Reader QA swipe ${attempt.id} ${attempt.label} ARMED")
    }

    private fun writePagerStatus(attempt: PagerAttempt, writer: PrintWriter) {
        attempt.terminalLine?.let {
            writer.println(it)
            return
        }
        val timing = attempt.timing
        timing.expire(System.nanoTime())
        val result = timing.resultForStatus(ownsReaderPagerQaStatus(timing))
        val failure = timing.failure
        val prefix = "Reader QA swipe ${attempt.id} ${attempt.label}"
        val terminal = when {
            failure != null -> "$prefix UNKNOWN $failure"
            result is ReaderHandlerQaTiming.Result.Qualified -> {
                val release = checkNotNull(timing.confirmedRelease())
                "$prefix QUALIFIED existing=${result.existingDocumentConfirmed} " +
                    "selectedDuringUp=${release.selectedDuringDispatch} selectionNanos=${release.selectionDelayNanos} " +
                    fenceTimes(result, release.nanos) + timing.preparationReceipt(result.existingDocumentConfirmed)
            }
            result is ReaderHandlerQaTiming.Result.Unknown -> "$prefix UNKNOWN ${result.reason}"
            else -> null
        }
        if (terminal == null) {
            writer.println("$prefix ${if (timing.selectedTiming == null) "ARMED" else "PENDING"}")
        } else {
            attempt.terminalLine = terminal
            retireReaderPagerQa(timing)
            writer.println(terminal)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) {
            paintProbe.cancel()
            windowDiagnostic.cancel()
            interruptHandlerArm()
        }
        super.onWindowFocusChanged(hasFocus)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        paintProbe.cancel()
        interruptHandlerArm()
        super.onConfigurationChanged(newConfig)
    }

    override fun dump(prefix: String, fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {
        if (paintProbe.handle(this, args, writer) {
                timingSlotAvailable() && captureJob?.isCompleted != false && !windowDiagnostic.busy
            }) return
        if (args?.firstOrNull() == "reader-qa-window" &&
            (Looper.myLooper() !== Looper.getMainLooper() || paintProbe.reserved)) {
            writer.println("Reader QA window unavailable")
            return
        }
        if (handleReaderTimingDump(args, writer)) return
        val handled = windowDiagnostic.handle(this, args, writer) {
            intent?.takeIf { it.hasExtra(EXTRA_FAIL_FIRST) }?.getBooleanExtra(EXTRA_FAIL_FIRST, false)
        }
        if (!handled) super.dump(prefix, fd, writer, args)
    }

    override fun openMessage(messageReference: MessageReference) {
        val attempt = handlerAttempt
        if (attempt == null || attempt.enteredNanos != null || attempt.failure != null) {
            super.openMessage(messageReference)
            return
        }
        val entered = System.nanoTime()
        attempt.enteredNanos = entered
        val token = runCatching { ownedHandlerInboxWindow() }.getOrNull()
        attempt.failure = when {
            entered - attempt.armedNanos > ARM_BUDGET_NANOS -> BindingFailure.ARM_EXPIRED
            token == null || token !== attempt.window.get() -> BindingFailure.INTERRUPTED
            messageReference != attempt.expected -> BindingFailure.WRONG_FIXTURE
            else -> null
        }
        if (attempt.failure != null || token == null) {
            bindReaderPressPreparationForQa(null)
            super.openMessage(messageReference)
            return
        }
        attempt.ownsPreparation = attempt.preparation?.let(::ownsReaderPressPreparationForQa) == true
        val timing = ReaderHandlerQaTiming(attempt.expected, entered, HANDLER_BUDGET_NANOS, token, attempt.capturePreCommit)
        attempt.timing = timing
        var returned = false
        try {
            withReaderHandlerTimingForQa(timing) { super.openMessage(messageReference) }
            returned = true
        } finally {
            bindReaderPressPreparationForQa(null)
            if (!returned) {
                attempt.failure = BindingFailure.HANDLER_THROWN
                timing.invalidate(ReaderHandlerQaTiming.Reason.INTERRUPTED)
            }
        }
    }

    private fun ownedHandlerInboxWindow(): IBinder? =
        ownedTimingWindow()?.takeIf { ownedFixtureInboxPage(window.decorView, it) != null }

    private fun ownedTimingWindow(): IBinder? {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || isFinishing || isDestroyed ||
            !hasWindowFocus() || window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        ) return null
        val decor = window.decorView
        val token = decor.windowToken ?: return null
        return token.takeIf {
            decor.isAttachedToWindow && decor.hasWindowFocus() && decor.display?.displayId == Display.DEFAULT_DISPLAY
        }
    }

    internal val fixtureInboxId: Long
        get() = intent?.getLongExtra(EXTRA_HANDLER_INBOX, -1) ?: -1

    internal val fixtureArchiveId: Long
        get() = intent?.getLongExtra(EXTRA_ARCHIVE, -1) ?: -1

    internal fun ownedFixtureInboxPage(decor: View, token: IBinder): View? =
        if (fixtureArchiveId > 0) null else ownedFixtureFolderPage(decor, token, fixtureInboxId)

    internal fun ownedFixtureFolderPage(decor: View, token: IBinder, folderId: Long): View? {
        val owner = supportFragmentManager.findFragmentById(LegacyUiR.id.message_list_container) ?: return null
        val list = owner as? MessageListFragmentBridgeContract ?: return null
        if (!owner.isResumed || !list.isActive || !list.isSearchViewCollapsed() || folderId <= 0) return null
        val search = list.localSearch
        if (search.isManualSearch || search.accountIds.singleOrNull() != readerQaAccountId ||
            search.folderIds.singleOrNull() != folderId
        ) return null
        return owner.view?.takeIf {
            it.id == LegacyUiR.id.message_list_coordinator && it.isAttachedToWindow && it.isShown &&
                it.isLaidOut && !it.isLayoutRequested && it.rootView === decor && it.windowToken === token
        }
    }

    private fun interruptHandlerArm() {
        bindReaderPressPreparationForQa(null)
        pagerAttempt?.timing?.let { timing ->
            timing.fail(ReaderPagerQaTiming.Failure.INTERRUPTED)
            retireReaderPagerQa(timing)
        }
        handlerAttempt?.takeIf { it.enteredNanos == null && it.failure == null }?.failure = BindingFailure.INTERRUPTED
        // MessageHomeActivity retires an entered timing on the same lifecycle transitions.
    }

    private fun handleReaderTimingDump(args: Array<out String>?, writer: PrintWriter): Boolean {
        val verb = args?.firstOrNull() ?: return false
        val swipeVerb = verb == "reader-qa-swipe-arm" || verb == "reader-qa-swipe-status"
        val capturePreCommit = verb == "reader-qa-handler-phase-arm"
        if (!swipeVerb && !capturePreCommit && verb != "reader-qa-handler-arm" && verb != "reader-qa-handler-status") return false
        if (Looper.myLooper() != Looper.getMainLooper() || !BuildConfig.DEBUG || BuildConfig.BUILD_TYPE != "readerUiQa" ||
            packageName != BuildConfig.READER_QA_PACKAGE || Process.myUid() != applicationInfo.uid || args.size != 2
        ) {
            writer.println(if (swipeVerb) "Reader QA swipe unavailable" else "Reader QA handler unavailable")
            return true
        }
        if (swipeVerb) {
            handlePagerTimingDump(verb, args[1], writer)
            return true
        }
        if (verb == "reader-qa-handler-status") {
            val attempt = handlerAttempt
            if (attempt == null || attempt.id.toString() != args[1]) {
                writer.println("Reader QA handler unknown")
            } else {
                writeHandlerStatus(attempt, writer)
            }
            return true
        }
        val fixture = FullFixture.entries.singleOrNull { it.label == args[1] }
        val inboxId = fixtureInboxId
        val token = runCatching { ownedHandlerInboxWindow() }.getOrNull()
        if (fixture == null || inboxId <= 0 || token == null || !timingSlotAvailable()) {
            writer.println("Reader QA handler unavailable")
            return true
        }
        val expected = MessageReference(readerQaAccountId, inboxId, fixture.uid)
        val attempt = HandlerAttempt(UUID.randomUUID(), fixture, expected, token, System.nanoTime(), capturePreCommit)
        pagerAttempt = null
        handlerAttempt = attempt
        bindReaderPressPreparationForQa(attempt.preparation)
        writer.println("Reader QA handler ${attempt.id} ${fixture.label} ARMED")
        return true
    }

    private fun writeHandlerStatus(attempt: HandlerAttempt, writer: PrintWriter) {
        val timing = attempt.timing
        if (attempt.pending) {
            val now = System.nanoTime()
            val entered = attempt.enteredNanos
            if (entered == null && now - attempt.armedNanos > ARM_BUDGET_NANOS) {
                attempt.failure = BindingFailure.ARM_EXPIRED
                bindReaderPressPreparationForQa(null)
            } else if (entered != null && now - entered > HANDLER_BUDGET_NANOS) {
                timing?.invalidate(ReaderHandlerQaTiming.Reason.DEADLINE)
            }
        }
        val prefix = "Reader QA handler ${attempt.id} ${attempt.fixture.label}"
        if (attempt.failure != null || timing?.result != null) attempt.terminalRead = true
        attempt.failure?.let { failure ->
            writer.println("$prefix UNKNOWN $failure")
            return
        }
        when (val result = timing?.result) {
            is ReaderHandlerQaTiming.Result.Qualified -> writer.println(
                "$prefix QUALIFIED existing=${result.existingDocumentConfirmed} " + fenceTimes(result) +
                    (if (attempt.capturePreCommit) phases(result) else "") +
                    (if (attempt.ownsPreparation) {
                        attempt.preparation?.receipt(result.preCommit?.press, result.existingDocumentConfirmed).orEmpty()
                    } else ""),
            )
            is ReaderHandlerQaTiming.Result.Unknown -> writer.println("$prefix UNKNOWN ${result.reason}")
            null -> writer.println("$prefix ${if (attempt.enteredNanos == null) "ARMED" else "PENDING"}")
        }
    }

    private fun fenceTimes(result: ReaderHandlerQaTiming.Result.Qualified, origin: Long = result.handlerNanos) =
        "commitNanos=${result.commitNanos - origin} " +
            "arrivalNanos=${result.fenceArrivalNanos - origin} " +
            "acceptedNanos=${result.acceptedFenceNanos - origin}"

    private fun phases(result: ReaderHandlerQaTiming.Result.Qualified): String {
        val phase = result.preCommit ?: return " precommit=UNKNOWN"
        val base = result.handlerNanos
        val start = phase.submitEnteredNanos?.let { it - base } ?: "unknown"
        val end = phase.submitReturnedNanos?.let { it - base } ?: "unknown"
        val prefix = " precommit=${phase.submitState} deliveryNanos=${phase.sourceNanos - base} " +
            "submitEnteredNanos=$start submitReturnedNanos=$end press=${phase.press ?: "unknown"} pressMatch=unmeasured"
        val fence = phase.fenceRequest ?: return "$prefix fenceRequestNanos=unknown"
        return "$prefix fenceRequestNanos=${fence.nanos - base} visibility=${fence.visibility} " +
            "shown=${fence.shown} stableLayout=${fence.stableLayout} positiveSize=${fence.positiveSize} nativeCover=${fence.nativeCover}"
    }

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
                if (!paintProbe.reserved && captureJob?.isCompleted != false && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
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
        paintProbe.cancel()
        windowDiagnostic.cancel()
        interruptHandlerArm()
        captureJob?.cancel()
        super.onPause()
    }

    override fun attachBaseContext(baseContext: Context) {
        val fontScale = if (baseContext.qaPreferences().getBoolean(PREF_LARGE, false)) 2f else 1f
        val scaled = baseContext.createConfigurationContext(Configuration().apply { this.fontScale = fontScale })
        super.attachBaseContext(scaled)
    }
}
