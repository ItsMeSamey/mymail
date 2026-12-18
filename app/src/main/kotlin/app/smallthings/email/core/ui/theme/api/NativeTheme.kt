package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import androidx.appcompat.R as AppCompatR
import app.smallthings.email.android.R
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop

/** Resolve the app-selected window first. Launcher surfaces supply their own mode. */
fun Context.nativeThemeIsDark(): Boolean = NativeSurfaceMaterial.isDark(this, AppCompatR.attr.isLightTheme)

@JvmOverloads
fun Context.nativeSemanticPalette(dark: Boolean = nativeThemeIsDark()): NativeSemanticPalette =
    NativeSemanticPalette.resolve(this, dark)

internal fun Context.nativePageBackground(dark: Boolean = nativeThemeIsDark()): NativeWindowBackdrop =
    NativeWindowBackdrop(NativeSurfaceMaterial.pageColor(this, dark), dark)

internal fun nativeTextStateColors(ink: Int, disabled: Int): ColorStateList = ColorStateList(
    arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_selected), intArrayOf()),
    intArrayOf(disabled, ink, ink),
)

/** Snapshot the app-selected window before a reader projection moves to its worker. */
internal fun Context.nativeReaderPalette(): NativeReaderPalette =
    NativeReaderPalette.resolve(this, nativeThemeIsDark())

fun Context.nativeOnSecondaryColor(): Int = nativeSemanticPalette().onSecondary

fun Context.nativeBackIcon(): Drawable = checkNotNull(getDrawable(R.drawable.ic_arrow_back)).mutate()

fun Context.nativeExpandMoreIcon(): Drawable = checkNotNull(getDrawable(R.drawable.ic_expand_more)).mutate()

fun Context.nativeInfoContainerColor(): Int = nativeSemanticPalette().surfaceContainerHigh

fun Context.nativeErrorColor(): Int = nativeSemanticPalette().error
