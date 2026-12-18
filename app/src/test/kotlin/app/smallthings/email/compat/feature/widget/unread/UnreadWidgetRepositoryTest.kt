package app.smallthings.email.compat.feature.widget.unread

import android.content.Context
import app.smallthings.email.feature.account.AccountIdFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class UnreadWidgetRepositoryTest {
    private val accountId = AccountIdFactory.create()
    private val provider = mock<UnreadWidgetDataProvider>()
    private val context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences("unread_widget_configuration.xml", Context.MODE_PRIVATE)
    private val subject = UnreadWidgetRepository(context, provider)
    private val configuration = UnreadWidgetConfiguration(7, accountId, 42L)

    @Before
    fun setUp() {
        preferences.edit().clear().commit()
    }

    @After
    fun tearDown() {
        preferences.edit().clear().commit()
    }

    @Test
    fun freshConfigurationWritesCurrentVersionAndLoadsSameFields() = runTest {
        subject.saveWidgetConfiguration(configuration)

        assertEquals(3, preferences.getInt("version", -1))
        assertEquals(accountId.toString(), preferences.getString("unread_widget.7", null))
        assertEquals("42", preferences.getString("unread_widget.7.folder_id", null))
        subject.getWidgetData(7)
        verify(provider).loadUnreadWidgetData(configuration)
    }

    @Test
    fun currentVersionReadsWithoutRewritingStoredValues() = runTest {
        write(mapOf("version" to 3, "unread_widget.7" to accountId.toString(), "unread_widget.7.folder_id" to "42"))
        val before = preferences.all.toMap()

        subject.getWidgetData(7)

        verify(provider).loadUnreadWidgetData(configuration)
        assertEquals(before, preferences.all)
    }

    @Test
    fun currentUnversionedValuesRemainReadableWithoutStampingVersion() = runTest {
        write(mapOf("unread_widget.7" to accountId.toString(), "unread_widget.7.folder_id" to "42"))
        val before = preferences.all.toMap()

        subject.getWidgetData(7)

        verify(provider).loadUnreadWidgetData(configuration)
        assertFalse(preferences.contains("version"))
        assertEquals(before, preferences.all)
    }

    @Test
    fun unsupportedVersionsRejectReadsAndWritesWithoutChangingValues() = runTest {
        for (version in listOf(0, 1, 2, 4, "3")) {
            write(mapOf("version" to version, "unread_widget.7" to accountId.toString(), "unread_widget.7.folder_id" to "42"))
            val before = preferences.all.toMap()

            assertFailsWith<UnsupportedUnreadWidgetFormatException> { subject.getWidgetData(7) }
            assertFailsWith<UnsupportedUnreadWidgetFormatException> { subject.saveWidgetConfiguration(configuration) }

            assertEquals(before, preferences.all)
        }
        verifyNoInteractions(provider)
    }

    @Test
    fun ambiguousUnversionedFormatsArePreservedAndRejected() = runTest {
        val formats = listOf(
            mapOf("unread_widget.7" to accountId.toString(), "unread_widget.7.folder_name" to "INBOX"),
            mapOf("unread_widget.7" to "unified_inbox"),
            mapOf("unread_widget.7" to accountId.toString(), "unread_widget.7.folder_id" to "invalid"),
            mapOf("unread_widget.7.folder_id" to "42"),
            mapOf("unread_widget.7" to 7),
            mapOf("unexpected" to "value"),
        )
        for (values in formats) {
            write(values)
            val before = preferences.all.toMap()

            assertFailsWith<UnsupportedUnreadWidgetFormatException> { subject.getWidgetData(7) }
            assertFailsWith<UnsupportedUnreadWidgetFormatException> { subject.saveWidgetConfiguration(configuration) }

            assertEquals(before, preferences.all)
        }
        verifyNoInteractions(provider)
    }

    @Test
    fun readingFreshEmptyPreferencesDoesNotInitializeOrMutateThem() = runTest {
        assertNull(subject.getWidgetData(7))
        assertEquals(emptyMap(), preferences.all)
        verifyNoInteractions(provider)
    }

    private fun write(values: Map<String, Any>) {
        preferences.edit().clear().apply {
            for ((key, value) in values) {
                when (value) {
                    is Int -> putInt(key, value)
                    is String -> putString(key, value)
                    else -> error("Unexpected fixture value")
                }
            }
        }.commit()
    }
}
