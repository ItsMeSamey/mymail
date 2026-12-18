package app.smallthings.email.compat.feature.account.server.certificate.ui

import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import app.smallthings.email.android.R
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.FormattedServerCertificateError
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.ServerCertificateProperties
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.Effect
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.Event
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.State
import app.smallthings.email.core.android.testing.RobolectricFrameRule
import app.smallthings.email.core.android.testing.RobolectricVisibleWindowRule
import java.time.Duration
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class CertificateConsentScreenTest {
    @get:Rule val frames = RobolectricFrameRule()
    @get:Rule val visible = RobolectricVisibleWindowRule()

    @Test fun onlyExplicitAcceptanceOfTheDisplayedAdvancedCertificateSignalsTrust() {
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            frames.focusEmptyWindow { controller.setup().visible().windowFocusChanged(true) }
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Email_Light)
            val fixture = FormattedServerCertificateError("fixture.invalid", ServerCertificateProperties(
                emptyList(), "", "", "subject", "issuer", ByteArray(20).toByteString(), ByteArray(32).toByteString(), ByteArray(64).toByteString(),
            ))
            val events = mutableListOf<Event>()
            val model = object : ServerCertificateErrorContract.ViewModel {
                override val state = MutableStateFlow(State(certificateError = fixture))
                override val effect = MutableSharedFlow<Effect>()
                override fun event(event: Event) {
                    events += event
                    if (event == Event.OnShowAdvancedClicked) state.value = state.value.copy(isShowServerCertificate = true)
                }
            }
            activity.setContentView(ServerCertificateErrorScreen(activity, activity, {}, {}, model))
            val dialog = requireNotNull(ShadowDialog.getLatestDialog())
            val decor = requireNotNull(dialog.window).decorView
            val main = shadowOf(Looper.getMainLooper())
            repeat(8) { if (!decor.isAttachedToWindow) main.idleFor(Duration.ofMillis(16)) }
            val viewRoot = View::class.java.getMethod("getViewRootImpl").invoke(decor)
            Shadow.extract<ShadowViewRootImpl>(viewRoot).callWindowFocusChanged(true)
            main.idleFor(Duration.ofMillis(32))
            val advanced = decor.findViewWithTag<View>(ServerCertificateTestTags.TEST_TAG_BTN_ADVANCED)
            val accept = decor.findViewWithTag<View>(ServerCertificateTestTags.TEST_TAG_BTN_ACCEPT_RISK_AND_CONTINUE)
            assertFalse(accept.performClick())
            assertTrue(events.isEmpty())
            advanced.performClick()
            main.idleFor(Duration.ofMillis(32))
            assertEquals(listOf(Event.OnShowAdvancedClicked), events)
            accept.performClick()
            assertEquals(listOf(Event.OnShowAdvancedClicked, Event.OnCertificateAcceptedClicked), events)
            model.state.value = model.state.value.copy(isSavingCertificate = true)
            main.idleFor(Duration.ofMillis(32))
            assertFalse(accept.performClick())
            assertEquals(2, events.size)
        }
    }
}
