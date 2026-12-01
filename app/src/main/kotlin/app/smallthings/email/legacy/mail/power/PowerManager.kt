package app.smallthings.email.legacy.mail.power

interface PowerManager {
    fun newWakeLock(tag: String): WakeLock
}
