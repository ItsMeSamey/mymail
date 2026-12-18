package app.smallthings.email.legacy.ui.compose

import android.app.Application
import android.content.DialogInterface
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import androidx.activity.ComponentActivity
import app.smallthings.email.android.R
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import java.time.Duration
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class, qualifiers = "w320dp-h640dp")
class ComposerCryptoSheetTest {
    @get:Rule val visible = RobolectricVisibleWindowRule()

    private fun descendants(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (index in 0 until root.childCount) yieldAll(descendants(root.getChildAt(index)))
    }

    @Test fun promptsKeepTheirAuthoredDiagramsAndExplicitPlatformDecision() {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { activity ->
            val context = activity.get()
            context.setTheme(R.style.Theme_Email_Light)
            val anchor = View(context)
            context.setContentView(anchor)
            for (prompt in NativeCryptoPrompt.entries) {
                val calls = mutableListOf<Int>()
                val listener = DialogInterface.OnClickListener { _, which -> calls += which }
                val positiveOnly = prompt == NativeCryptoPrompt.ENCRYPTION_DESCRIPTION
                var canCancel = true
                ComposerCryptoSheet.crypto(anchor, prompt, android.R.string.ok, listener,
                    if (positiveOnly) 0 else android.R.string.cancel, listener, { canCancel }, { calls += 0 }).use { owner ->
                    val dialog = owner.dialog
                    dialog.show()
                    owner.setOwnerResumed(true)
                    val decor = requireNotNull(dialog.window).decorView
                    val looper = shadowOf(Looper.getMainLooper())
                    looper.idleFor(Duration.ofMillis(500))
                    val impl = View::class.java.getMethod("getViewRootImpl").invoke(decor)
                    Shadow.extract<ShadowViewRootImpl>(impl).callWindowFocusChanged(true)
                    looper.idleFor(Duration.ofMillis(500))
                    val glyphs = descendants(decor).filterIsInstance<ImageView>().filter { it.drawable != null }.count()
                    val expected = when (prompt) {
                        NativeCryptoPrompt.ENCRYPTION_DESCRIPTION, NativeCryptoPrompt.INLINE -> 3
                        NativeCryptoPrompt.SIGN_ONLY -> 4
                        NativeCryptoPrompt.ENABLED_ERROR -> 0
                    }
                    assertEquals(expected, glyphs)
                    val buttons = descendants(decor).filterIsInstance<Button>().toList()
                    assertEquals(if (positiveOnly) 1 else 2, buttons.size)
                    canCancel = false
                    owner.refreshCancellation()
                    dialog.cancel()
                    looper.idleFor(Duration.ofMillis(250))
                    assertTrue(dialog.isShowing)
                    assertTrue(calls.isEmpty())
                    val chosen = if (prompt == NativeCryptoPrompt.INLINE) android.R.string.cancel else android.R.string.ok
                    val button = buttons.single { it.text == context.getString(chosen) }
                    button.performClick()
                    assertEquals(listOf(if (chosen == android.R.string.ok) DialogInterface.BUTTON_POSITIVE else DialogInterface.BUTTON_NEGATIVE), calls)
                    button.performClick()
                    assertEquals(1, calls.size)
                }
            }
        }
    }
}
