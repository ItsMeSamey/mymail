package app.smallthings.email.core.architecture.model

import app.smallthings.email.core.architecture.model.LegacyEntityIdFactory.ByteRepresentation
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import assertk.assertions.isTrue
import kotlin.test.Test
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
private class TestId(value: Uuid) : BaseUuidIdentifier(value)

@OptIn(ExperimentalUuidApi::class)
private object TestIdFactory : BaseUuidIdentifierFactory<TestId>(::TestId)

@OptIn(ExperimentalUuidApi::class)
class BaseUuidIdentifierFactoryTest {

    @Test
    fun `given raw UUID when of is called then returns Id wrapping parsed UUID`() {
        // Arrange
        val raw = "123e4567-e89b-12d3-a456-426655440000"

        // Act
        val id = TestIdFactory.of(raw)

        // Assert
        assertThat(id.value).isEqualTo(Uuid.parse(raw))
        assertThat(id.toString()).isEqualTo(raw)
    }

    @Test
    fun `given create is called then returns UUIDv7 Id`() {
        // Arrange + Act
        val id = TestIdFactory.create()

        // Assert
        id.value.toLongs { mostSignificantBits, leastSignificantBits ->
            val version = (mostSignificantBits ushr 12) and 0x0F
            val variant = leastSignificantBits ushr 62

            assertThat(version).isEqualTo(7L)
            assertThat(variant).isEqualTo(2L)
        }
    }

    @Test
    fun `given create is called repeatedly then returns ordered unique Ids`() {
        // Arrange + Act
        val ids = List(100) { TestIdFactory.create() }

        // Assert
        assertThat(ids).isEqualTo(ids.sorted())
        assertThat(ids.toSet().size).isEqualTo(ids.size)
    }

    @Test
    fun `given existing UUID when of is called then returns compatible Id`() {
        // Arrange
        val raw = "123e4567-e89b-42d3-a456-426655440000"

        // Act
        val id = TestIdFactory.of(raw)

        // Assert
        assertThat(id.value).isEqualTo(Uuid.parse(raw))
    }

    @Test
    fun `given Id created when of is called with its raw then same Id is returned`() {
        // Arrange
        val original = TestIdFactory.create()
        val raw = original.toString()

        // Act
        val parsed = TestIdFactory.of(raw)

        // Assert
        assertThat(parsed).isEqualTo(original)
    }
}

@OptIn(ExperimentalUuidApi::class)
class LegacyEntityIdFactoryTest {

    @Test
    fun `of should generate UUID following the documented byte layout when given a legacy id`() {
        // Arrange
        val byteRepresentation = ByteRepresentation.MESSAGE
        val testSubject = TestLegacyEntityIdFactory(byteRepresentation)
        val legacyId = 12345L
        val expectedUuid = buildExpectedUuid(
            upper16BytesAsString = "0000",
            lower48BytesAsString = "000000003039",
            byteRepresentation = byteRepresentation,
        )

        // Act
        val id = testSubject.of(legacyId)

        // Assert
        assertThat(id.toString()).isEqualTo(expectedUuid)
    }

    @Test
    fun `of should generate UUID with only fixed marker bytes when given a zero legacy id`() {
        // Arrange
        val byteRepresentation = ByteRepresentation.THREADS
        val testSubject = TestLegacyEntityIdFactory(byteRepresentation)
        val legacyId = 0L
        val expectedUuid = buildExpectedUuid(
            upper16BytesAsString = "0000",
            lower48BytesAsString = "000000000000",
            byteRepresentation = byteRepresentation,
        )

        // Act
        val id = testSubject.of(legacyId)

        // Assert
        assertThat(id.toString()).isEqualTo(expectedUuid)
    }

    @Test
    fun `of should embed entity byte representation in the UUID when given different entity types`() {
        // Arrange
        val messageByteRepresentation = ByteRepresentation.MESSAGE
        val messageFactory = TestLegacyEntityIdFactory(messageByteRepresentation)
        val notificationsByteRepresentation = ByteRepresentation.NOTIFICATIONS
        val notificationFactory = TestLegacyEntityIdFactory(notificationsByteRepresentation)
        val legacyId = 1L
        val messageUuid = buildExpectedUuid(
            upper16BytesAsString = "0000",
            lower48BytesAsString = "000000000001",
            byteRepresentation = messageByteRepresentation,
        )
        val notificationsUuid = buildExpectedUuid(
            upper16BytesAsString = "0000",
            lower48BytesAsString = "000000000001",
            byteRepresentation = notificationsByteRepresentation,
        )

        // Act
        val messageId = messageFactory.of(legacyId)
        val notificationId = notificationFactory.of(legacyId)

        // Assert
        assertThat(messageId.toString()).isEqualTo(messageUuid)
        assertThat(notificationId.toString()).isEqualTo(notificationsUuid)
    }

