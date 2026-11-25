package app.smallthings.email.visual

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.descendants
import smallthingz.ui.text.view.ParagraphView

internal fun requireOfflineRecoveryFixture(context: Context) {
    VisualFixtureAdapter.assertIsolatedPackage(context)
    val permissions = context.packageManager
        .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
    check(Manifest.permission.INTERNET !in permissions && Manifest.permission.READ_CONTACTS !in permissions)
}

internal fun errorRecoveryVisible(view: View): Boolean =
    view.isAttachedToWindow && view.isShown && view.isLaidOut && view.getLocalVisibleRect(Rect())

internal fun errorRecoveryText(view: View): String? = when (view) {
    is TextView -> view.text?.toString()
    is ParagraphView -> view.getText().toString()
    else -> null
}

internal fun errorRecoveryLabel(root: View, text: String): View? =
    (root as? ViewGroup)?.descendants?.firstOrNull { errorRecoveryVisible(it) && errorRecoveryText(it) == text }

internal fun errorRecoveryWait(description: String, ready: () -> Boolean) {
    val end = SystemClock.uptimeMillis() + 12_000
    do {
        if (ready()) return
        SystemClock.sleep(35)
    } while (SystemClock.uptimeMillis() < end)
    error("Timed out waiting for " + description)
}

internal fun errorRecoveryTap(host: Activity, view: View) {
    val decor = host.window.decorView
    IsolatedVisualDisplay.beforeLocalInput(host, decor)
    check(view.rootView === decor && errorRecoveryVisible(view))
    val visible = Rect().also { check(view.getLocalVisibleRect(it)) }
    val origin = IntArray(2).also(decor::getLocationInWindow)
    val point = IntArray(2).also(view::getLocationInWindow)
    val x = point[0] - origin[0] + visible.exactCenterX()
    val y = point[1] - origin[1] + visible.exactCenterY()
    check(x >= 0 && x < decor.width && y >= 0 && y < decor.height)
    val down = SystemClock.uptimeMillis()
    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            check(decor.dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
    }
}

internal fun withRecoveryEditor(host: Activity, field: EditText, input: (InputConnection, EditorInfo) -> Unit) {
    IsolatedVisualDisplay.beforeLocalInput(host, host.window.decorView)
    check(field.hasFocus() && errorRecoveryVisible(field))
    val info = EditorInfo()
    val connection = checkNotNull(field.onCreateInputConnection(info))
    try {
        input(connection, info)
    } finally {
        connection.closeConnection()
    }
}
