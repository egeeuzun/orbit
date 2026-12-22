package com.orbit.browser.browser

import android.webkit.WebViewClient

/** Ana belgenin açılamaması; sekmeye aittir ([Tab.loadError]). */
class LoadError(val url: String, val kind: Kind, /** Teknik kod, olduğu gibi gösterilir. */ val code: String) {

    enum class Kind { OFFLINE, NOT_FOUND, CONNECTION, GENERIC }

    /**
     * Yeni bir gezinme yola çıktı. Hata hemen silinmez: yeni sayfa gelene
     * kadar WebView'in kendi hata sayfası görünüp kaybolmasın.
     */
    @Volatile
    var stale = false

    companion object {
        fun of(url: String, errorCode: Int, description: String, online: Boolean): LoadError {
            val kind = when {
                !online || description.contains("INTERNET_DISCONNECTED") -> Kind.OFFLINE
                errorCode == WebViewClient.ERROR_HOST_LOOKUP -> Kind.NOT_FOUND
                errorCode == WebViewClient.ERROR_TIMEOUT || errorCode == WebViewClient.ERROR_CONNECT ||
                    errorCode == WebViewClient.ERROR_IO ||
                    errorCode == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE ||
                    description.contains("CONNECTION_") || description.contains("TIMED_OUT") -> Kind.CONNECTION
                else -> Kind.GENERIC
            }
            val code = if (description.startsWith("net::")) description.removePrefix("net::") else errorCode.toString()
            return LoadError(url, kind, code)
        }
    }
}
