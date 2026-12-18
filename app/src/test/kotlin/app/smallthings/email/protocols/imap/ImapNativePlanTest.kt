package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.backend.MailBackend
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class ImapNativePlanTest {
    @Test
    fun matchesKotlinGroupingSplittingAndFailures() {
        val random = Random(312)
        val fixtures = mutableListOf<Set<Long>>(
            emptySet(), setOf(Long.MIN_VALUE), setOf(Long.MAX_VALUE), setOf(-1), setOf(0),
            setOf(-1, 0), setOf(-1, 0, 1), setOf(-2, -1, 0),
            setOf(4294967295L), setOf(Long.MIN_VALUE, Long.MIN_VALUE + 1, Long.MAX_VALUE),
            setOf(10, 9, 14, 4, 8, 16, 7, 3, 2),
        )
        for (size in listOf(2, 12, 50, 500, 5000, 16384)) {
            fixtures.add((1..size).map { it.toLong() }.shuffled(random).toSet())
            fixtures.add((1..size).map { it * 7L }.shuffled(random).toSet())
        }
        repeat(60) {
            fixtures.add(List(random.nextInt(1, 70)) { random.nextLong(-4, 90) }.toSet())
        }

        for (ids in fixtures) {
            for ((prefix, suffix) in listOf("UID SEARCH UID" to "", "UID COPY" to "\"Boîte 📬\"", "π📫" to "x\u0000\uD800")) {
                val fixed = prefix.toByteArray().size + 1 + if (suffix.isEmpty()) 0 else 1 + suffix.toByteArray().size
                for (limit in listOf(-1, fixed, fixed + 1, fixed + 2, fixed + 6, fixed + 20, 980, 8172)) {
                    val expected = runCatching { ImapCommandSplitter.splitCommand(prefix, suffix, IdGrouper.groupIds(ids), limit) }
                    val actual = runCatching { MailBackend.imapCommands(prefix, suffix, ids) { limit } }
                    assertEquals(expected.exceptionOrNull()?.javaClass, actual.exceptionOrNull()?.javaClass)
                    assertEquals(expected.exceptionOrNull()?.message, actual.exceptionOrNull()?.message)
                    assertEquals(expected.getOrNull(), actual.getOrNull())
                }
            }
        }
    }
}
