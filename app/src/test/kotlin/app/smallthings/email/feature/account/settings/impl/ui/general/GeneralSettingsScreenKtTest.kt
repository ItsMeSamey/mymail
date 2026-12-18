package app.smallthings.email.feature.account.settings.impl.ui.general

import android.os.Looper
import androidx.activity.ComponentActivity
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.test.Test
import app.smallthings.email.core.ui.setting.emptySettings
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Effect
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import app.smallthings.email.feature.account.settings.impl.ui.general.GeneralSettingsContract.State
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
internal class GeneralSettingsScreenKtTest {
    @Test
    fun `native toolbar back dispatches the existing account event`() {
        val provider = FakeSettingViewProvider()
        var event: Event? = null
        GeneralSettingsContent(
            context = RuntimeEnvironment.getApplication(),
            accountId = AccountIdFactory.create(),
            state = State(),
            onEvent = { event = it },
            provider = provider,
            builder = { _, _, _, _ -> emptySettings() },
        )
        provider.back()
        assertThat(event).isEqualTo(Event.OnBackPressed)
    }

    @Test
    fun `wrapped native route handles back effect and stops observing when removed`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val viewModel = FakeGeneralSettingsViewModel()
        var backCount = 0
        val screen = GeneralSettingsScreen(
            context = android.view.ContextThemeWrapper(activity, android.R.style.Theme_Material_Light_NoActionBar),
            lifecycleOwner = activity,
            viewModelStoreOwner = activity,
            accountId = AccountIdFactory.create(),
            onBack = { backCount++ },
            viewModel = viewModel,
            provider = FakeSettingViewProvider(),
            builder = { _, _, _, _ -> emptySettings() },
        )
        activity.setContentView(screen)
        shadowOf(Looper.getMainLooper()).idle()
        viewModel.effect(Effect.NavigateBack)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(backCount).isEqualTo(1)
        activity.setContentView(android.view.View(activity))
        shadowOf(Looper.getMainLooper()).idle()
        viewModel.effect(Effect.NavigateBack)
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(backCount).isEqualTo(1)
        controller.pause().stop().destroy()
    }
}
