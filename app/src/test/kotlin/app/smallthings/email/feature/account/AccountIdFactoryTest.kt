package app.smallthings.email.feature.account

import assertk.Assert
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEqualTo
import assertk.assertions.isTrue
import kotlin.test.Test
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json

class AccountIdFactoryTest {

    @Test
    fun `create should return AccountId with the same id`() {
        val id = "123e4567-e89b-12d3-a456-426614174000"

        val result = AccountIdFactory.of(id)

        assertThat(result.toString()).isEqualTo(id)
    }

    @Test
    fun `create should throw IllegalArgumentException when id is invalid`() {
        val id = "invalid"

        val result = assertFailure {
            AccountIdFactory.of(id)
        }

        result.hasMessage(
            "Expected either a 36-char string in the standard hex-and-dash UUID format or a 32-char " +
                "hexadecimal string, but was \"invalid\" of length 7",
        )
        result.isInstanceOf<IllegalArgumentException>()
    }

    @Test
    fun `new should return AccountId with a uuid`() {
        val result = AccountIdFactory.create()

        assertThat(result.toString()).isUuid()
    }

    @Test
    fun `create should return AccountId with unique ids`() {
        val ids = List(10) { AccountIdFactory.create().toString() }

        ids.forEachIndexed { index, id ->
            ids.drop(index + 1).forEach { otherId ->
                assertThat(id).isNotEqualTo(otherId)
            }
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun Assert<String>.isUuid() = given { actual ->
        Uuid.parse(actual)
    }
}

class AccountIdTest {

    private val rawUuid = "123e4567-e89b-12d3-a456-426614174000"
    private val json = Json

    @Test
    fun `should serialize AccountId to JSON string`() {
        val accountId = AccountIdFactory.of(rawUuid)

        val serialized = json.encodeToString(AccountId.serializer(), accountId)

        assertThat(serialized).isEqualTo("\"$rawUuid\"")
    }

    @Test
    fun `should deserialize AccountId from JSON string`() {
        val expectedAccountId = AccountIdFactory.of(rawUuid)

        val deserialized = json.decodeFromString(AccountId.serializer(), "\"$rawUuid\"")

        assertThat(deserialized).isEqualTo(expectedAccountId)
    }
}

class UnifiedAccountIdTest {

    @Test
    fun `unified account id is nil uuid`() {
        assertThat(UnifiedAccountId.toString()).isEqualTo("00000000-0000-0000-0000-000000000000")
    }

    @Test
    fun `isUnified returns true for unified account id`() {
        assertThat(UnifiedAccountId.isUnified).isTrue()
    }

    @Test
    fun `factory parses nil UUID as unified account id`() {
        val accountId = AccountIdFactory.of("00000000-0000-0000-0000-000000000000")

        assertThat(accountId).isEqualTo(UnifiedAccountId)
    }

    @Test
    fun `isUnified returns false for non-unified account id`() {
        val nonUnifiedAccountId = AccountIdFactory.of("123e4567-e89b-12d3-a456-426614174000")
        assertThat(nonUnifiedAccountId.isUnified).isFalse()
    }

    @Test
    fun `requireReal returns the same id if not unified`() {
        val nonUnifiedAccountId = AccountIdFactory.of("123e4567-e89b-12d3-a456-426614174000")
        assertThat(nonUnifiedAccountId.requireReal()).isEqualTo(nonUnifiedAccountId)
    }

    @Test
    fun `requireReal throws exception if unified`() {
        assertFailure {
            UnifiedAccountId.requireReal()
        }.hasMessage("Operation not allowed on unified account")
    }
}
