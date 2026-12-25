package app.smallthings.email.core.common.cache

import app.smallthings.email.core.testing.TestClock
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.ExperimentalTime
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

data class CacheTestData<KEY : Any, VALUE : Any?>(
    val name: String,
    val createCache: () -> Cache<KEY, VALUE>,
) {
    override fun toString(): String = name
}

@RunWith(Parameterized::class)
class CacheTest(data: CacheTestData<Any, Any?>) {

    private val testSubject = data.createCache()

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun data(): Collection<CacheTestData<Any, Any?>> {
            return listOf(
                CacheTestData("InMemoryCache") { InMemoryCache() },
                CacheTestData("ExpiringCache") {
                    @OptIn(ExperimentalTime::class)
                    ExpiringCache(TestClock(), InMemoryCache())
                },
                CacheTestData("SynchronizedCache") { SynchronizedCache(InMemoryCache()) },
            )
        }

        const val KEY = "key"
        const val VALUE = "value"
    }

    @Test
    fun `get should return null with empty cache`() {
        assertThat(testSubject[KEY]).isNull()
    }

    @Test
    fun `set should add entry with empty cache`() {
        testSubject[KEY] = VALUE

        assertThat(testSubject[KEY]).isEqualTo(VALUE)
    }

    @Test
    fun `set should overwrite entry when already present`() {
        testSubject[KEY] = VALUE

        testSubject[KEY] = "$VALUE changed"

        assertThat(testSubject[KEY]).isEqualTo("$VALUE changed")
    }

    @Test
    fun `hasKey should answer no with empty cache`() {
        assertThat(testSubject.hasKey(KEY)).isFalse()
    }

    @Test
    fun `hasKey should answer yes when cache has entry`() {
        testSubject[KEY] = VALUE

        assertThat(testSubject.hasKey(KEY)).isTrue()
    }

    @Test
    fun `clear should empty cache`() {
        testSubject[KEY] = VALUE

        testSubject.clear()

        assertThat(testSubject[KEY]).isNull()
    }
}

class ExpiringCacheTest {

    @OptIn(ExperimentalTime::class)
    private val clock = TestClock()

    @OptIn(ExperimentalTime::class)
    private val testSubject: Cache<String, String> = ExpiringCache(clock, InMemoryCache())

    @Test
    fun `get should return null when entry present and cache expired`() {
        testSubject[KEY] = VALUE
        clock.advanceTimeBy(CACHE_TIME_VALIDITY_DURATION)

        val result = testSubject[KEY]

        assertThat(result).isNull()
    }

    @Test
    fun `set should clear cache and add new entry when cache expired`() {
        testSubject[KEY] = VALUE
        clock.advanceTimeBy(CACHE_TIME_VALIDITY_DURATION)

        testSubject[KEY + 1] = "$VALUE changed"

        assertThat(testSubject[KEY]).isNull()
        assertThat(testSubject[KEY + 1]).isEqualTo("$VALUE changed")
    }

    @Test
    fun `hasKey should answer no when cache has entry and validity expired`() {
        testSubject[KEY] = VALUE
        clock.advanceTimeBy(CACHE_TIME_VALIDITY_DURATION)

        assertThat(testSubject.hasKey(KEY)).isFalse()
    }

    @Test
    fun `should keep cache when time progresses within expiration`() {
        testSubject[KEY] = VALUE
        clock.advanceTimeBy(CACHE_TIME_VALIDITY_DURATION.minus(1L.milliseconds))

        assertThat(testSubject[KEY]).isEqualTo(VALUE)
    }

    @Test
    fun `should empty cache after time progresses to expiration`() {
        testSubject[KEY] = VALUE

        clock.advanceTimeBy(CACHE_TIME_VALIDITY_DURATION)

        assertThat(testSubject[KEY]).isNull()
    }

    private companion object {
        const val KEY = "key"
        const val VALUE = "value"
        val CACHE_TIME_VALIDITY_DURATION = 30_000L.milliseconds
    }
}

@OptIn(ExperimentalTime::class)
class TimeLimitedCacheTest {

    private val clock = TestClock()
    private val cache = TimeLimitedCache<String, String>(clock = clock)

    @Test
    fun `getValue should return null when entry present and expired`() {
        // Arrange
        cache.set(key = KEY, value = VALUE, expiresIn = EXPIRES_IN)
        clock.advanceTimeBy(EXPIRES_IN + 1.milliseconds)

        // Act
        val result = cache.getValue(KEY)

        // Assert
        assertThat(result).isNull()
    }

    @Test
    fun `hasKey should answer false when cache has entry and validity expired`() {
        // Arrange
        cache.set(key = KEY, value = VALUE, expiresIn = EXPIRES_IN)
        clock.advanceTimeBy(EXPIRES_IN + 1.milliseconds)

        // Act
        val result = cache.hasKey(KEY)

        // Assert
        assertThat(result).isFalse()
    }

    @Test
    fun `should keep cache when time progresses within expiration`() {
        // Arrange
        cache.set(key = KEY, value = VALUE, expiresIn = EXPIRES_IN)
        clock.advanceTimeBy(EXPIRES_IN - 1.milliseconds)

        // Act
        val result = cache.getValue(KEY)

        // Assert
        assertThat(result).isEqualTo(VALUE)
    }

    @Test
    fun `clearExpired should remove only expired entries`() {
        // Arrange
        cache.set(key = KEY, value = VALUE, expiresIn = EXPIRES_IN)
        cache.set(key = KEY_2, value = VALUE_2, expiresIn = EXPIRES_IN * 2)
        clock.advanceTimeBy(EXPIRES_IN + 1.milliseconds)

        // Act
        cache.clearExpired()

        // Assert
        assertThat(cache.getValue(KEY)).isNull()
        assertThat(cache.getValue(KEY_2)).isEqualTo(VALUE_2)
    }

    @Test
    fun `get should return Entry with correct metadata when not expired`() {
        // Arrange
        cache.set(key = KEY, value = VALUE, expiresIn = EXPIRES_IN)

        // Act
        val entry = cache[KEY]

        // Assert
        assertThat(entry).isNotNull()
        entry!!
        assertThat(entry.value).isEqualTo(VALUE)
        assertThat(entry.expiresIn).isEqualTo(EXPIRES_IN)
        assertThat(entry.expiresAt).isEqualTo(entry.creationTime + EXPIRES_IN)
    }

    private companion object {
        const val KEY = "key"
        const val KEY_2 = "key2"
        const val VALUE = "value"
        const val VALUE_2 = "value2"
        val EXPIRES_IN: Duration = 500.milliseconds
    }
}
