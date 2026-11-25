package app.smallthings.email.visual

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.TypedValue
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.ui.theme.api.reverbUiEnvironment
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.settings.account.AccountNameDialogFragment
import app.smallthings.email.legacy.ui.settings.account.AccountNamePreference
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsFragment
import java.io.File
import org.json.JSONObject
import org.koin.core.context.GlobalContext
import smallthingz.ui.components.NativeActionSheet
import smallthingz.ui.components.NativeStandardIconButtonView
import smallthingz.ui.components.NativePopupMenu
import smallthingz.ui.text.view.ParagraphView

/** Extra captures after the real, stored theme selection and its timing sample have completed. */
internal object ThemeMailSurfaces {
    val requested: Boolean get() =
        InstrumentationRegistry.getArguments().getString("visualThemeMailSurfaces") == "true"

    fun sortMenu(home: MessageHomeActivity, capture: WindowCapture, mode: AppTheme) {
        val decor = home.window.decorView
        val menuLabel = home.getString(R.string.sort_by)
        waitFor("visible inbox sort action") { capture.onMain {
            home.findViewById<View>(R.id.set_sort)?.takeIf { it.isShown && it.isLaidOut && decor.hasWindowFocus() }
        } }
        HomeControlsInteractionTest().clickLabel(home, decor, menuLabel, capture)
        val popup = waitFor("owned sort menu") { capture.onMain {
            IsolatedVisualDisplay.checkActivity(home)
            WindowInspector.getGlobalWindowViews().filterIsInstance<NativePopupMenu<*>>().singleOrNull {
                it.isShown && it.isAttachedToWindow && it.hasWindowFocus() &&
                    it.display?.displayId == home.display?.displayId &&
                    it.context.packageName == home.packageName &&
                    it.descendants.filterIsInstance<ParagraphView>().any { row ->
                        row.isShown && row.getText().toString() == home.getString(R.string.sort_by_subject)
                    }
            }
        } }
        observe(home, popup, capture, mode, "sort")
        val menuImage = capture.captureViewWindow(home, popup, "sort-menu-theme-" + mode.name.lowercase())
        recordPaint(home, popup, capture, mode, "sort", menuImage)
        back(home, popup, capture)
        waitFor("sort menu closed without selection") { capture.onMain {
            true.takeIf { !popup.isAttachedToWindow && decor.hasWindowFocus() }
        } }
    }

