package app.smallthingz.bettermail

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal object OAuthForeground {
    val leases = OAuthLeaseRegistry(SystemClock::elapsedRealtime) { UUID.randomUUID().toString() }
    private const val EXTRA_LEASE = "opaque_sign_in_lease"
    fun intent(context: Context, lease: OAuthLeaseRegistry.Lease) =
        Intent(context, OAuthForegroundService::class.java).putExtra(EXTRA_LEASE, lease.id)
    fun idFromIntent(intent: Intent?) = intent?.getStringExtra(EXTRA_LEASE)
        ?.takeIf { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }

    /** Called only from the visible Activity before launching its external browser. */
    suspend fun promoteAndClaimBrowser(context: Context, id: String): Boolean {
        val lease = leases.find(id) ?: return false
        if (leases.requestService(lease)) {
            try { context.startForegroundService(intent(context, lease)) }
            catch (_: RuntimeException) {
                cancel(context, lease)
                return false
            }
        }
        val ready = withTimeoutOrNull(5_000L) { lease.promoted.await() } == true
        if (!ready) { cancel(context, lease); return false }
        return leases.claimBrowser(lease)
    }

    fun cancel(context: Context, lease: OAuthLeaseRegistry.Lease) {
        val promoted = leases.wasPromoted(lease)
        if (leases.cancel(lease) && promoted) runCatching { context.stopService(intent(context, lease)) }
    }
    fun stopProtection(context: Context, lease: OAuthLeaseRegistry.Lease) {
        if (!leases.owns(lease)) return
        leases.cancel(lease)
        runCatching { context.stopService(intent(context, lease)) }
    }
    /** Release only after the serialized native pending listener is retired. */
    fun finish(context: Context, lease: OAuthLeaseRegistry.Lease) {
        val promoted = leases.wasPromoted(lease)
        if (leases.release(lease) && promoted) runCatching { context.stopService(intent(context, lease)) }
    }
}

/** Short, explicitly user-initiated foreground protection for the in-process
 * loopback sign-in listener. Never restart a dead process or retain an account. */
class OAuthForegroundService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var owned: OAuthLeaseRegistry.Lease? = null
    private val starts = OAuthServiceStarts()
    private var expiry: Runnable? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        starts.observe(startId)
        val id = OAuthForeground.idFromIntent(intent)
        val lease = id?.let(OAuthForeground.leases::find)
        if (id == null) {
            if (owned == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (lease == null && owned != null) {
            // Android delivered a newer startId even though this intent does
            // not own the lease. Stop by that latest ID without extending it.
            return START_NOT_STICKY
        }
        if (owned === lease && lease != null) {
            return START_NOT_STICKY
        }
        expiry?.let(handler::removeCallbacks)
        expiry = null
        owned = lease
        starts.acquire(startId)
        try {
            val manager = getSystemService(NotificationManager::class.java)
                ?: throw IllegalStateException("notification manager unavailable")
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL, "Sign-in", NotificationManager.IMPORTANCE_LOW))
            val resume = PendingIntent.getActivity(this, 0,
                Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle("BetterMail sign-in")
                .setContentText("Waiting for secure sign-in to finish")
                .setContentIntent(resume).setOngoing(true).setOnlyAlertOnce(true).build()
            // The system requires a started FGS to promote promptly, even if
            // its user cancelled before onStartCommand ran. Promote only the
            // generic notification, then immediately retire a stale request.
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            } else startForeground(NOTIFICATION, notification)
            if (lease == null || !OAuthForeground.leases.promote(lease)) {
                retire(startId)
                return START_NOT_STICKY
            }
            // Stop ourselves before the platform's short-service timeout,
            // including on Android versions that have no onTimeout callback.
            expiry = Runnable { if (owned === lease) retire(starts.latest) }.also {
                handler.postDelayed(it, minOf(175_000L, OAuthForeground.leases.remaining(lease)))
            }
        } catch (_: RuntimeException) {
            retire(startId)
        }
        return START_NOT_STICKY
    }

    private fun retire(startId: Int) {
        if (!starts.isLatest(startId)) return
        val lease = owned
        owned = null
        starts.reset()
        expiry?.let(handler::removeCallbacks)
        expiry = null
        lease?.let { OAuthForeground.leases.cancel(it) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }
    override fun onTimeout(startId: Int) {
        starts.timeoutStopId(startId)?.let(::retire)
    }
    override fun onTimeout(startId: Int, fgsType: Int) {
        starts.timeoutStopId(startId)?.let(::retire)
    }
    override fun onDestroy() {
        val lease = owned
        owned = null
        starts.reset()
        expiry?.let(handler::removeCallbacks)
        expiry = null
        lease?.let { OAuthForeground.leases.cancel(it) }
        super.onDestroy()
    }
    companion object {
        private const val CHANNEL = "sign-in"
        private const val NOTIFICATION = 11847
    }
}
