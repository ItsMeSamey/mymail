package app.smallthings.email.core.ui.setting.component

import android.content.Context

fun Context.settingDp(value: Int): Int = (resources.displayMetrics.density * value + 0.5f).toInt()
