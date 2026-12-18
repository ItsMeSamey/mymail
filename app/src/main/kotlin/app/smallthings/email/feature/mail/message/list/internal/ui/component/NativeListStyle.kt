package app.smallthings.email.feature.mail.message.list.internal.ui.component

import android.content.Context
import kotlin.math.roundToInt

internal fun Context.listDp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()