    fun accountSheet(session: HomeOverviewVisualFixtures.Session, capture: WindowCapture, mode: AppTheme) {
        session.assertOwnedAccountsOnly()
        val ins = InstrumentationRegistry.getInstrumentation()
        val manager = GlobalContext.get().get<LegacyAccountManager>()
        fun name() = checkNotNull(manager.findById(session.accountId)).profile.name
        val original = name()
        val host = IsolatedVisualDisplay.startActivity(
            Intent(ins.targetContext, AccountSettingsActivity::class.java)
                .putExtra("accountUuid", session.accountId.toString()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as AccountSettingsActivity
        val preference = waitFor("owned account name") { capture.onMain {
            IsolatedVisualDisplay.checkActivity(host)
            host.supportFragmentManager.fragments.filterIsInstance<AccountSettingsFragment>().singleOrNull { it.isResumed }
                ?.findPreference<AccountNamePreference>("account_description")
                ?.takeIf { it.isEnabled && host.window.decorView.hasWindowFocus() }
        } }
        capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
            preference.performClick()
        }
        val sheet = waitFor("focused account name sheet") { capture.onMain {
            val dialog = host.supportFragmentManager.fragments.filterIsInstance<AccountNameDialogFragment>().singleOrNull()?.dialog
                as? NativeActionSheet
            dialog?.takeIf { it.isShowing && it.hasCurrentWindowFocus && it.acceptsContentActions &&
                it.window?.decorView?.findViewById<EditText>(android.R.id.edit)?.text?.toString() == original }
        } }
        val decor = checkNotNull(sheet.window).decorView
        observe(host, decor, capture, mode, "account-name")
        // Keep the live editor untouched during the idle observation. Only the still capture omits its blinking caret.
        val (editor, cursorWasVisible) = capture.onMain {
            IsolatedVisualDisplay.checkActivity(host)
            check(sheet.hasCurrentWindowFocus && decor === sheet.window?.decorView)
            val edit = checkNotNull(decor.findViewById<EditText>(android.R.id.edit))
            check(edit.isAttachedToWindow && edit.text.toString() == original)
            val previous = edit.isCursorVisible
            edit.isCursorVisible = false
            edit to previous
        }
        try {
            val sheetImage = capture.captureDialog(host, sheet, "account-name-theme-" + mode.name.lowercase())
            recordPaint(host, decor, capture, mode, "account-name", sheetImage)
        } finally {
            capture.onMain { editor.isCursorVisible = cursorWasVisible }
        }
        capture.onMain {
            IsolatedVisualDisplay.beforeLocalInput(host, decor)
            val header = (decor as android.view.ViewGroup).descendants.filterIsInstance<NativeStandardIconButtonView>()
                .single { it.isShown }.descendants.single { it.hasOnClickListeners() && it.isShown }
            check(header.performClick())
        }
        waitFor("account name editor dismissed") { capture.onMain {
            true.takeIf { !sheet.isShowing && host.window.decorView.hasWindowFocus() }
        } }
        check(name() == original)
        capture.onMain { IsolatedVisualDisplay.checkActivity(host); host.finish() }
        waitFor("account settings destruction") { capture.onMain { true.takeIf { host.isDestroyed } } }
        session.assertOwnedAccountsOnly()
    }

    private fun recordPaint(host: Activity, decor: View, capture: WindowCapture, mode: AppTheme, surface: String, image: File) {
        val info = capture.onMain {
            IsolatedVisualDisplay.checkActivity(host)
            check(decor.isAttachedToWindow && decor.isShown && decor.hasWindowFocus() &&
                decor.display?.displayId == host.display?.displayId && decor.context.packageName == host.packageName)
            fun style(view: View): JSONObject {
                fun flag(id: Int): Any {
                    val value = TypedValue()
                    return if (view.context.theme.resolveAttribute(id, value, true) && value.type == TypedValue.TYPE_INT_BOOLEAN)
                        value.data != 0 else JSONObject.NULL
                }
                val ui = view.context.reverbUiEnvironment()
                check(ui.darkTheme == (mode == AppTheme.DARK))
                return JSONObject().put("viewAllowsForceDark", view.isForceDarkAllowed)
                    .put("hardwareAccelerated", view.isHardwareAccelerated)
                    .put("themeAllowsForceDark", flag(android.R.attr.forceDarkAllowed))
                    .put("androidIsLightTheme", flag(android.R.attr.isLightTheme))
                    .put("appCompatIsLightTheme", flag(androidx.appcompat.R.attr.isLightTheme))
                    .put("surfaceContainerHigh", ui.colors.surfaceContainerHigh).put("ink", ui.colors.ink)
            }
            JSONObject().put("mode", mode.name).put("surface", surface)
                .put("ownerStyle", style(host.window.decorView)).put("windowStyle", style(decor))
        }
        val bitmap = checkNotNull(BitmapFactory.decodeFile(image.absolutePath))
        try {
            // Blank header space on the sheet and trailing row space on the menu in this 360dp fixture.
            val x = bitmap.width * 7 / 10
            val y = bitmap.height * (if (surface == "sort") 4 else 6) / 10
            val color = bitmap.getPixel(x, y)
            val uniform = (-2..2).all { dx -> (-2..2).all { dy -> bitmap.getPixel(x + dx, y + dy) == color } }
            info.put("png", image.name).put("x", x).put("y", y).put("argb", color).put("uniform5x5", uniform)
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("emailWindowPaint", info.toString()) })
        } finally { bitmap.recycle() }
    }

    private fun back(host: Activity, decor: View, capture: WindowCapture) = capture.onMain {
        IsolatedVisualDisplay.beforeLocalInput(host, decor)
        check(decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        check(decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
    }

    private fun observe(host: Activity, decor: View, capture: WindowCapture, mode: AppTheme, surface: String) {
        val dark = mode == AppTheme.DARK
        check(dark || mode == AppTheme.LIGHT)
        fun verify() {
            IsolatedVisualDisplay.checkActivity(host)
            check(decor.isAttachedToWindow && decor.isShown && decor.hasWindowFocus())
            check(host.display?.displayId == decor.display?.displayId && decor.context.packageName == host.packageName)
            check(host.reverbUiEnvironment().darkTheme == dark && decor.context.reverbUiEnvironment().darkTheme == dark)
        }
        SystemClock.sleep(400)
        var draws = 0
        var start = 0L
        val duration = 750_000_000L
        val observer = ViewTreeObserver.OnDrawListener {
            if (System.nanoTime() - start in 0L until duration) draws++
        }
        capture.onMain {
            verify()
            start = System.nanoTime()
            decor.viewTreeObserver.addOnDrawListener(observer)
        }
        try {
            SystemClock.sleep(751)
        } finally {
            capture.onMain {
                if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnDrawListener(observer)
            }
        }
        capture.onMain { verify() }
        val report = JSONObject().put("mode", mode.name).put("surface", surface)
            .put("intervalNs", duration).put("attachedWindowDraws", draws)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("emailThemeMailSurface", report.toString())
        })
    }

    private fun <T : Any> waitFor(label: String, probe: () -> T?): T {
        val deadline = SystemClock.uptimeMillis() + 12_000
        do {
            probe()?.let { return it }
            SystemClock.sleep(25)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Timed out waiting for " + label)
    }
}
