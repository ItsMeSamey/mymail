package app.smallthings.email.legacy.ui.settings.account

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.testing.shadows.WeightAwareTypefaceShadow
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.FeatureFlagResult
import app.smallthings.email.core.ui.theme.api.ThemeProvider
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.FakeLegacyAccount
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import app.smallthings.email.legacy.controller.push.PushController
import app.smallthings.email.legacy.ui.test.R as TestR
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.openintents.openpgp.util.OpenPgpApi
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@Config(sdk = [28], shadows = [WeightAwareTypefaceShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class OpenPgpChooserTest : LegacyMailRobolectricTest() {
    private val accounts = mock<LegacyAccountManager>()
    private val id = AccountIdFactory.create()
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun installDependencies() {
        loadKoinModules(module {
            single<LegacyAccountManager> { accounts }
            single<PushController> { mock() }
            single<FeatureFlagProvider> { FeatureFlagProvider { FeatureFlagResult.Disabled } }
            single<ThemeProvider> {
                object : ThemeProvider {
                    override val appThemeResourceId = TestR.style.Theme_ComposerDraftTest_Light
                    override val appLightThemeResourceId = TestR.style.Theme_ComposerDraftTest_Light
                    override val appDarkThemeResourceId = TestR.style.Theme_ComposerDraftTest_Dark
                    override val dialogThemeResourceId = TestR.style.Theme_ComposerDraftTest_Dialog
                    override val translucentDialogThemeResourceId = dialogThemeResourceId
                }
            }
        })
    }

    @Test
    fun removedAccountFinishesEvenWhenOneProviderCouldBeChosenAutomatically() {
        addProvider("org.sufficientlysecure.keychain")
        val controller = chooser().create().start()
        val host = controller.get()
        assertTrue(host.isFinishing)
        assertNull(host.supportFragmentManager.findFragmentByTag(OpenPgpAppSelectDialog.FRAG_OPENPGP_SELECT))
        verify(accounts, never()).updateSync(any(), any())
        controller.stop().destroy()
    }

    @Test
    fun onlyDisallowedProviderShowsInstallInformationWithoutChangingAccount() {
        val account = FakeLegacyAccount.create(id = id)
        whenever(accounts.findById(id)).thenReturn(account)
        addProvider("org.thialfihar.android.apg")
        val controller = chooser().setup()
        val host = controller.get()
        host.supportFragmentManager.executePendingTransactions()
        assertNotNull(host.supportFragmentManager.findFragmentByTag(OpenPgpAppSelectDialog.FRAG_OPENKEYCHAIN_INFO))
        assertNull(host.supportFragmentManager.findFragmentByTag(OpenPgpAppSelectDialog.FRAG_OPENPGP_SELECT))
        verify(accounts, never()).updateSync(eq(id), any())
        controller.pause().stop().destroy()
    }

    @Test
    fun dismissingActualProviderSheetLeavesLatestProviderUntouched() {
        val account = FakeLegacyAccount.create(id = id).copy(openPgpProvider = "existing.provider")
        whenever(accounts.findById(id)).thenReturn(account)
        addProvider("org.sufficientlysecure.keychain")
        addProvider("other.provider")
        val controller = chooser().setup()
        val host = controller.get()
        host.supportFragmentManager.executePendingTransactions()
        val chooser = host.supportFragmentManager.findFragmentByTag(OpenPgpAppSelectDialog.FRAG_OPENPGP_SELECT)
            as OpenPgpAppSelectDialog.OpenPgpAppSelectFragment
        assertNotNull(chooser.dialog)
        chooser.dismissNow()
        assertTrue(host.isFinishing)
        verify(accounts, never()).updateSync(eq(id), any())
        controller.pause().stop().destroy()
    }

    private fun chooser() = Robolectric.buildActivity(OpenPgpAppSelectDialog::class.java,
        Intent(context, OpenPgpAppSelectDialog::class.java).putExtra("account", id.toString()))

    private fun addProvider(name: String) {
        val info = ResolveInfo().apply {
            serviceInfo = ServiceInfo().apply {
                packageName = name
                this.name = "$name.Provider"
                applicationInfo = ApplicationInfo().apply { packageName = name }
                nonLocalizedLabel = name
            }
        }
        shadowOf(context.packageManager).addResolveInfoForIntent(Intent(OpenPgpApi.SERVICE_INTENT_2), info)
    }
}
