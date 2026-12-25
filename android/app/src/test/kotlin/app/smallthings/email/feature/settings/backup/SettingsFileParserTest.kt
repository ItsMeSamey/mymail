package app.smallthings.email.legacy.preferences

import android.content.Context
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.preference.storage.InMemoryStorage
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageUpdater
import app.smallthings.email.legacy.preferences.LegacyMailStoragePersister.StoragePersistOperations
import app.smallthings.email.legacy.preferences.SettingsFile.Account
import app.smallthings.email.legacy.preferences.SettingsFile.Identity
import app.smallthings.email.legacy.preferences.SettingsFile.Server
import app.smallthings.email.legacy.storage.LegacyMailRobolectricTest
import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.containsOnly
import assertk.assertions.extracting
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import assertk.assertions.prop
import java.util.UUID
import java.util.function.Consumer
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.stubbing
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.robolectric.RuntimeEnvironment

class SettingsFileParserTest : RobolectricTest() {
    private val parser = SettingsFileParser()

    @Test
    fun `version 113 reader keeps known settings from version 115 privacy export`() {
        val parsed = parser.parseSettings(
            """
            <k9settings format="1" version="115">
              <global>
                <value key="hideTimeZone">true</value>
                <value key="client_id_preset_key">thunderbird_desktop</value>
              </global>
            </k9settings>
            """.trimIndent().byteInputStream(),
        )
        val version113Descriptions = mapOf(
            "hideTimeZone" to versions(32 to Settings.BooleanSetting(false)),
        )
        val validated = Settings.validate(
            parsed.contentVersion, version113Descriptions, requireNotNull(parsed.globalSettings), true,
        )
        val compatible = SettingsUpgradeHelper.upgradeToVersion(
            targetVersion = 113,
            version = parsed.contentVersion,
            upgraders = emptyMap(),
            settingsDescriptions = version113Descriptions,
            settings = validated,
            generalSettingsManager = mock(),
        )
        assertThat(parsed.contentVersion).isEqualTo(115)
        assertThat(compatible).isEqualTo(mapOf("hideTimeZone" to true))
    }


    @Test
    fun `parseSettings() should return accounts`() {
        val accountUuid = UUID.randomUUID().toString()
        val inputStream =
            """
            <k9settings format="1" version="1">
              <accounts>
                <account uuid="$accountUuid">
                  <name>Account</name>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()

        val results = parser.parseSettings(inputStream)

        assertThat(results.accounts).isNotNull().all {
            hasSize(1)
            index(0).all {
                prop(Account::uuid).isEqualTo(accountUuid)
                prop(Account::name).isEqualTo("Account")
            }
        }
    }

    @Test
    fun `parseSettings() should return identities`() {
        val accountUuid = UUID.randomUUID().toString()
        val inputStream =
            """
            <k9settings format="1" version="1">
              <accounts>
                <account uuid="$accountUuid">
                  <name>Account</name>
                  <identities>
                    <identity>
                      <email>user@gmail.com</email>
                    </identity>
                  </identities>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()

        val results = parser.parseSettings(inputStream)

        assertThat(results.accounts).isNotNull().all {
            hasSize(1)
            index(0).all {
                prop(Account::uuid).isEqualTo(accountUuid)
                prop(Account::identities).isNotNull()
                    .extracting(Identity::email).containsExactly("user@gmail.com")
            }
        }
    }

    @Test
    fun `parseSettings() should parse incoming server authentication type`() {
        val accountUuid = UUID.randomUUID().toString()
        val inputStream =
            """
            <k9settings format="1" version="1">
              <accounts>
                <account uuid="$accountUuid">
                  <name>Account</name>
                  <incoming-server>
                    <authentication-type>CRAM_MD5</authentication-type>
                  </incoming-server>
                </account>
              </accounts>
            </k9settings>
            """.trimIndent().byteInputStream()

        val results = parser.parseSettings(inputStream)

        assertThat(results.accounts)
            .isNotNull()
            .index(0)
            .prop(Account::incoming)
            .isNotNull()
            .prop(Server::authenticationType)
            .isEqualTo("CRAM_MD5")
    }

    @Test
    fun firstNonEmptyGlobalButFirstAccountsEvenWhenEmpty() {
        val xml = """
            <k9settings format="01" version="+120">
              <global><unknown><value key="nested">hidden</value></unknown></global>
              <global><value key="x"/><value key="x">second</value></global>
              <global><value>skipped without missing key error</value></global>
              <accounts/><accounts><account uuid="00000000-0000-0000-0000-000000000001"/></accounts>
            </k9settings>
        """.trimIndent()
        val parsed = parser.parseSettings(xml.byteInputStream())
        assertThat(parsed.contentVersion).isEqualTo(120)
        assertThat(parsed.globalSettings).isEqualTo(mapOf("x" to ""))
        assertThat(parsed.accounts).hasSize(0)
    }

