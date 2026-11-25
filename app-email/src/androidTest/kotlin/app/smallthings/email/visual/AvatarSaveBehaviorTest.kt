package app.smallthings.email.visual

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.core.content.FileProvider
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import org.junit.Test
import org.junit.runner.RunWith
import smallthingz.ui.components.NativeDropdown
import java.io.File

@RunWith(AndroidJUnit4::class)
class AvatarSaveBehaviorTest {
    @Test
    fun savedProfileAndCurrentEditorSurviveReopening() = MailBehaviorFixture.run("account-avatar-save-behavior") {
        val intent = Intent(context, AccountSettingsActivity::class.java).putExtra("accountUuid", second.toString())
        var host = launch(intent)
        fun profile() = checkNotNull(manager.findById(second)).profile
        val other = checkNotNull(manager.findById(first.accountId)).profile
        fun open(key: String): ViewGroup {
            click(host, host.window.decorView, string(key))
            return popup(host) as ViewGroup
        }
        fun visibleMonogramEditor(sheet: ViewGroup): EditText? {
            if (!sheet.hasWindowFocus()) return null
            return sheet.descendants.filterIsInstance<EditText>().singleOrNull {
                it.rootView === sheet && it.isLaidOut && visible(it)
            }
        }
        fun mode(key: String): ViewGroup {
            val decor = host.window.decorView as ViewGroup
            val type = string("account_settings_avatar_type")
            val name = string(key)
            if (capture.onMain { label(decor, type) != null }) {
                click(host, decor, type)
                tap(host, decor) {
                    decor.descendants.filterIsInstance<NativeDropdown<*>>().singleOrNull {
                        it.isFocusable && visible(it) && it.createAccessibilityNodeInfo()?.contentDescription?.toString() == name &&
                            generateSequence(it.parent as? View) { v -> v.parent as? View }.any { v -> v.accessibilityPaneTitle?.toString() == type }
                    }
                }
            } else click(host, decor, name)
            return popup(host) as ViewGroup
        }
        fun close(sheet: ViewGroup, key: String, captureId: String? = null) {
            val actionName = string(key)
            // Header close and footer Cancel share accessibility wording. Pick the visible text in the footer.
            fun actionTarget(): View? = if (captureId == null) label(sheet, actionName) else {
                sheet.descendants.firstOrNull { view -> visible(view) && text(view) == actionName }
            }
            var swipes = 0
            while (capture.onMain { actionTarget() == null } && swipes < 8) {
                val down = SystemClock.uptimeMillis()
                for (step in 0..12) {
                    val action = when (step) {
                        0 -> MotionEvent.ACTION_DOWN
                        12 -> MotionEvent.ACTION_UP
                        else -> MotionEvent.ACTION_MOVE
                    }
                    capture.onMain {
                        IsolatedVisualDisplay.beforeLocalInput(host, sheet)
                        val y = sheet.height * (0.78f - 0.4f * step / 12f)
                        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, sheet.width * 0.5f, y, 0)
                        try {
                            e.source = InputDevice.SOURCE_TOUCHSCREEN
                            check(sheet.dispatchTouchEvent(e))
                        } finally { e.recycle() }
                    }
                    if (step != 12) SystemClock.sleep(16)
                }
                swipes++
                instrumentation.waitForIdleSync()
            }
            check(capture.onMain { actionTarget() != null }) { "Avatar action unreachable after sheet scrolling" }
            if (captureId != null) capture.captureViewWindow(host, sheet, captureId)
            tap(host, sheet) { actionTarget() }
            until("closed profile editor") { capture.onMain { !sheet.isAttachedToWindow && host.window.decorView.hasWindowFocus() } }
        }
        fun reopen() {
            finish(host)
            host = launch(intent)
            until("account preview rebound") {
                capture.onMain { label(host.window.decorView, string("account_settings_avatar_preview")) != null }
            }
            check(checkNotNull(manager.findById(first.accountId)).profile == other)
        }
        val pencil = "account_settings_avatar"
        val color = "account_settings_notification_light_account_color"
        val save = "edit_identity_save"
        val cancel = "account_settings_cancel_action"
        val colorSheet = open(color)
        val original = profile().color
        val swatch = capture.onMain {
            colorSheet.descendants.mapNotNull { it.contentDescription?.toString()?.takeIf { value ->
                visible(it) && value.matches(Regex("#[A-F0-9]{6}")) && Color.parseColor(value) != original
            } }.first()
        }
        click(host, colorSheet, swatch)
        close(colorSheet, save, "avatar-color-save-visible")
        until("saved account color") { profile().color == Color.parseColor(swatch) }
        reopen()
        val checkedColor = open(color)
        until("active swatch") { capture.onMain { label(checkedColor, swatch)?.isSelected == true } }
        val alternate = capture.onMain {
            checkedColor.descendants.first { v ->
                visible(v) && v.contentDescription?.toString()?.matches(Regex("#[A-F0-9]{6}")) == true &&
                    v.contentDescription.toString() != swatch
            }.contentDescription.toString()
        }
        click(host, checkedColor, alternate)
        close(checkedColor, cancel, "avatar-color-cancel-visible")
        check(profile().color == Color.parseColor(swatch))

