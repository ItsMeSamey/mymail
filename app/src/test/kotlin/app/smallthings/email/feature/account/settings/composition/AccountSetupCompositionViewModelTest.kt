package app.smallthings.email.legacy.activity.setup

import assertk.all
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import assertk.assertions.prop
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import app.smallthings.email.legacy.activity.setup.AccountSetupCompositionContract.Event
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.common.resources.StringsResourceManager
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import app.smallthings.email.core.android.webkit.WebViewConfig

@OptIn(ExperimentalCoroutinesApi::class)
class AccountSetupCompositionViewModelTest {
    private val account = UiFakeLegacyAccount.create(
        identities = listOf(
            Identity(name = "Old name", email = "old@example.com", signature = "Old signature"),
            Identity(name = "Alias", email = "alias@example.com"),
        ),
    )
    private val accountManager = FakeLegacyAccountManager(listOf(account))

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `opening with an invalid sender blocks writes until the address is corrected`() {
        val imported = accountManager.updateSync(account.id) { it.copy(email = "broken") }
        val testSubject = createTestSubject()
        assertThat(testSubject.state.value.isSenderEmailValid).isFalse()

        testSubject.event(Event.SenderNameChange("Edited sender"))
        testSubject.event(Event.SavePressed)
        assertThat(accountManager.findById(account.id)).isEqualTo(imported)

        testSubject.event(Event.SenderEmailChange("valid@example.com"))
        assertThat(testSubject.state.value.isSenderEmailValid).isTrue()
        testSubject.event(Event.SavePressed)
        assertThat(accountManager.findById(account.id)?.senderName).isEqualTo("Edited sender")
    }

    @Test
    fun `saving should store sender name, email and signature in the first identity`() {
        // Arrange
        val testSubject = createTestSubject()
        testSubject.event(Event.SenderNameChange("New name"))
        testSubject.event(Event.SenderEmailChange("new@example.com"))
        testSubject.event(Event.UseSignatureChange(true))
        testSubject.event(Event.SignatureChange("New signature"))
        testSubject.event(Event.OnFormatSignatureAsHtmlCheck(true))

        // Act
        testSubject.event(Event.SavePressed)

        // Assert
        val savedAccount = accountManager.findById(account.id)
        assertThat(savedAccount).isNotNull().prop(LegacyAccount::identities).isEqualTo(
            listOf(
                Identity(
                    name = "New name",
                    email = "new@example.com",
                    signature = "New signature",
                    signatureUse = true,
                    signatureIsHtml = true,
                ),
                Identity(name = "Alias", email = "alias@example.com"),
            ),
        )
    }

    @Test
    fun `saving should keep account changes made elsewhere after the screen was opened`() {
        // Arrange
        val testSubject = createTestSubject()
        accountManager.updateSync(account.id) { it.copy(oAuthState = "refreshed") }
        testSubject.event(Event.BccEmailChange("bcc@example.com"))
        testSubject.event(Event.SignatureLocationChange(1 to "Before quoted text"))

        // Act
        testSubject.event(Event.SavePressed)

        // Assert
        assertThat(accountManager.findById(account.id)).isNotNull().all {
            prop(LegacyAccount::oAuthState).isEqualTo("refreshed")
            prop(LegacyAccount::alwaysBcc).isEqualTo("bcc@example.com")
            prop(LegacyAccount::isSignatureBeforeQuotedText).isTrue()
        }
    }

    @Test
    fun `appearance refresh updates retained preview without discarding unsaved edits`() {
        val lightConfig = WebViewConfig(useDarkMode = false, autoFitWidth = true, textZoom = 100)
        val darkConfig = lightConfig.copy(useDarkMode = true)
        val configurator = mock<LegacyIdentitySignatureWebViewConfigurator>()
        whenever(configurator.buildWebConfig()).thenReturn(lightConfig)
        whenever(configurator.buildSignatureHtmlPreviewText("Unsaved signature", lightConfig)).thenReturn("light preview")
        val testSubject = createTestSubject(configurator)
        testSubject.event(Event.SenderNameChange("Unsaved sender"))
        testSubject.event(Event.SignatureChange("Unsaved signature"))
        whenever(configurator.buildWebConfig()).thenReturn(darkConfig)
        whenever(configurator.buildSignatureHtmlPreviewText("Unsaved signature", darkConfig)).thenReturn("dark preview")

        testSubject.event(Event.AppearanceChanged)

        val state = testSubject.state.value
        assertThat(state.senderName).isEqualTo("Unsaved sender")
        assertThat(state.signature).isEqualTo("Unsaved signature")
        assertThat(state.webViewConfig).isEqualTo(darkConfig)
        assertThat(state.signaturePreviewHtmlText).isEqualTo("dark preview")
        assertThat(accountManager.findById(account.id)).isEqualTo(account)
    }

    @Test
    fun `untouched null fields and imported blank Bcc survive until explicitly edited`() {
        accountManager.updateSync(account.id) {
            it.copy(email = "fixture@example.org", senderName = null, signature = null, alwaysBcc = "  ")
        }
        val editor = createTestSubject()
        assertThat(editor.state.value.senderName).isEqualTo("")
        assertThat(editor.state.value.signature).isEqualTo("")
        editor.event(Event.SavePressed)
        val untouched = requireNotNull(accountManager.findById(account.id))
        kotlin.test.assertNull(untouched.senderName)
        kotlin.test.assertNull(untouched.signature)
        kotlin.test.assertEquals("  ", untouched.alwaysBcc)

        editor.event(Event.SenderNameChange(""))
        editor.event(Event.SignatureChange(""))
        editor.event(Event.BccEmailChange(" \t "))
        editor.event(Event.SavePressed)
        val changed = requireNotNull(accountManager.findById(account.id))
        kotlin.test.assertEquals("", changed.senderName)
        kotlin.test.assertEquals("", changed.signature)
        kotlin.test.assertNull(changed.alwaysBcc)
        kotlin.test.assertEquals(account.identities[1], changed.identities[1])
    }

    private fun createTestSubject(
        configurator: LegacyIdentitySignatureWebViewConfigurator = mock {
            on { buildWebConfig() }.thenReturn(WebViewConfig(false, true, 100))
        },
    ) = AccountSetupCompositionViewModel(
        legacyAccountManager = accountManager,
        resources = FakeStringsResourceManager(),
        legacyIdentitySignatureWebViewConfigurator = configurator,
        accountUuid = account.id.toString(),
    )

    private class FakeStringsResourceManager : StringsResourceManager {
        override fun stringResource(resourceId: Int): String = ""
        override fun stringResource(resourceId: Int, vararg formatArgs: Any?): String = ""
    }
}
