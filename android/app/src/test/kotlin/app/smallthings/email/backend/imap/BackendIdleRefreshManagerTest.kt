package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.mail.store.imap.IdleRefreshTimer
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test

private const val START_TIME = 100_000_000L

class BackendIdleRefreshManagerTest {
    val alarmManager = MockSystemAlarmManager(START_TIME)
    val idleRefreshManager = BackendIdleRefreshManager(alarmManager)

    @Test
    fun `single timer`() {
        val timeout = 15 * 60 * 1000L
        val callback = RecordingCallback()

        idleRefreshManager.startTimer(timeout, callback::alarm)
        alarmManager.advanceTime(timeout)

        assertThat(alarmManager.alarmTimes).isEqualTo(listOf(START_TIME + timeout))
        assertThat(callback.wasCalled).isTrue()
    }

    @Test
    fun `starting two timers in quick succession`() {
        val timeout = 15 * 60 * 1000L
        val callback1 = RecordingCallback()
        val callback2 = RecordingCallback()

        idleRefreshManager.startTimer(timeout, callback1::alarm)
        // Advance clock less than MIN_TIMER_DELTA
        alarmManager.advanceTime(100)
        idleRefreshManager.startTimer(timeout, callback2::alarm)
        alarmManager.advanceTime(timeout)

        assertThat(alarmManager.alarmTimes).isEqualTo(listOf(START_TIME + timeout))
        assertThat(callback1.wasCalled).isTrue()
        assertThat(callback2.wasCalled).isTrue()
    }

    @Test
    fun `starting second timer some time after first should trigger both at initial trigger time`() {
        val timeout = 15 * 60 * 1000L
        val waitTime = 10 * 60 * 1000L
        val callback1 = RecordingCallback()
        val callback2 = RecordingCallback()

        idleRefreshManager.startTimer(timeout, callback1::alarm)
        // Advance clock by more than MIN_TIMER_DELTA but less than 'timeout'
        alarmManager.advanceTime(waitTime)

        assertThat(callback1.wasCalled).isFalse()

        idleRefreshManager.startTimer(timeout, callback2::alarm)
        alarmManager.advanceTime(timeout - waitTime)

        assertThat(alarmManager.alarmTimes).isEqualTo(listOf(START_TIME + timeout))
        assertThat(callback1.wasCalled).isTrue()
        assertThat(callback2.wasCalled).isTrue()
    }

    @Test
    fun `second timer with lower timeout should reschedule alarm`() {
        val timeout1 = 15 * 60 * 1000L
        val timeout2 = 10 * 60 * 1000L
        val callback1 = RecordingCallback()
        val callback2 = RecordingCallback()

        idleRefreshManager.startTimer(timeout1, callback1::alarm)

        assertThat(alarmManager.triggerTime).isEqualTo(START_TIME + timeout1)

        idleRefreshManager.startTimer(timeout2, callback2::alarm)
        alarmManager.advanceTime(timeout2)

        assertThat(alarmManager.alarmTimes).isEqualTo(listOf(START_TIME + timeout1, START_TIME + timeout2))
        assertThat(callback1.wasCalled).isTrue()
        assertThat(callback2.wasCalled).isTrue()
    }

    @Test
    fun `do not trigger timers earlier than necessary`() {
        val timeout1 = 10 * 60 * 1000L
        val timeout2 = 23 * 60 * 1000L
        val callback1 = RecordingCallback()
        val callback2 = RecordingCallback()
        val callback3 = RecordingCallback()

        idleRefreshManager.startTimer(timeout1, callback1::alarm)
        idleRefreshManager.startTimer(timeout2, callback2::alarm)

        alarmManager.advanceTime(timeout1)
        assertThat(callback1.wasCalled).isTrue()
        assertThat(callback2.wasCalled).isFalse()

        idleRefreshManager.startTimer(timeout1, callback3::alarm)

        alarmManager.advanceTime(timeout1)

        assertThat(alarmManager.alarmTimes).isEqualTo(
            listOf(START_TIME + timeout1, START_TIME + timeout2, START_TIME + timeout1 + timeout1),
        )
        assertThat(callback2.wasCalled).isTrue()
        assertThat(callback3.wasCalled).isTrue()
    }

    @Test
    fun `reset timers`() {
        val timeout = 10 * 60 * 1000L
        val callback = RecordingCallback()

        idleRefreshManager.startTimer(timeout, callback::alarm)

        alarmManager.advanceTime(5 * 60 * 1000L)
        assertThat(callback.wasCalled).isFalse()

        idleRefreshManager.resetTimers()

        assertThat(alarmManager.triggerTime).isEqualTo(NO_TRIGGER_TIME)
        assertThat(callback.wasCalled).isTrue()
    }

    @Test
    fun `cancel timer`() {
        val timeout = 10 * 60 * 1000L
        val callback = RecordingCallback()

        val timer = idleRefreshManager.startTimer(timeout, callback::alarm)

        alarmManager.advanceTime(5 * 60 * 1000L)
        timer.cancel()

        assertThat(alarmManager.triggerTime).isEqualTo(NO_TRIGGER_TIME)
        assertThat(callback.wasCalled).isFalse()
    }

