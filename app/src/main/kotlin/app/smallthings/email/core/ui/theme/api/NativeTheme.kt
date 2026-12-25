package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.StyleRes
import androidx.appcompat.R as AppCompatR
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import app.smallthings.email.android.R
import org.smallthingz.ui.AnchoredChoiceMenu
import org.smallthingz.ui.AnchoredChoiceOptions
import org.smallthingz.ui.ChoiceAction
import org.smallthingz.ui.ChoiceDecoration
import org.smallthingz.ui.NativeReaderPalette
import org.smallthingz.ui.NativeSemanticPalette
import org.smallthingz.ui.NativeSurfaceMaterial
import org.smallthingz.ui.NativeWindowBackdrop
import org.smallthingz.ui.ToolbarIconAction
import smallthingz.ui.common.DropdownContent
import smallthingz.ui.common.DropdownField
import smallthingz.ui.common.DropdownGroup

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

internal class MailChoiceValues<T>(val title: String, val selected: T, val options: List<T>, val label: (T) -> String)
internal class MailChoiceRows<T>(
    val minimumWidthDp: Int,
    val optionContent: (T, ChoiceDecoration?) -> ChoiceDecoration?,
    val footer: ChoiceAction? = null,
    val wrapAccountLabels: Boolean = false,
)

/** Maps immutable Mail identifiers to retained native choice ordinals for this opening only. */
internal class MailChoiceDropdown(
    private val anchor: View,
    mount: FrameLayout? = null,
    private val onVisibilityChanged: (Boolean) -> Unit = {},
) : AutoCloseable {
    private val dropdown = AnchoredChoiceMenu(anchor, mount)
    val isShowing get() = dropdown.isShowing

    fun <T> show(
        content: MailChoiceValues<T>,
        presentation: MailChoiceRows<T>,
        showSelectionMark: Boolean = true,
        onTerminal: () -> Unit = {},
        onSelected: (T) -> Unit,
    ) {
        close()
        val choices = content.options.toList()
        val rows = AnchoredChoiceOptions(presentation.minimumWidthDp, showSelectionMark, presentation.footer,
            anchor.context.getString(R.string.mcp_previous), anchor.context.getString(R.string.mcp_next),
            presentation.wrapAccountLabels) { ordinal, old ->
            presentation.optionContent(choices[ordinal], old)
        }.apply { currentFirst = true }
        dropdown.show(content.title, choices.map(content.label), choices.indexOf(content.selected),
            anchor.context.nativeThemeIsDark(), rows, ::admitsInput, { onSelected(choices[it]) }) {
            onTerminal()
            onVisibilityChanged(false)
        }
        if (isShowing) onVisibilityChanged(true)
    }

    fun admitsInput(): Boolean = anchor.isAttachedToWindow && anchor.isShown && anchor.hasWindowFocus() &&
        anchor.findViewTreeLifecycleOwner()?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false

    fun refresh() = dropdown.refresh()
    override fun close() = dropdown.close()
}

/** Mail supplies its directional back vector and localized navigation command. */
class NativeToolbarBackAction(
    context: Context,
    description: String = context.getString(androidx.appcompat.R.string.abc_action_bar_up_description),
) : ToolbarIconAction(context, requireNotNull(context.getDrawable(R.drawable.ic_arrow_back)), description,
    androidx.appcompat.R.attr.isLightTheme) {
    fun bind(enabled: Boolean = true, onBack: () -> Unit) = bindAction(enabled, onBack)
}

internal data class ReverbChoiceContent<T>(
    val caption: String,
    val selected: T,
    val options: List<T>,
    val optionLabel: (T) -> String,
)

internal class ReverbChoiceField<T>(
    context: Context,
    group: DropdownGroup,
    content: ReverbChoiceContent<T>,
    private val inputRoot: (() -> View?)?,
    private val priorFocus: () -> View?,
    onSelected: (T) -> Unit,
    private val release: (ReverbChoiceField<T>) -> Unit,
) : AutoCloseable {
    private var model = content.copy(options = content.options.toList())
    private var closed = false
    private var inputSuspended = false
    var enabled = true
        set(value) {
            if (field == value) return
            field = value
            refreshAppearance()
        }

    private val dropdown: DropdownField<T> = group.field(context, model.asDropdown(), inputRoot) { value ->
        val target = inputRoot?.invoke()
        if (!closed && enabled && !inputSuspended && value != model.selected && value in model.options &&
            (target == null || target.isAttachedToWindow && target.isShown && target.hasWindowFocus())
        ) onSelected(value)
    }

    val view: View get() = dropdown.view
    val trigger: View get() = view
    val beforeOpenFocus: View? get() = priorFocus()

    fun suspendInput() {
        inputSuspended = true
        trigger.cancelPendingInputEvents()
        trigger.isClickable = false
    }

    fun bind(content: ReverbChoiceContent<T>) {
        if (closed) return
        model = content.copy(options = content.options.toList())
        refreshAppearance()
    }

    private fun ReverbChoiceContent<T>.asDropdown() =
        DropdownContent(caption, selected, if (enabled) options else emptyList(), optionLabel)

    fun refreshAppearance() {
        if (closed) return
        // Removing choices retires an open session while keeping the disabled value readable.
        dropdown.bind(model.asDropdown())
        if (!enabled && model.options.any { it != model.selected }) view.visibility = View.VISIBLE
    }

    override fun close() {
        if (closed) return
        closed = true
        dropdown.close()
        release(this)
    }
}

/** An Activity that needs to distinguish an actual modal takeover from transient window focus loss. */
interface ReverbSheetWindowOwner {
    val sheetWindowListener: View.OnAttachStateChangeListener
}

interface ThemeManager {

    val isDarkTheme: Boolean

    @get:StyleRes
    val appThemeResourceId: Int

    @get:StyleRes
    val dialogThemeResourceId: Int

    @get:StyleRes
    val translucentDialogThemeResourceId: Int
}

interface ThemeProvider {
    @get:StyleRes
    val appThemeResourceId: Int

    @get:StyleRes
    val dialogThemeResourceId: Int

    @get:StyleRes
    val translucentDialogThemeResourceId: Int
}
