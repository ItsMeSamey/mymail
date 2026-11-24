package app.smallthings.email.visual

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.text.style.ReplacementSpan
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inspector.WindowInspector
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.loader.app.LoaderManager
import androidx.loader.content.Loader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.legacy.activity.MessageCompose
import app.smallthings.email.legacy.mail.Address
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.compose.NativeRecipientDropdownRow
import app.smallthings.email.legacy.view.RecipientSelectView
import app.smallthings.email.legacy.view.RecipientSelectView.Recipient
import java.io.FileDescriptor
import java.io.PrintWriter
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecipientPopupCaptureTest {
    @Test
    fun exerciseOwnedRecipientPopups() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("visualCapture") == "true")
        check(args.getString("visualFixtureScope") == "isolated-demo-recipient-popups")
        check(args.getString("visualDisplayIsolation") == "private-own-focus")
        check(args.getString("visualFixture") == "compose-recipient-popups")
        check(!args.getString("visualSourceRevision").isNullOrBlank())
        val context = instrumentation.targetContext
        VisualFixtureAdapter.assertIsolatedPackage(context)
        check(context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)

        val session = HomeOverviewVisualFixtures.seed(context)
        val component = ComponentName(context, MessageCompose::class.java)
        val pm = context.packageManager
        val initial = pm.getComponentEnabledSetting(component)
        try {
            val activityInfo = pm.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
            check(!activityInfo.exported && activityInfo.applicationInfo.uid == android.os.Process.myUid())
            pm.setComponentEnabledSetting(component, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            IsolatedVisualDisplay.runIfRequested {
                val host = IsolatedVisualDisplay.startActivity(
                    Intent(context, MessageCompose::class.java)
                        .setAction(MessageCompose.ACTION_COMPOSE)
                        .putExtra(MessageCompose.EXTRA_ACCOUNT, session.accountId.toString())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                ) as MessageCompose
                val capture = WindowCapture(instrumentation, { listOf(session.accountId.toString()) }, session::assertOwnedAccountsOnly)
                var editor: RecipientSelectView? = null
                try {
                    val to = await("owned recipient editor") {
                        capture.onMain {
                            host.findViewById<RecipientSelectView>(R.id.to)
                                ?.takeIf { it.isLaidOut && it.isShown && host.window.decorView.hasWindowFocus() }
                        }
                    }
                    editor = to
                    val original = recipient(ORIGINAL)
                    val alternate = recipient(ALTERNATE)
                    val suggested = recipient(SUGGESTED)
                    val loader = SyntheticRecipientRows(to, original, alternate, suggested)
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
                        host.window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        to.setLoaderManager(loader)
                        to.isCursorVisible = false
                        check(to.requestFocus())
                        to.addRecipients(original)
                    }

                    openAlternates(host, to, capture)
                    val firstPopup = awaitPopup(host, capture, ALTERNATE)
                    capture.captureAnchoredPopup(host, firstPopup, "compose-recipient-alternates") { popup ->
                        val rows = recipientRows(popup)
                        rows.size == 3 &&
                            rows.mapNotNull { it.addressText(R.id.alternate_header_name) } == listOf(CONTACT_NAME) &&
                            rows.mapNotNull { it.addressText(R.id.alternate_address) } == listOf(ORIGINAL, ALTERNATE)
                    }
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
                        check(to.onKeyPreIme(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
                        check(to.objects.single() === original && to.addresses.single().address == ORIGINAL)
                    }
                    await("cancelled alternate popup retirement") {
                        capture.onMain { true.takeIf { !firstPopup.isAttachedToWindow } }
                    }

                    openAlternates(host, to, capture)
                    val alternatePopup = awaitPopup(host, capture, ALTERNATE)
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
                        val row = recipientRows(alternatePopup)
                            .single { it.addressText(R.id.alternate_address) == ALTERNATE }
                        check(row.findViewById<View>(R.id.alternate_container_item).performClick())
                        check(to.objects.single() === original && to.addresses.single().address == ALTERNATE)
                    }
                    await("selected alternate popup retirement") {
                        capture.onMain { true.takeIf { !alternatePopup.isAttachedToWindow } }
                    }

                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
                        to.setSelection(to.length())
                        val connection = checkNotNull(to.onCreateInputConnection(EditorInfo()))
                        try { check(connection.commitText("synthetic", 1)) } finally { connection.closeConnection() }
                    }
                    await("fixture lookup returned only the prepared suggestion") {
                        capture.onMain { true.takeIf { loader.suggestionDeliveries > 0 } }
                    }
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
                        to.showDropDown()
                    }
                    val suggestions = awaitPopup(host, capture, SUGGESTED)
                    capture.captureAnchoredPopup(host, suggestions, "compose-recipient-autocomplete") { popup ->
                        val rows = recipientRows(popup)
                        rows.size == 1 && rows.single().addressText(R.id.text1) == CONTACT_NAME &&
                            rows.single().addressText(R.id.text2) == SUGGESTED
                    }
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
                        val list = suggestions.descendants.filterIsInstance<ListView>().single()
                        val row = list.descendants.filterIsInstance<NativeRecipientDropdownRow>()
                            .single { it.addressText(R.id.text2) == SUGGESTED }
                        val position = list.getPositionForView(row)
                        check(position != ListView.INVALID_POSITION)
                        check(list.performItemClick(row, position, list.adapter.getItemId(position)))
                        check(to.objects.first() === original)
                        check(to.addresses.map { it.address } == listOf(ALTERNATE, SUGGESTED))
                        check(loader.alternateDeliveries == 2)
                    }
                    instrumentation.sendStatus(0, Bundle().apply {
                        putString("recipientPopupAssertions", "alternates-cancel-preserved,alternate-selected,suggestion-selected")
                    })
                } finally {
                    capture.onMain {
                        editor?.let { field ->
                            field.dismissDropDown()
                            field.onKeyPreIme(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
                            field.setLoaderManager(null)
                        }
                    }
                    closeSyntheticComposer(host, capture, session)
                }
            }
        } finally {
            try { session.close() } finally { pm.setComponentEnabledSetting(component, initial, PackageManager.DONT_KILL_APP) }
        }
    }

    private fun openAlternates(host: MessageCompose, editor: RecipientSelectView, capture: WindowCapture) {
        await("real measured recipient token") {
            capture.onMain {
                val layout = editor.layout ?: return@onMain null
                val text = editor.text ?: return@onMain null
                val span = text.getSpans(0, text.length, ReplacementSpan::class.java).singleOrNull() ?: return@onMain null
                val start = text.getSpanStart(span)
                val end = text.getSpanEnd(span)
                val line = layout.getLineForOffset(start)
                check(line == layout.getLineForOffset(end))
                val x = (layout.getPrimaryHorizontal(start) + layout.getPrimaryHorizontal(end)) / 2f +
                    editor.totalPaddingLeft - editor.scrollX
                val y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f +
                    editor.totalPaddingTop - editor.scrollY
                check(x in 0f..editor.width.toFloat() && y in 0f..editor.height.toFloat())
                IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
                val down = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    try {
                        event.source = InputDevice.SOURCE_TOUCHSCREEN
                        check(editor.dispatchTouchEvent(event))
                    } finally {
                        event.recycle()
                    }
                }
                true
            }
        }
    }

    private fun awaitPopup(host: MessageCompose, capture: WindowCapture, address: String): ViewGroup =
        await("owned synthetic recipient popup") {
            capture.onMain {
                val decor = host.window.decorView
                WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>().singleOrNull { popup ->
                    popup !== decor && popup.rootView === popup && popup.isAttachedToWindow && popup.isShown &&
                        popup.width > 0 && popup.height > 0 && popup.display?.displayId == decor.display?.displayId &&
                        (popup.layoutParams as? WindowManager.LayoutParams)?.token == decor.applicationWindowToken &&
                        isOwnedBy(popup.context, host) &&
                        popup.descendants.filterIsInstance<NativeRecipientDropdownRow>().any {
                            it.addressText(R.id.alternate_address) == address || it.addressText(R.id.text2) == address
                        }
                }
            }
        }

    private fun recipientRows(popup: View): List<NativeRecipientDropdownRow> =
        (popup as ViewGroup).descendants.filterIsInstance<NativeRecipientDropdownRow>().filter { it.isShown }.toList()

    private fun View.addressText(id: Int): String? =
        findViewById<TextView>(id)?.takeIf { it.isShown }?.text?.toString()

    private fun isOwnedBy(context: Context, host: MessageCompose): Boolean {
        var current = context
        val visited = mutableSetOf<Context>()
        while (current is ContextWrapper && current !== host && visited.add(current)) current = current.baseContext
        return current === host
    }

    private fun recipient(value: String) = Recipient(Address(value, CONTACT_NAME)).apply {
        cryptoStatus = RecipientSelectView.RecipientCryptoStatus.UNAVAILABLE
        check(contactLookupUri == null && photoThumbnailUri == null)
    }

    private fun <T : Any> await(description: String, read: () -> T?): T {
        val end = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < end) {
            read()?.let { return it }
            SystemClock.sleep(32)
        }
        error("Timed out waiting for $description")
    }

    /** Short-circuits only this editor's AndroidX LoaderManager, before any text or chip action. */
    private class SyntheticRecipientRows(
        private val editor: RecipientSelectView,
        private val original: Recipient,
        private val alternate: Recipient,
        private val suggested: Recipient,
    ) : LoaderManager() {
        private val loaders = mutableMapOf<Int, Loader<*>>()
        var alternateDeliveries = 0
            private set
        var suggestionDeliveries = 0
            private set

        override fun <D> initLoader(id: Int, args: Bundle?, callback: LoaderCallbacks<D>): Loader<D> =
            restartLoader(id, args, callback)

        override fun <D> restartLoader(id: Int, args: Bundle?, callback: LoaderCallbacks<D>): Loader<D> {
            check((callback as Any) === editor)
            check(id == if (args == null) 1 else 0)
            val source = Loader<D>(editor.context)
            source.registerListener(id) { _, _ -> Unit }
            loaders[id] = source
            editor.post {
                if (loaders[id] !== source || !editor.isAttachedToWindow) return@post
                val rows = if (args == null) {
                    alternateDeliveries++
                    listOf(original, alternate)
                } else {
                    suggestionDeliveries++
                    listOf(suggested)
                }
                @Suppress("UNCHECKED_CAST")
                callback.onLoadFinished(source, rows as D)
            }
            return source
        }

        override fun destroyLoader(id: Int) {
            loaders.remove(id)
        }

        @Suppress("UNCHECKED_CAST")
        override fun <D> getLoader(id: Int): Loader<D>? = loaders[id] as? Loader<D>

        override fun markForRedelivery() = Unit

        @Deprecated("AndroidX LoaderManager diagnostic")
        override fun dump(prefix: String, fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) = Unit
    }

    companion object {
        private const val CONTACT_NAME = "Synthetic Contact"
        private const val ORIGINAL = "original@example.invalid"
        private const val ALTERNATE = "alternate@example.invalid"
        private const val SUGGESTED = "suggested@example.invalid"
    }
}
