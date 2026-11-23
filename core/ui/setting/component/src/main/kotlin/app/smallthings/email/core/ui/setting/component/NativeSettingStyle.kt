package app.smallthings.email.core.ui.setting.component

import android.content.Context
import app.smallthings.email.core.ui.theme.api.nativePalette
import smallthingz.ui.controls.ControlPalette

/** Uses the shared palette resolver for the hosting app's selected theme. */
fun nativeSettingPalette(context: Context): ControlPalette = context.nativePalette()

fun Context.settingDp(value: Int): Int = (resources.displayMetrics.density * value + 0.5f).toInt()
