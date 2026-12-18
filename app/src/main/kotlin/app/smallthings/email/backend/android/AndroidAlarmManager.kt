package app.smallthings.email.legacy.backends

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.SystemClock
import androidx.core.app.AlarmManagerCompat
import androidx.core.content.ContextCompat
import app.smallthings.email.legacy.backend.imap.SystemAlarmManager
import app.smallthings.email.legacy.logging.Log
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private const val TAG = "AndroidAlarmManager"
private const val ALARM_ACTION = "app.smallthings.email.legacy.backends.ALARM"
private const val SCHEME = "email-idle"

class AndroidAlarmManager(
    private val context: Context,
    private val alarmManager: AlarmManager,
    backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SystemAlarmManager {
    private val scope = CoroutineScope(SupervisorJob() + backgroundDispatcher)
    private class Arm(val token: Uri, val operation: PendingIntent, val callback: () -> Unit)
    private var current: Arm? = null

    init {
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action != ALARM_ACTION) return
                    val callback = claim(intent.data) ?: return
                    scope.launch { callback() }
                }
            },
            IntentFilter(ALARM_ACTION).apply { addDataScheme(SCHEME) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    // Comparing and clearing must be one operation with respect to cancel and replace.
    @Synchronized
    private fun claim(token: Uri?): (() -> Unit)? {
        val arm = current ?: return null
        if (arm.token != token) return null
        current = null
        return arm.callback
    }

    @Synchronized
    override fun setAlarm(triggerTime: Long, callback: () -> Unit) {
        // Intent extras do not distinguish PendingIntents. Use an immutable data URI
        // unique across arms and process restarts, including already queued broadcasts.
        val token = Uri.fromParts(SCHEME, UUID.randomUUID().toString(), null)
        val intent = Intent(ALARM_ACTION, token).setPackage(context.packageName)
        val operation = requireNotNull(PendingIntent.getBroadcast(context, 1, intent, PendingIntent.FLAG_IMMUTABLE))
        val next = Arm(token, operation, callback)
        try {
            AlarmManagerCompat.setExactAndAllowWhileIdle(
                alarmManager, AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerTime, operation,
            )
        } catch (failure: RuntimeException) {
            retire(operation)
            throw failure
        }
        val previous = current
        current = next
        previous?.let { retire(it.operation) }
    }

    @Synchronized
    override fun cancelAlarm() {
        val arm = current ?: return
        current = null
        retire(arm.operation)
    }

    private fun retire(operation: PendingIntent) {
        // A failed binder call must not restore ownership or undo a successful swap.
        try {
            alarmManager.cancel(operation)
        } catch (_: RuntimeException) {
            Log.w(TAG, "Could not cancel retired alarm")
        }
        try {
            operation.cancel()
        } catch (_: RuntimeException) {
            Log.w(TAG, "Could not invalidate retired alarm operation")
        }
    }

    override fun now(): Long = SystemClock.elapsedRealtime()
}
