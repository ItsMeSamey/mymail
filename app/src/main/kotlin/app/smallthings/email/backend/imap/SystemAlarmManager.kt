package app.smallthings.email.legacy.backend.imap

interface SystemAlarmManager {
    /** Replace atomically: a scheduling failure must leave the previous arm intact. */
    fun setAlarm(triggerTime: Long, callback: () -> Unit)
    fun cancelAlarm()
    fun now(): Long
}
