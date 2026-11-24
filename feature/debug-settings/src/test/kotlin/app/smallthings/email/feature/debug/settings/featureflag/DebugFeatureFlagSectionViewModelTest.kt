package app.smallthings.email.feature.debug.settings.featureflag

import app.smallthings.email.core.featureflag.FeatureFlagKey
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.ARCHIVE_MARKS_AS_READ
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.DISABLE_FONT_SIZE_CONFIG
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey.MESSAGE_VIEW_ACTION_EXPORT_EML
import app.smallthings.email.core.featureflag.provider.BundledFeatureFlagDefaults
import app.smallthings.email.core.featureflag.provider.RuntimeDebugOverrideFeatureFlagProvider
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import app.smallthings.email.feature.debug.settings.featureflag.DebugFeatureFlagSectionContract.Event
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

@OptIn(ExperimentalCoroutinesApi::class)
class DebugFeatureFlagSectionViewModelTest {
    private val mainDispatcher = MainDispatcherHelper()
    private val defaults = BundledFeatureFlagDefaults {
        mapOf(
            ARCHIVE_MARKS_AS_READ.key to true,
            DISABLE_FONT_SIZE_CONFIG.key to true,
            MESSAGE_VIEW_ACTION_EXPORT_EML.key to false,
        )
    }
    private val runtimeProvider = mock<RuntimeDebugOverrideFeatureFlagProvider> {
        on { overrides } doReturn flowOf(
            mapOf(ARCHIVE_MARKS_AS_READ.key to false, DISABLE_FONT_SIZE_CONFIG.key to false),
        )
    }

    @BeforeTest
    fun setUp() = mainDispatcher.setUp()

    @AfterTest
    fun tearDown() = mainDispatcher.tearDown()

    @Test
    fun `retired avatar flag is ignored while a known override remains active`() = runTest {
        val runtimeProvider = mock<RuntimeDebugOverrideFeatureFlagProvider> {
            on { overrides } doReturn flowOf(
                mapOf("enable_avatar_customization" to false, ARCHIVE_MARKS_AS_READ.key to false),
            )
        }
        val viewModel = DebugFeatureFlagSectionViewModel(defaults, runtimeProvider)
        advanceUntilIdle()

        val expectedOverrides = mapOf<FeatureFlagKey, Boolean>(ARCHIVE_MARKS_AS_READ to false)
        assertEquals(expectedOverrides, viewModel.state.value.overrides)

        viewModel.event(Event.OnToggle(MESSAGE_VIEW_ACTION_EXPORT_EML))
        viewModel.event(Event.ApplyChanges)
        advanceUntilIdle()

        verify(runtimeProvider).setOverride(MESSAGE_VIEW_ACTION_EXPORT_EML, true)
        verify(runtimeProvider, never()).clearOverride(ARCHIVE_MARKS_AS_READ)
        verify(runtimeProvider, never()).clearAllOverrides()
    }

    @Test
    fun `returning one flag to default preserves an unrelated override`() = runTest {
        val viewModel = DebugFeatureFlagSectionViewModel(defaults, runtimeProvider)
        advanceUntilIdle()

        viewModel.event(Event.OnToggle(ARCHIVE_MARKS_AS_READ))
        viewModel.event(Event.ApplyChanges)
        advanceUntilIdle()

        verify(runtimeProvider).clearOverride(ARCHIVE_MARKS_AS_READ)
        verify(runtimeProvider, never()).clearOverride(DISABLE_FONT_SIZE_CONFIG)
        verify(runtimeProvider, never()).clearAllOverrides()
    }

    @Test
    fun `one apply clears defaults and persists non-default edits independently`() = runTest {
        val viewModel = DebugFeatureFlagSectionViewModel(defaults, runtimeProvider)
        advanceUntilIdle()

        viewModel.event(Event.OnToggle(ARCHIVE_MARKS_AS_READ))
        viewModel.event(Event.OnToggle(MESSAGE_VIEW_ACTION_EXPORT_EML))
        viewModel.event(Event.ApplyChanges)
        advanceUntilIdle()

        verify(runtimeProvider).clearOverride(ARCHIVE_MARKS_AS_READ)
        verify(runtimeProvider).setOverride(MESSAGE_VIEW_ACTION_EXPORT_EML, true)
        verify(runtimeProvider, never()).setOverride(ARCHIVE_MARKS_AS_READ, true)
        verify(runtimeProvider, never()).clearOverride(DISABLE_FONT_SIZE_CONFIG)
        verify(runtimeProvider, never()).clearAllOverrides()
    }

    @Test
    fun `restore defaults clears every active override`() = runTest {
        val viewModel = DebugFeatureFlagSectionViewModel(defaults, runtimeProvider)
        advanceUntilIdle()

        viewModel.event(Event.RestoreDefaults)
        viewModel.event(Event.ApplyChanges)
        advanceUntilIdle()

        verify(runtimeProvider).clearOverride(ARCHIVE_MARKS_AS_READ)
        verify(runtimeProvider).clearOverride(DISABLE_FONT_SIZE_CONFIG)
        verify(runtimeProvider, never()).clearAllOverrides()
    }
}