        val monogram = open(pencil)
        until("visible monogram editor") {
            capture.onMain {
                val editor = visibleMonogramEditor(monogram) ?: return@onMain false
                IsolatedVisualDisplay.beforeLocalInput(host, monogram)
                editor.setText("QA")
                true
            }
        }
        close(monogram, save)
        until("saved monogram") { profile().avatar.let { it.avatarType == AvatarTypeDto.MONOGRAM && it.avatarMonogram == "QA" } }
        reopen()
        val checkedMonogram = open(pencil)
        until("visible reopened monogram editor with saved value") {
            capture.onMain { visibleMonogramEditor(checkedMonogram)?.text?.toString() == "QA" }
        }
        close(checkedMonogram, cancel)

        val icon = mode("account_settings_avatar_mode_icon")
        click(host, icon, "Star")
        close(icon, save, "avatar-icon-save-visible")
        until("saved star icon") { profile().avatar.let { it.avatarType == AvatarTypeDto.ICON && it.avatarIconName == "star" } }
        reopen()
        val checkedIcon = open(pencil)
        until("selected star icon") { capture.onMain { label(checkedIcon, "Star")?.isSelected == true } }
        click(host, checkedIcon, "Person")
        close(checkedIcon, cancel, "avatar-icon-cancel-visible")
        check(profile().avatar.avatarIconName == "star")

        val image = mode("account_settings_avatar_mode_image")
        val directory = File(context.cacheDir, "captureImage")
        check(directory.isDirectory || directory.mkdir())
        val input = File.createTempFile("fixture-avatar-", ".png", directory)
        try {
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.MAGENTA)
                input.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            val authority = context.packageName + ".activity"
            val sourceProvider = checkNotNull(context.packageManager.resolveContentProvider(authority, 0))
            check(!sourceProvider.exported && sourceProvider.applicationInfo.uid == android.os.Process.myUid())
            val source = FileProvider.getUriForFile(context, authority, input)
            check(source.scheme == "content" && source.authority == authority && context.contentResolver.getType(source) == "image/png")
            check(context.contentResolver.openInputStream(source)?.use { it.readBytes() }?.contentEquals(input.readBytes()) == true)
            var intercepted = false
            val monitor = object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                    check(intent.action == Intent.ACTION_OPEN_DOCUMENT)
                    check(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toSet() == setOf("image/jpeg", "image/png"))
                    intercepted = true
                    return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(source))
                }
            }
            instrumentation.addMonitor(monitor)
            try { click(host, image, string("account_settings_general_avatar_image_select")) }
            finally { instrumentation.removeMonitor(monitor) }
            check(intercepted)
            close(image, save)
            until("saved account image") { profile().avatar.let { it.avatarType == AvatarTypeDto.IMAGE && it.avatarImageUri != null } }
            val stored = Uri.parse(checkNotNull(profile().avatar.avatarImageUri))
            val output = File(checkNotNull(stored.path)).canonicalFile
            check(output.toPath().startsWith(context.filesDir.canonicalFile.toPath()) && output.name.startsWith(second.toString() + "-"))
            check(output.readBytes().contentEquals(input.readBytes()))
            reopen()
            val checkedImage = open(pencil)
            check(capture.onMain { label(checkedImage, string("account_settings_general_avatar_image_select")) != null })
            close(checkedImage, cancel)
        } finally { check(input.delete()) }
    }
}
