package app.smallthings.email.legacy.backends

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AndroidAlarmManagerTest {
    @Test
    fun retiredBroadcastCannotConsumeReplacementEvenIfSystemCancellationFails() {
        val context = RuntimeEnvironment.getApplication()
        val system = mock<AlarmManager>()
        val alarms = AndroidAlarmManager(context, system, Dispatchers.Unconfined)
        val calls = mutableListOf<Int>()
        fun scheduled(time: Long): PendingIntent {
            val operation = argumentCaptor<PendingIntent>()
            verify(system).setExactAndAllowWhileIdle(
                eq(AlarmManager.ELAPSED_REALTIME_WAKEUP), eq(time), operation.capture(),
            )
            return operation.firstValue
        }
        fun deliver(intent: Intent) {
            context.sendBroadcast(Intent(intent))
            shadowOf(Looper.getMainLooper()).idle()
        }

        alarms.setAlarm(500_000L) { calls.add(1) }
        val old = scheduled(500_000L)
        val stale = Intent(shadowOf(old).savedIntent)
        doThrow(SecurityException()).whenever(system).cancel(old)
        alarms.setAlarm(200_000L) { calls.add(2) }
        val live = scheduled(200_000L)
        val fresh = Intent(shadowOf(live).savedIntent)
        assertNotEquals(stale.data, fresh.data)
        verify(system).cancel(old)
        deliver(stale)
        assertEquals(emptyList<Int>(), calls)
        deliver(fresh)
        deliver(fresh)
        assertEquals(listOf(2), calls)
        alarms.setAlarm(800_000L) { calls.add(3) }
        val last = scheduled(800_000L)
        val queued = Intent(shadowOf(last).savedIntent)
        alarms.cancelAlarm()
        verify(system).cancel(last)
        deliver(queued)
        assertEquals(listOf(2), calls)
    }
}
