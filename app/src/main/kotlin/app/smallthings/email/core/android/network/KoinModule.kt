package app.smallthings.email.core.android.network

import android.content.Context
import android.net.ConnectivityManager as AndroidConnectivityManager
import java.util.concurrent.CopyOnWriteArraySet
import org.koin.dsl.module

val coreAndroidNetworkModule = module {
    single { get<Context>().getSystemService(Context.CONNECTIVITY_SERVICE) as AndroidConnectivityManager }
    single<ConnectivityManager> {
        DefaultConnectivityManager(systemConnectivityManager = get(), logger = get())
    }
}

interface ConnectivityManager {
    fun start()
    fun stop()
    fun isNetworkAvailable(): Boolean
    fun addListener(listener: ConnectivityChangeListener)
    fun removeListener(listener: ConnectivityChangeListener)
}

interface ConnectivityChangeListener {
    fun onConnectivityChanged()
    fun onConnectivityLost()
}

internal abstract class ConnectivityManagerBase : ConnectivityManager {
    private val listeners = CopyOnWriteArraySet<ConnectivityChangeListener>()

    @Synchronized
    override fun addListener(listener: ConnectivityChangeListener) {
        listeners.add(listener)
    }

    @Synchronized
    override fun removeListener(listener: ConnectivityChangeListener) {
        listeners.remove(listener)
    }

    @Synchronized
    protected fun notifyOnConnectivityChanged() {
        for (listener in listeners) {
            listener.onConnectivityChanged()
        }
    }

    @Synchronized
    protected fun notifyOnConnectivityLost() {
        for (listener in listeners) {
            listener.onConnectivityLost()
        }
    }
}
