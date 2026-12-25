package app.smallthings.email.legacy.ui.settings.account

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.core.view.isVisible
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.android.R
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.avatar.ui.NativeAvatarView
import app.smallthings.email.legacy.UiFakeLegacyAccount
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.smallthingz.ui.AnchoredChoiceHeading

@Config(sdk = [28])
class AccountSelectionSpinnerTest : RobolectricTest() {
    @Test
    fun keepsOneSelectorAcrossAccountCountChangesWithoutReplayingSelection() {
        val first = account("First")
        val second = account("Second")
        val third = account("Third")
        val changes = mutableListOf<AccountId>()
        val spinner = newSpinner()
        try {
            spinner.onAccountSelected = { changes += it }
            spinner.setTitle("Account settings")
            spinner.setHostStarted(true)
            spinner.setAccounts(listOf(second, third))
            spinner.selection = first
            assertNull(spinner.selector())

            spinner.setAccounts(listOf(first))
            assertNull(spinner.selector())
            assertEquals(listOf("Account settings", "First"), spinner.visibleHeading())

            val renamed = first.copy(name = "Renamed", profile = first.profile.copy(name = "Renamed"))
            spinner.setAccounts(listOf(second, renamed))
            val selector = requireNotNull(spinner.selector())
            assertSame(renamed, spinner.selection)
            assertTrue(selector.isVisible && selector.isEnabled)
            assertTrue(ViewCompat.isScreenReaderFocusable(selector))
            val avatar = selector.descendants.filterIsInstance<NativeAvatarView>().single()
            assertFalse(avatar.isFocusable)
            assertEquals(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, avatar.importantForAccessibility)
            assertEquals("Account settings", selector.contentDescription.toString().substringBefore(", "))
            assertEquals(listOf("Account settings", "Renamed"), spinner.visibleHeading())

            spinner.setHostStarted(false)
            assertFalse(selector.isEnabled)
            spinner.setAccounts(listOf(renamed))
            assertSame(selector, spinner.selector())
            assertFalse(selector.isVisible)
            assertEquals(listOf("Account settings", "Renamed"), spinner.visibleHeading())

            spinner.setTitle("Account preferences")
            spinner.rebindEnvironment()
            spinner.setAccounts(listOf(renamed, second))
            spinner.setHostStarted(true)
            assertSame(selector, spinner.selector())
            assertTrue(selector.isVisible && selector.isEnabled)
            assertEquals("Account preferences", selector.contentDescription.toString().substringBefore(", "))
            assertEquals(listOf("Account preferences", "Renamed"), spinner.visibleHeading())
            assertSame(renamed, spinner.selection)
            assertTrue(changes.isEmpty())
        } finally {
            spinner.close()
        }
        assertNull(spinner.onAccountSelected)
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun accountNamesThatLookLikeNumberedChoicesRemainDistinctInTheSelector() {
        val address = "shared@example.invalid"
        val first = UiFakeLegacyAccount.create(AccountIdFactory.create(), name = address, email = address)
        val second = UiFakeLegacyAccount.create(AccountIdFactory.create(), name = address, email = address)
        val spinner = newSpinner()
        try {
            fun numbered(ordinal: Int) =
                spinner.context.getString(R.string.home_manage_account_label, address, ordinal.toString())
            val customNames = listOf(numbered(1), numbered(2), numbered(6))
            val roster = listOf(first, second) + customNames.mapIndexed { index, name ->
                UiFakeLegacyAccount.create(AccountIdFactory.create(), name = name, email = "custom$index@example.invalid")
            }
            spinner.setAccounts(roster)
            spinner.setTitle("Account settings")
            val labels = roster.map { selected ->
                spinner.selection = selected
                spinner.visibleHeading().last()
            }

            assertEquals(roster.size, labels.toSet().size)
            assertEquals(customNames, labels.drop(2))
        } finally {
            spinner.close()
        }
    }

    @Test
    fun closingSingleAccountHeadingDoesNotCreateASelector() {
        val spinner = newSpinner()
        val first = account("First")
        spinner.selection = first
        spinner.setAccounts(listOf(first))

        spinner.close()
        spinner.setAccounts(listOf(first, account("Second")))
        spinner.setHostStarted(true)

        assertNull(spinner.selector())
    }

    private fun newSpinner(): AccountSelectionSpinner {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return AccountSelectionSpinner(ContextThemeWrapper(context, R.style.Theme_Legacy_Test))
    }

    private fun account(name: String): LegacyAccount = UiFakeLegacyAccount.create(
        id = AccountIdFactory.create(), name = name, email = name.lowercase() + "@example.invalid",
    )

    private fun AccountSelectionSpinner.selector(): AnchoredChoiceHeading? =
        children.filterIsInstance<AnchoredChoiceHeading>().singleOrNull { it.isClickable }

    private fun AccountSelectionSpinner.visibleHeading(): List<String> =
        (children.single { it.isVisible } as ViewGroup).descendants.filterIsInstance<TextView>().filter { it.isVisible && it.parent?.parent !is NativeAvatarView && it.textSize >= 12 * resources.displayMetrics.scaledDensity }
            .map { it.getText().toString() }.toList()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
@OptIn(ExperimentalCoroutinesApi::class)
class AccountSettingsSelectionTest {
    @Test
    fun `switching to a delayed account never replays the previous account or its profile`() = runTest {
        val firstId = AccountIdFactory.create()
        val nextId = AccountIdFactory.create()
        val first = LegacyAccount(
            id = firstId, name = "First", email = "first@example.invalid", profile = mock(),
            incomingServerSettings = mock(), outgoingServerSettings = mock(), identities = emptyList(),
        )
        val next = first.copy(id = nextId, name = "Next", email = "next@example.invalid", profile = mock())
        val recreated = next.copy(name = "Recreated", profile = mock())
        val firstSource = MutableStateFlow<LegacyAccount?>(first)
        val nextSource = MutableSharedFlow<LegacyAccount?>(replay = 1)
        val manager = mock<LegacyAccountManager>()
        whenever(manager.observeAll()).thenReturn(flowOf(listOf(first, next)))
        whenever(manager.observeById(firstId)).thenReturn(firstSource)
        whenever(manager.observeById(nextId)).thenReturn(nextSource)
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val model = AccountSettingsViewModel(manager, mock(), dispatcher)
        try {
            val oldRoute = model.getAccount(firstId)
            assertThat(oldRoute.value).isEqualTo(first)
            val current = model.getAccount(nextId)
            assertThat(current.value).isNull()
            firstSource.value = first.copy(name = "Old route changed")
            runCurrent()
            assertThat(current.value).isNull()

            nextSource.emit(next)
            runCurrent()
            assertThat(current.value?.profile).isEqualTo(next.profile)
            nextSource.emit(null)
            runCurrent()
            assertThat(current.value).isNull()
            nextSource.emit(recreated)
            runCurrent()
            assertThat(model.getAccountBlocking(nextId)).isEqualTo(recreated)
            assertThat(oldRoute.value).isEqualTo(first)
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
