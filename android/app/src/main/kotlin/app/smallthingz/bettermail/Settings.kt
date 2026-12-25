package app.smallthingz.bettermail

import android.content.Context
import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import smallthingz.ui.components.*
import smallthingz.ui.geometry.Size
import smallthingz.ui.input.NativeAndroidInteropHost
import smallthingz.ui.input.NativeAndroidInteropRequests
import smallthingz.ui.input.phase.NativeAndroidInteropNode
import smallthingz.ui.text.font.createFontFamilyResolver
import smallthingz.ui.unit.Density

internal class MailSettings(context: Context) {
    private val store = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    val previewLines get() = store.getInt("lines", 2).coerceIn(0, 5)
    val senderAboveSubject get() = store.getBoolean("sender", false)
    val contactPicture get() = store.getBoolean("picture", true)
    val swipe get() = store.getBoolean("swipe", true)
    val fontPercent get() = store.getInt("font", 100).coerceIn(80, 160)
    val nightMode get() = store.getInt("theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
    fun set(key: String, value: Int) = store.edit().putInt(key, value).apply()
    fun set(key: String, value: Boolean) = store.edit().putBoolean(key, value).apply()
}

internal val Context.mailSettings get() = MailSettings(this)

private class SettingsBody(context: Context) : LinearLayout(context), NativeAndroidInteropHost {
    override val nativeInteropRequests = NativeAndroidInteropRequests()
    init {
        orientation = VERTICAL
        filterTouchesWhenObscured = true
    }
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        nativeInteropRequests.request(disallowIntercept)
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }
}

internal fun MainActivity.settings() = settingsSheet(false)

private fun MainActivity.settingsSheet(display: Boolean) {
    val prefs = mailSettings
    val appearance = NativeUiAppearance.Default
    val density = Density(this)
    val resolver = createFontFamilyResolver(this)
    val colors = palette
    lateinit var sheet: NativeActionSheet
    sheet = NativeActionSheet.create(window.decorView,
        appearance.actionSheetStyle(density, resolver, colors), if (display) "Display" else "Settings", { sheet.dismiss() })
    sheet.setAnimateCloseButton(true)
    val body = SettingsBody(sheet.context)
    val input = NativeAndroidInteropNode(body, body.nativeInteropRequests)
    val cleanup = mutableListOf<AutoCloseable>()
    var changed = false
    val recipe = appearance.groupSurfaces.settingsGroup
    fun group() = recipe.create(sheet.context).also {
        recipe.bind(it, colors)
        body.addView(it, -1, -2)
    }
    fun NativeGroupLayout.row(view: View) {
        val divider = childCount > 0
        addRow(view, NativeGroupLayout.LayoutParams(-1, -2).apply { dividerTop = divider })
    }
    fun NativeGroupLayout.setting() = NativeSettingsRow(sheet.context, colors.settingsControls).also { row(it) }
    fun NativeGroupLayout.toggle(title: String, key: String, initial: Boolean) {
        val label = NativeText(sheet.context, colors.settingsControls).apply { text = title }
        lateinit var control: NativeToggleRow
        control = NativeToggleRow(sheet.context, label, null, NativeMaterialSwitchView(sheet.context, colors),
            onChanged = { value ->
                if (sheet.acceptsContentActions) {
                    prefs.set(key, value)
                    changed = true
                    control.bindToggle(value, true, colors)
                }
            })
        control.bindToggle(initial, true, colors)
        cleanup += control
        row(control)
    }
    fun NativeGroupLayout.choice(title: String, key: String, initial: Int, options: List<Int>, suffix: String = "") {
        val control = setting()
        val labels = options.map { "$it$suffix" }.toTypedArray()
        fun bind(value: Int) {
            control.bind(title, value = "$value$suffix") {
                if (sheet.acceptsContentActions) MaterialAlertDialogBuilder(this@settingsSheet)
                    .setTitle(title).setSingleChoiceItems(labels, options.indexOf(value)) { dialog, index ->
                        val selected = options[index]
                        if (selected != value) {
                            prefs.set(key, selected)
                            changed = true
                            bind(selected)
                        }
                        dialog.dismiss()
                    }.show()
            }
        }
        bind(initial)
    }
    var route: (() -> Unit)? = null
    fun open(action: () -> Unit) {
        if (sheet.acceptsContentActions) {
            sheet.requestAnimatedDismiss(onHidden = { route = action; sheet.dismiss() }, onInterrupted = {})
        }
    }
    if (display) {
        val initial = when (prefs.nightMode) {
            AppCompatDelegate.MODE_NIGHT_NO -> NativeThemeMode.LIGHT
            AppCompatDelegate.MODE_NIGHT_YES -> NativeThemeMode.DARK
            else -> NativeThemeMode.SYSTEM
        }
        lateinit var theme: NativeThemeSelector
        theme = appearance.settingsSelectors.createThemeSelectorInInsetSection(
            sheet.context, colors.settingsControls, initial, density, resolver,
            inputAllowed = { sheet.acceptsContentActions },
        ) { choice ->
            prefs.set("theme", when (choice) {
                NativeThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                NativeThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
                NativeThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            })
            theme.bind(choice, colors.settingsControls)
            changed = true
            true
        }
        body.addView(theme, -1, -2)
        with(group()) {
            choice("Preview lines", "lines", prefs.previewLines, (0..5).toList())
            choice("Message text size", "font", prefs.fontPercent, listOf(80, 90, 100, 110, 125, 140, 160), "%")
            toggle("Sender above subject", "sender", prefs.senderAboveSubject)
            toggle("Contact pictures", "picture", prefs.contactPicture)
            toggle("Swipe actions", "swipe", prefs.swipe)
        }
        cleanup += theme
    } else {
        val general = group()
        general.setting().bind("Accounts", detail = model.activeUser) { open { accounts() } }
        general.setting().bind("Sending and receiving") { open { serverSettings() } }
        general.setting().bind("Display and gestures") { open { settingsSheet(true) } }
        general.setting().bind("MCP connections") { open { connections() } }
        val storage = group()
        (storage.layoutParams as LinearLayout.LayoutParams).topMargin = dp(12)
        if (model.activeUser.isNotEmpty()) storage.setting().bind("Sync now") {
            if (sheet.acceptsContentActions && !model.busy.value) {
                model.send("refresh")
                sheet.requestAnimatedDismiss()
            }
        }
        val usage = storage.setting().apply { bind("Cached mail and images") }
        val measure = lifecycleScope.launch {
            val total = withContext(Dispatchers.IO) {
                listOf(filesDir.resolve("bettermail-v1"), cacheDir.resolve("images")).sumOf { dir ->
                    dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                }
            }
            usage.bind("Cached mail and images", value = Formatter.formatFileSize(this@settingsSheet, total))
        }
        cleanup += AutoCloseable { measure.cancel() }
    }
    sheet.setOnDismissListener {
        input.close()
        cleanup.forEach { it.close() }
        if (!isFinishing && !isChangingConfigurations && !isDestroyed) {
            if (changed) recreate() else route?.invoke()
        }
    }
    sheet.setContent(body, View(sheet.context).apply { visibility = View.GONE },
        listOf(sheet.contentContext.hit(body, listOf(input), minimumTouchTarget = Size.Zero)), scrollable = true)
    sheet.show()
}
