package app.smallthings.email.legacy.storage.messages

import assertk.assertThat
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.fail
import org.junit.Test

class ChunkedDatabaseOperationsTest {
    @Test(expected = IllegalArgumentException::class)
    fun `empty list`() {
        performChunkedOperation(
            arguments = emptyList(),
            argumentTransformation = Int::toString,
            operation = ::failCallback,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `chunkSize = 0`() {
        performChunkedOperation(
            arguments = listOf(1),
            argumentTransformation = Int::toString,
            chunkSize = 0,
            operation = ::failCallback,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `chunkSize = 1001`() {
        performChunkedOperation(
            arguments = listOf(1),
            argumentTransformation = Int::toString,
            chunkSize = 1001,
            operation = ::failCallback,
        )
    }

    @Test
    fun `single item`() {
        val chunks = mutableListOf<Array<String>>()
        performChunkedOperation(listOf(1), Int::toString) { chunks.add(it) }
        assertThat(chunks).hasSize(1)
        assertThat(chunks.single()).isEqualTo(arrayOf("1"))
    }

    @Test
    fun `2 items with chunk size of 1`() {
        val chunks = mutableListOf<Array<String>>()
        performChunkedOperation(listOf(1, 2), Int::toString, 1) { chunks.add(it) }
        assertThat(chunks).hasSize(2)
        assertThat(chunks[0]).isEqualTo(arrayOf("1"))
        assertThat(chunks[1]).isEqualTo(arrayOf("2"))
    }

    @Test
    fun `14 items with chunk size of 5`() {
        val chunks = mutableListOf<Array<String>>()
        performChunkedOperation((1..14).toList(), Int::toString, 5) { chunks.add(it) }
        assertThat(chunks).hasSize(3)
        assertThat(chunks[0]).isEqualTo(arrayOf("1", "2", "3", "4", "5"))
        assertThat(chunks[1]).isEqualTo(arrayOf("6", "7", "8", "9", "10"))
        assertThat(chunks[2]).isEqualTo(arrayOf("11", "12", "13", "14"))
    }

    @Suppress("UNUSED_PARAMETER")
    private fun failCallback(selectionArguments: Array<String>) {
        fail("'operation' callback called when it shouldn't")
    }
}