    @Test
    fun namelessFolderLeavesTheLegacyCursorAtItsStart() {
        val xml = """
            <k9settings xmlns="urn:ordinary-backup" format="1" version="119"><accounts>
              <account uuid="00000000-0000-0000-0000-000000000001">
                <folders><folder><folder name="admitted"><value key="k">v</value></folder></folder></folders>
              </account>
            </accounts></k9settings>
        """.trimIndent()
        val folder = parser.parseSettings(xml.byteInputStream()).accounts.single().folders?.single()
        kotlin.test.assertEquals("admitted", folder?.name)
        kotlin.test.assertEquals(mapOf("k" to "v"), folder?.settings)
    }

    @Test
    fun typedVersionErrorStillWinsBeforeAnySettingRead() {
        val xml = """<k9settings format="2"><global><value/></global></k9settings>"""
        val error = kotlin.test.assertFailsWith<SettingsImportExportException> {
            parser.parseSettings(xml.byteInputStream())
        }
        kotlin.test.assertEquals("Unsupported file format version: 2", error.cause?.message)
    }

    @Test
    fun repeatedContainerAndTextFieldsKeepLastButAccountsKeepFirst() {
        val uuid = "00000000-0000-0000-0000-000000000001"
        val xml = """
            <k9settings format="1" version="119"><accounts>
              <account uuid="invalid"><settings><value/></settings></account>
              <account uuid="$uuid">
                <name>first</name><name/>
                <incoming-server type="x"><host>old</host><host>last</host><extra/></incoming-server>
                <settings><value key="x">prior</value></settings><settings/>
                <identities><identity/><identity/></identities>
                <folders><folder/><folder name="inbox"><value key="visible">true</value></folder></folders>
              </account>
              <account uuid="$uuid"><name>ignored</name></account>
            </accounts></k9settings>
        """.trimIndent()
        val row = parser.parseSettings(xml.byteInputStream()).accounts.single()
        assertThat(row.name).isEqualTo("")
        assertThat(row.incoming?.host).isEqualTo("last")
        assertThat(row.incoming?.extras).isNull()
        assertThat(row.settings).isNull()
        assertThat(row.identities).isNotNull().hasSize(2)
        assertThat(row.folders?.single()?.settings).isEqualTo(mapOf("visible" to "true"))
    }

    @Test
    fun duplicateAccountStillValidatesBeforeDiscard() {
        val uuid = "00000000-0000-0000-0000-000000000001"
        val xml = """
            <k9settings format="1" version="1"><accounts>
              <account uuid="$uuid"/>
              <account uuid="$uuid"><settings><value/></settings></account>
            </accounts></k9settings>
        """.trimIndent()
        kotlin.test.assertFailsWith<SettingsImportExportException> { parser.parseSettings(xml.byteInputStream()) }
    }

    @Test
    fun identityOrderUsesParsedDiscoveryAndCanonicalFieldSpelling() {
        val grouped = BackupIdentityField.group(
            linkedMapOf(
                "email.-1" to "", "email.+02" to "", "email.2" to "", "email.3.trailing" to "",
                "signature.2" to "first", "signature.2.more" to "second", "signature.02" to "not canonical",
                "replyTo.-1" to "", "replyTo.3" to "no identity", "signature.+02" to "ignored",
            ),
        )
        assertThat(grouped.keys.toList()).isEqualTo(listOf("-1", "2"))
        assertThat(grouped.getValue("-1").single().key).isEqualTo("replyTo")
        assertThat(grouped.getValue("2").map { it.value }).isEqualTo(listOf("first", "second"))
    }
}

class DefaultStorageEditorTest : LegacyMailRobolectricTest() {

    private val logger = TestLogger()
    private val storage: Storage =
        InMemoryStorage(mapOf("storage-key" to "storage-value"), logger)
    private val storageUpdater = TestStorageUpdater(storage)
    private val storagePersister = mock<LegacyMailStoragePersister>()
    private val storagePersisterOps = mock<StoragePersistOperations>()
    private val editor = LegacyMailStorageEditor(storageUpdater, storagePersister, logger)

    private val workingMap = mutableMapOf<String, String>()

    private val newValues: Map<String, String>
        get() = storageUpdater.newStorage!!.getAll()

    @Test
    fun commit_exception() {
        stubbing(storagePersister) {
            on { applyEdits(any(), any(), any()) } doThrow RuntimeException()
        }

        val success = editor.commit()

        assertThat(success).isFalse()
    }

    @Test
    fun commit_trivial() {
        prepareStoragePersisterMock()

        val success = editor.commit()

        assertThat(success).isTrue()
        assertThat(newValues).isEqualTo(storage.getAll())

        verifyNoMoreInteractions(storagePersisterOps)
    }

