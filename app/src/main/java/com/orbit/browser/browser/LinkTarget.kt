package com.orbit.browser.browser

import android.os.Handler
import android.os.Looper
import android.webkit.WebView

/** Sayfada son dokunulan bağlantı ve/veya görsel. */
class LinkTarget(
    /** Bağlantının adresi; dokunulan yer bağlantı değilse null. */
    val url: String?,
    /** Bağlantının görünen metni. */
    val text: String?,
    /** Görselin adresi; dokunulan yer görsel değilse null. */
    val image: String?
) {
    companion object {
        /**
         * `hitTestResult` bağlantı içindeki görselde yalnızca görselin adresini
         * verir; bağlantı adresi ve metni sayfadan eşzamansız istenir.
         * [onResult] ana iş parçacığında çağrılır.
         */
        fun request(web: WebView, onResult: (LinkTarget) -> Unit) {
            val handler = Handler(Looper.getMainLooper()) { msg ->
                val data = msg.peekData()
                fun read(key: String) = data?.getString(key)?.trim()?.takeIf { it.isNotEmpty() }
                onResult(LinkTarget(read("url"), read("title"), read("src")))
                true
            }
            web.requestFocusNodeHref(handler.obtainMessage())
        }
    }
}
