package com.orbit.browser.browser

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper

/**
 * Ağın geri gelişini bekler. Yalnızca "bağlantı yok" ekranı görünürken
 * kayıtlıdır; [start] ve [stop] ana iş parçacığından, istendiği kadar
 * çağrılabilir.
 */
class NetworkReturn(context: Context, private val onReturn: () -> Unit) {

    private val manager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val main = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private val check = Runnable { if (callback != null && isOnline(manager)) onReturn() }

    fun start() {
        val cm = manager ?: return
        if (callback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                // Geri çağrı başka iş parçacığında; ağ kullanılır hâle gelsin diye de beklenir.
                main.removeCallbacks(check)
                main.postDelayed(check, SETTLE_MS)
            }
        }
        // Android 6.0.0'da kayıt SecurityException atabiliyor; o zaman yalnız "Yeniden dene" kalır.
        try {
            cm.registerNetworkCallback(
                NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb
            )
            callback = cb
        } catch (_: RuntimeException) {
        }
    }

    fun stop() {
        val cb = callback ?: return
        callback = null
        main.removeCallbacks(check)
        try {
            manager?.unregisterNetworkCallback(cb)
        } catch (_: RuntimeException) {
        }
    }

    companion object {
        private const val SETTLE_MS = 1_000L

        fun isOnline(context: Context): Boolean = isOnline(
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        )

        /** Bilinemiyorsa "bağlı" sayılır: yanlışlıkla "internet yok" denmesin. */
        @Suppress("DEPRECATION")
        private fun isOnline(manager: ConnectivityManager?): Boolean = try {
            manager == null || manager.activeNetworkInfo?.isConnected == true
        } catch (_: RuntimeException) {
            true
        }
    }
}
