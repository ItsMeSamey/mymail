package app.smallthings.email.legacy.preferences

import android.content.Context
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import app.smallthings.email.legacy.storage.LegacyMailRobolectricTest
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Test
import org.robolectric.RuntimeEnvironment

class StoragePersisterTest : LegacyMailRobolectricTest() {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val storagePersister = LegacyMailStoragePersister(context, TestLogger())

    @Test
    fun transaction_copiesPriorBeforePersistWithoutWritingIt() {
        val prior = mutableMapOf("old" to "value")
        val published = storagePersister.doInTransaction(prior) { ops ->
            prior["late"] = "different"
            ops.put("new", "write")
        }
        assertThat(published).containsOnly("old" to "value", "new" to "write")
        assertThat(storagePersister.loadValues().getAll()).containsOnly("new" to "write")
    }

    @Test
    fun transaction_publishesOnlyAfterCommit() {
        val published = storagePersister.doInTransaction(emptyMap()) { ops ->
            ops.put("accountUuids", "test-account")
        }
        assertThat(storagePersister.loadValues().getAll()).isEqualTo(published)
    }

    @Test
    fun transaction_rollsBackWithOriginalException() {
        val boom = Exception("boom")
        assertFailure {
            storagePersister.doInTransaction(emptyMap()) { ops ->
                ops.put("x", "y")
                throw boom
            }
        }.isSameInstanceAs(boom)
        assertThat(storagePersister.loadValues().getAll()).isEmpty()
    }

    @Test
    fun transaction_remove() {
        val published = storagePersister.doInTransaction(mapOf("x" to "y")) { ops -> ops.remove("x") }
        assertThat(published).isEmpty()
        assertThat(storagePersister.loadValues().getAll()).isEmpty()
    }

    @Test
    fun transaction_preserveRamEntryWithoutPersistingIt() {
        val published = storagePersister.doInTransaction(mapOf("x" to "y")) {}
        assertThat(published).contains(key = "x", value = "y")
        assertThat(storagePersister.loadValues().getAll()).isEmpty()
    }

    @Test
    fun forcedRestoreAfterDuplicateDeletesKeepsTheReplacement() {
        val original = storagePersister.applyEdits(emptyMap(), emptyList(), mapOf("x" to "same"))
        val restored = storagePersister.applyEdits(original, listOf("x", "x"), mapOf("x" to "same", "y" to "new"))
        assertThat(restored).containsOnly("x" to "same", "y" to "new")
        assertThat(storagePersister.loadValues().getAll()).isEqualTo(restored)
    }
}