    @Test
    fun `toLegacyId should preserve the full positive Long range`() {
        // Arrange
        val testSubject = TestLegacyEntityIdFactory()
        val legacyId = Long.MAX_VALUE
        val id = testSubject.of(legacyId)

        // Act
        val result = testSubject.toLegacyId(id)

        // Assert
        assertThat(result).isEqualTo(legacyId)
    }

    @Test
    fun `toLegacyId should return the original id when round tripping legacy ids of varying sizes`() {
        // Arrange
        val testSubject = TestLegacyEntityIdFactory()
        val legacyIds = listOf(
            0L,
            1L,
            42L,
            255L, // 2^8 - 1
            65_535L, // 2^16 - 1
            65_536L, // 2^16
            16_777_215L, // 2^24 - 1
            4_294_967_295L, // 2^32 - 1
            4_294_967_296L, // 2^32
            281_474_976_710_655L, // 2^48 - 1,
            281_474_976_710_656L, // 2^48
            Long.MAX_VALUE,
        )

        legacyIds.forEach { legacyId ->
            // Act
            val result = testSubject.toLegacyId(testSubject.of(legacyId))

            // Assert
            assertThat(result).isEqualTo(legacyId)
        }
    }

    @Test
    fun `isLegacy should return true when given an id created by of`() {
        // Arrange
        val testSubject = TestLegacyEntityIdFactory(byteRepresentation = ByteRepresentation.MESSAGE)
        val id = testSubject.of(legacyId = 1L)

        // Act
        val result = testSubject.isLegacy(id)

        // Assert
        assertThat(result).isTrue()
    }

    @Test
    fun `isLegacy should return true when given an id created by a factory with a different entity type`() {
        // Arrange
        val messageFactory = TestLegacyEntityIdFactory(byteRepresentation = ByteRepresentation.MESSAGE)
        val folderFactory = TestLegacyEntityIdFactory(byteRepresentation = ByteRepresentation.FOLDERS)
        val folderId = folderFactory.of(legacyId = 1L)

        // Act
        val result = messageFactory.isLegacy(folderId)

        // Assert
        assertThat(result).isTrue()
    }

    @Test
    fun `isLegacy should return false when given a random UUID not following the legacy layout`() {
        // Arrange
        val byteRepresentation = ByteRepresentation.MESSAGE
        val testSubject = TestLegacyEntityIdFactory(byteRepresentation)
        val id = TestEntityId(Uuid.random())

        // Act
        val result = testSubject.isLegacy(id)

        // Assert
        assertThat(result).isFalse()
    }

    @Test
    fun `of should reject negative legacy ids`() {
        // Arrange
        val testSubject = TestLegacyEntityIdFactory()
        // Act & Assert
        assertFailure { testSubject.of(legacyId = -1L) }.isInstanceOf<IllegalArgumentException>()
    }

    @Test
    fun `foreign tags still match both markers and arbitrary UUID payloads decode as signed`() {
        val factory = TestLegacyEntityIdFactory()
        val foreign = TestEntityId(Uuid.parse("d3adc0d3-8000-0001-8000-000000000000"))
        val unmarked = TestEntityId(Uuid.parse("00000000-ffff-0000-0000-ffffffffffff"))
        assertThat(factory.isLegacy(foreign)).isTrue()
        assertThat(factory.toLegacyId(foreign)).isEqualTo(Long.MIN_VALUE)
        assertThat(factory.isLegacy(unmarked)).isFalse()
        assertThat(factory.toLegacyId(unmarked)).isEqualTo(-1L)
        assertThat(factory.of(Long.MAX_VALUE).toString()).isEqualTo("d3adc0d3-7fff-8000-8000-ffffffffffff")
    }

    private fun buildExpectedUuid(
        upper16BytesAsString: String,
        lower48BytesAsString: String,
        byteRepresentation: ByteRepresentation,
    ): String = buildString {
        append("d3adc0d3")
        append("-")
        append(upper16BytesAsString)
        append("-")
        append(byteRepresentation.bytes.toString(16))
        append("-")
        append("8000")
        append("-")
        append(lower48BytesAsString)
    }

    private class TestEntityId(value: Uuid) : BaseUuidIdentifier(value)

    private class TestLegacyEntityIdFactory(
        byteRepresentation: ByteRepresentation = ByteRepresentation.MESSAGE,
    ) : LegacyEntityIdFactory<TestEntityId>(byteRepresentation, ::TestEntityId)
}
