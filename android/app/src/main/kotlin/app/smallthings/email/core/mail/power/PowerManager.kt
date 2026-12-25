package app.smallthings.email.legacy.mail.power

interface PowerManager {
    fun newWakeLock(tag: String): WakeLock
}

interface WakeLock {
    fun acquire(timeout: Long)
    fun acquire()
    fun setReferenceCounted(counted: Boolean)
    fun release()
}