    @Test
    fun putBoolean() {
        prepareStoragePersisterMock()

        editor.putBoolean("x", true)
        val success = editor.commit()

        assertThat(success).isTrue()
        assertThat(newValues).isEqualTo(mapOf("storage-key" to "storage-value", "x" to "true"))
        verify(storagePersisterOps).put("x", "true")
        verifyNoMoreInteractions(storagePersisterOps)
    }

    @Test
    fun putInt() {
        prepareStoragePersisterMock()

        editor.putInt("x", 123)
        val success = editor.commit()

        assertThat(success).isTrue()
        assertThat(newValues).isEqualTo(mapOf("storage-key" to "storage-value", "x" to "123"))
        verify(storagePersisterOps).put("x", "123")
        verifyNoMoreInteractions(storagePersisterOps)
    }

    @Test
    fun putLong() {
        prepareStoragePersisterMock()

        editor.putLong("x", 1234)
        val success = editor.commit()

        assertThat(success).isTrue()
        assertThat(newValues).isEqualTo(mapOf("storage-key" to "storage-value", "x" to "1234"))
        verify(storagePersisterOps).put("x", "1234")
        verifyNoMoreInteractions(storagePersisterOps)
    }

    @Test
    fun putString() {
        prepareStoragePersisterMock()

        editor.putString("x", "y")
        val success = editor.commit()

        assertThat(success).isTrue()
        assertThat(newValues).isEqualTo(mapOf("storage-key" to "storage-value", "x" to "y"))
        verify(storagePersisterOps).put("x", "y")
        verifyNoMoreInteractions(storagePersisterOps)
    }

    @Test
    fun putString_duplicateSame() {
        prepareStoragePersisterMock()

        editor.putString("storage-key", "storage-value")
        val success = editor.commit()

        assertThat(success).isTrue()
        assertThat(newValues).isEqualTo(mapOf("storage-key" to "storage-value"))
        verifyNoMoreInteractions(storagePersisterOps)
    }

    @Test
    fun putString_duplicateOther() {
        prepareStoragePersisterMock()

        editor.putString("storage-key", "other-value")
        val success = editor.commit()

        assertThat(success).isTrue()
        assertThat(newValues).isEqualTo(mapOf("storage-key" to "other-value"))
        verify(storagePersisterOps).put("storage-key", "other-value")
        verifyNoMoreInteractions(storagePersisterOps)
    }

    @Test
    fun putString_removedDuplicate() {
        prepareStoragePersisterMock()

        editor.remove("storage-key")
        editor.putString("storage-key", "storage-value")
        val success = editor.commit()

        assertThat(success).isTrue()
        assertThat(newValues).isEqualTo(mapOf("storage-key" to "storage-value"))
        verify(storagePersisterOps).remove("storage-key")
        verify(storagePersisterOps).put("storage-key", "storage-value")
        verifyNoMoreInteractions(storagePersisterOps)
    }

    @Test
    fun `remove key that doesn't exist`() {
        prepareStoragePersisterMock()

        editor.remove("x")
        val success = editor.commit()

        assertThat(success).isTrue()
        assertThat(newValues).isEqualTo(mapOf("storage-key" to "storage-value"))
        verify(storagePersisterOps).remove("x")
        verifyNoMoreInteractions(storagePersisterOps)
    }

    @Test
    fun remove() {
        prepareStoragePersisterMock()

        editor.remove("storage-key")
        val success = editor.commit()

        assertThat(success).isTrue()
        assertThat(newValues).isEmpty()
        verify(storagePersisterOps).remove("storage-key")
        verifyNoMoreInteractions(storagePersisterOps)
    }

    private fun prepareStoragePersisterMock() {
        stubbing(storagePersisterOps) {
            on { put(any(), any()) } doAnswer {
                val key = it.getArgument<String>(0)
                val value = it.getArgument<String>(1)
                workingMap[key] = value
            }

            on { remove(any()) } doAnswer {
                val key = it.getArgument<String>(0)
                workingMap.remove(key)
                return@doAnswer
            }
        }

        stubbing(storagePersister) {
            on { applyEdits(any(), any(), any()) }.thenCallRealMethod()
            on { doInTransaction(any(), any()) } doAnswer {
                workingMap.putAll(it.getArgument<Map<String, String>>(0))
                it.getArgument<Consumer<StoragePersistOperations>>(1).accept(storagePersisterOps)
                workingMap.toMap()
            }
        }
    }
}

class TestStorageUpdater(private val currentStorage: Storage) : StorageUpdater {
    var newStorage: Storage? = null

    override fun updateStorage(updater: (currentStorage: Storage) -> Storage) {
        newStorage = updater(currentStorage)
    }
}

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
