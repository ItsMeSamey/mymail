package app.smallthings.email.core.ui.dialog

import android.app.Activity
import android.app.Application
import android.content.DialogInterface
import android.os.Looper
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.core.view.descendants
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.ui.theme.api.ReverbSheetActionRow
import app.smallthings.email.legacy.fragment.NativeLegacyDialogSheet
import app.smallthings.email.legacy.ui.compose.NativeComposerPromptSheet
import smallthingz.ui.components.NativeActionSheet
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import assertk.assertions.isFalse
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.util.ReflectionHelpers
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeStandardIconButtonView
import java.time.Duration

@Config(application = Application::class, sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeMailModalContractTest : RobolectricTest() {
    @get:org.junit.Rule
    val visibleWindow = app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule()

    class Host : Activity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_Legacy_Test)
            super.onCreate(savedInstanceState)
        }
    }

    private fun settle(ready: () -> Boolean) {
        repeat(40) {
            if (ready()) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
        assertThat(ready()).isTrue()
    }

    private fun show(sheet: NativeLegacyDialogSheet): ViewGroup {
        sheet.setOwnerResumed(true)
        return show(sheet.dialog).also {
            assertThat(ReflectionHelpers.callInstanceMethod<Boolean>(sheet, "interactiveWindow"),
                "The real sheet window must admit foreground actions before this control clicks").isTrue()
        }
    }

    private fun show(dialog: NativeActionSheet): ViewGroup {
        dialog.show()
        val decor = checkNotNull(dialog.window).decorView as ViewGroup
        settle { decor.isAttachedToWindow }
        val root = checkNotNull(ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl"))
        val shadowRoot: ShadowViewRootImpl = Shadow.extract(root)
        shadowRoot.callDispatchResized()
        decor.measure(View.MeasureSpec.makeMeasureSpec(421, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(935, View.MeasureSpec.AT_MOST))
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        shadowRoot.callWindowFocusChanged(true)
        settle { dialog.hasCurrentWindowFocus }
        assertThat(decor.windowVisibility, "Robolectric must expose this real foreground window").isEqualTo(View.VISIBLE)
        app.smallthings.email.core.android.testing.advancePausedFrames(1000)
        assertThat(decor.descendants.any { it is NativeStandardIconButtonView }, "No header X remains").isFalse()
        return decor
    }

    @Test fun progressHasVisibleCancelAndDeliversCancellationOnce() {
        Robolectric.buildActivity(Host::class.java).setup().visible().use { controller ->
            var cancellations = 0
            lateinit var sheet: NativeLegacyDialogSheet
            sheet = NativeLegacyDialogSheet.progress(controller.get().window.decorView, "Download", 100, "KiB",
                Runnable { cancellations++; sheet.dialog.dismiss() })
            sheet.use {
                val decor = show(sheet)
                val cancel = decor.descendants.filterIsInstance<NativeMaterialButtonView>().single()
                assertThat(cancel.label.getText()).isEqualTo(controller.get().getString(android.R.string.cancel))
                assertThat(cancel.performClick()).isTrue()
                assertThat(sheet.dialog.acceptsContentActions).isFalse()
                settle { cancellations == 1 }
                sheet.setProgress(100)
                assertThat(cancellations).isEqualTo(1)
            }
        }
    }

    @Test fun mergedConfirmationKeepsExplicitCancelAndForegroundAdmission() {
        Robolectric.buildActivity(Host::class.java).setup().visible().use { controller ->
            val delivered = mutableListOf<Int>()
            lateinit var sheet: NativeLegacyDialogSheet
            sheet = NativeLegacyDialogSheet.confirmation(controller.get().window.decorView, "Confirm", "Message",
                "Continue", "Cancel", { which -> delivered += which; sheet.dialog.dismiss() }, Runnable { error("Explicit cancel is a button result") })
            sheet.use {
                val decor = show(sheet)
                val row = decor.descendants.filterIsInstance<ReverbSheetActionRow>().single()
                assertThat(row.isActionFooter).isTrue()
                val cancel = decor.descendants.filterIsInstance<NativeMaterialButtonView>().single { it.label.getText() == "Cancel" }
                sheet.setOwnerResumed(false)
                cancel.performClick()
                assertThat(delivered.isEmpty()).isTrue()
                sheet.setOwnerResumed(true)
                assertThat(cancel.performClick()).isTrue()
                settle { delivered.isNotEmpty() }
                assertThat(delivered).isEqualTo(listOf(DialogInterface.BUTTON_NEGATIVE))
            }
        }
    }
    @Test fun repeatedBackKeepsAnimatedOnceOnlyDismissalWithoutAHeaderIcon() {
        Robolectric.buildActivity(Host::class.java).setup().visible().use { controller ->
            var cancellations = 0
            lateinit var sheet: NativeLegacyDialogSheet
            sheet = NativeLegacyDialogSheet.confirmation(controller.get().window.decorView, "Confirm", "Message",
                "Continue", "Cancel", {}, Runnable { cancellations++; sheet.dialog.dismiss() })
            sheet.use {
                show(sheet)
                sheet.dialog.onBackPressedDispatcher.onBackPressed()
                assertThat(sheet.dialog.acceptsContentActions).isFalse()
                sheet.dialog.onBackPressedDispatcher.onBackPressed()
                settle { cancellations == 1 }
                app.smallthings.email.core.android.testing.advancePausedFrames(1000)
                assertThat(cancellations).isEqualTo(1)
            }
        }
    }

    @Test fun composerProgressRebindsItsCancelActionWithTheLivePolicy() {
        Robolectric.buildActivity(Host::class.java).setup().visible().use { controller ->
            val oldDelay = ShadowChoreographer.getFrameDelay()
            val wasPaused = ShadowChoreographer.isPaused()
            try {
                // The indeterminate indicator requests another vsync for as long as its sheet is visible.
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                ShadowChoreographer.setPaused(true)
                checkComposerProgress(controller.get().window.decorView)
            } finally {
                ShadowChoreographer.setFrameDelay(oldDelay)
                ShadowChoreographer.setPaused(wasPaused)
            }
        }
    }

    private fun checkComposerProgress(anchor: View) {
        var allowed = false
        var cancellations = 0
        val sheet = NativeComposerPromptSheet.progress(anchor,
            "Progress", "Working", { allowed }, { cancellations++; it.dismiss() })
        sheet.use {
            sheet.setOwnerResumed(true)
            val decor = show(sheet.dialog)
            val cancel = decor.descendants.filterIsInstance<NativeMaterialButtonView>().single()
            assertThat(cancel.visibility).isEqualTo(View.GONE)
            assertThat(cancel.performClick()).isFalse()
            allowed = true
            sheet.refreshCancellation()
            assertThat(cancel.visibility).isEqualTo(View.VISIBLE)
            assertThat(cancel.isEnabled).isTrue()
            allowed = false
            sheet.refreshCancellation()
            assertThat(cancel.visibility).isEqualTo(View.GONE)
            assertThat(cancel.performClick()).isFalse()
            assertThat(cancellations).isEqualTo(0)
            allowed = true
            sheet.refreshCancellation()
            decor.measure(View.MeasureSpec.makeMeasureSpec(421, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(935, View.MeasureSpec.AT_MOST))
            decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
            assertThat(cancel.performClick()).isTrue()
            settle { cancellations == 1 }
        }
    }

    @Test
    @Config(sdk = [35])
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun recordsForegroundConfirmationAtBothOwnedEdges() {
        val rows = mutableMapOf<smallthingz.ui.components.NativeDialogEdge, android.graphics.Rect>()
        Robolectric.buildActivity(Host::class.java).setup().visible().use { controller ->
            val anchor = controller.get().window.decorView
            anchor.measure(View.MeasureSpec.makeMeasureSpec(421, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(935, View.MeasureSpec.EXACTLY))
            anchor.layout(0, 0, 421, 935)
            for (edge in smallthingz.ui.components.NativeDialogEdge.entries) {
                val sheet = NativeLegacyDialogSheet.confirmation(anchor, "Confirm action", "Review this action before continuing.",
                    "Continue", "Cancel", false, {}, Runnable {}, edge)
                try {
                    val decor = show(sheet)
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
                    val buttons = decor.descendants.filterIsInstance<NativeMaterialButtonView>().toList()
                    assertThat(buttons.map { it.label.getText() }.toSet()).isEqualTo(setOf("Cancel", "Continue"))
                    val row = decor.descendants.filterIsInstance<ReverbSheetActionRow>().single()
                    assertThat(row.isActionFooter).isTrue()
                    val bounds = android.graphics.Rect()
                    assertThat(row.getGlobalVisibleRect(bounds)).isTrue()
                    assertThat(bounds.height()).isEqualTo(row.measuredHeight)
                    buttons.forEach { button ->
                        val labelBounds = android.graphics.Rect()
                        assertThat(button.label.getGlobalVisibleRect(labelBounds), "Visible native action label").isTrue()
                        assertThat(labelBounds.width() > 0 && labelBounds.height() > 0).isTrue()
                    }
                    rows[edge] = android.graphics.Rect(bounds)
                    println("mail-modal-frame edge=$edge bounds=$bounds width=${decor.width} height=${decor.height}")
                    app.smallthings.email.feature.navigation.drawer.dropdown.ui.recordHomeDropdownFrame(
                        decor, "mail-modal-confirm-${edge.name.lowercase()}")
                } finally {
                    sheet.close()
                    sheet.dialog.dismiss()
                }
            }
        }
        assertThat(rows.getValue(
            smallthingz.ui.components.NativeDialogEdge.TOP).top < rows.getValue(smallthingz.ui.components.NativeDialogEdge.BOTTOM).top, "Top-origin confirmation must precede bottom-origin footer").isTrue()
    }

}