    @Test
    fun cancellingEarliestRearmsOnlyTheRemainingDeadlineAndDropsAnOldDelivery() {
        val first = idleRefreshManager.startTimer(120_000L) { error("Cancelled") }
        val stale = requireNotNull(alarmManager.callback)
        val later = RecordingCallback()
        idleRefreshManager.startTimer(900_000L, later::alarm)
        first.cancel()
        assertThat(alarmManager.triggerTime).isEqualTo(START_TIME + 900_000L)
        stale()
        assertThat(later.wasCalled).isFalse()
        assertThat(alarmManager.alarmTimes).isEqualTo(listOf(START_TIME + 120_000L, START_TIME + 900_000L))
        alarmManager.advanceTime(900_000L)
        assertThat(later.wasCalled).isTrue()
    }

    @Test
    fun interleavedDeadlinesRetainCallbackOrderAndHandleIdentityAfterCompaction() {
        val sequence = mutableListOf<Int>()
        val later = idleRefreshManager.startTimer(900_000L) { error("Cancelled") }
        idleRefreshManager.startTimer(120_000L) { sequence.add(1) }
        idleRefreshManager.startTimer(600_000L) { sequence.add(3) }
        idleRefreshManager.startTimer(120_000L) { sequence.add(2) }
        alarmManager.advanceTime(120_000L)
        assertThat(sequence).isEqualTo(listOf(1, 2))
        later.cancel()
        assertThat(alarmManager.triggerTime).isEqualTo(START_TIME + 600_000L)
        alarmManager.advanceTime(480_000L)
        assertThat(sequence).isEqualTo(listOf(1, 2, 3))
        assertThat(alarmManager.triggerTime).isEqualTo(NO_TRIGGER_TIME)
    }

    @Test
    fun failedReplacementKeepsPreviousTimer() {
        val original = RecordingCallback()
        idleRefreshManager.startTimer(900_000L, original::alarm)
        alarmManager.deny = true
        val failure = runCatching {
            idleRefreshManager.startTimer(120_000L) { error("Failed start") }
        }.exceptionOrNull()
        assertThat(failure is SecurityException).isTrue()
        assertThat(alarmManager.triggerTime).isEqualTo(START_TIME + 900_000L)
        alarmManager.advanceTime(900_000L)
        assertThat(original.wasCalled).isTrue()
    }

    @Test
    fun deniedRearmStillDispatchesDueAndRecoversWithoutAnExtraWakeSource() {
        val first = RecordingCallback()
        val second = RecordingCallback()
        idleRefreshManager.startTimer(120_000L, first::alarm)
        idleRefreshManager.startTimer(900_000L, second::alarm)
        alarmManager.deny = true
        alarmManager.advanceTime(120_000L)
        assertThat(first.wasCalled).isTrue()
        assertThat(second.wasCalled).isFalse()
        assertThat(alarmManager.triggerTime).isEqualTo(NO_TRIGGER_TIME)
        alarmManager.deny = false
        idleRefreshManager.resetTimers()
        assertThat(alarmManager.triggerTime).isEqualTo(START_TIME + 900_000L)
        alarmManager.advanceTime(780_000L)
        assertThat(second.wasCalled).isTrue()
    }

    @Test
    fun cancellationRecoversTheRemainingWakeupAfterRearmAccessReturns() {
        val calls = mutableListOf<Int>()
        idleRefreshManager.startTimer(120_000L) { calls.add(1) }
        val cancelled = idleRefreshManager.startTimer(600_000L) { calls.add(2) }
        idleRefreshManager.startTimer(900_000L) { calls.add(3) }
        alarmManager.deny = true
        alarmManager.advanceTime(120_000L)
        assertThat(calls).isEqualTo(listOf(1))
        assertThat(alarmManager.triggerTime).isEqualTo(NO_TRIGGER_TIME)

        alarmManager.deny = false
        cancelled.cancel()
        assertThat(alarmManager.triggerTime).isEqualTo(START_TIME + 900_000L)
        alarmManager.advanceTime(480_000L)
        assertThat(calls).isEqualTo(listOf(1))
        alarmManager.advanceTime(300_000L)
        assertThat(calls).isEqualTo(listOf(1, 3))
        assertThat(alarmManager.triggerTime).isEqualTo(NO_TRIGGER_TIME)
    }

    @Test
    fun `a due timer can cancel another before its callback runs`() {
        val timeout = 24 * 60 * 1000L
        var deliveries = 0
        lateinit var second: IdleRefreshTimer
        val first = idleRefreshManager.startTimer(timeout) {
            deliveries++
            second.cancel()
        }
        second = idleRefreshManager.startTimer(timeout) {
            deliveries++
            first.cancel()
        }

        alarmManager.advanceTime(timeout)

        assertThat(deliveries).isEqualTo(1)
    }
}

class RecordingCallback {
    var wasCalled = false
        private set

    fun alarm() {
        wasCalled = true
    }
}

typealias Callback = () -> Unit
private const val NO_TRIGGER_TIME = -1L

class MockSystemAlarmManager(startTime: Long) : SystemAlarmManager {
    var now = startTime
    var triggerTime = NO_TRIGGER_TIME
    var callback: Callback? = null
    val alarmTimes = mutableListOf<Long>()
    var deny = false

    override fun setAlarm(triggerTime: Long, callback: () -> Unit) {
        if (deny) throw SecurityException()
        this.triggerTime = triggerTime
        this.callback = callback
        alarmTimes.add(triggerTime)
    }

    override fun cancelAlarm() {
        this.triggerTime = NO_TRIGGER_TIME
        this.callback = null
    }

    override fun now(): Long = now

    fun advanceTime(delta: Long) {
        now += delta
        if (now >= triggerTime) {
            trigger()
        }
    }

    private fun trigger() {
        val fired = callback ?: return
        triggerTime = NO_TRIGGER_TIME
        callback = null
        fired()
    }
}
