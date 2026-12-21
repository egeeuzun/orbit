package com.orbit.browser.browser

/**
 * Ana çerçevenin yolda olan gezinmesi. `onReceivedSslError` hatanın ana
 * belgeye mi alt kaynağa mı ait olduğunu söylemez; sekmenin adresiyle
 * karşılaştırmak ise açık sayfadan tıklanan bağlantıda ve http → https
 * yönlendirmesinde yanılıyordu.
 *
 * [requested], istek ağa çıkmadan (dolayısıyla TLS el sıkışmasından) önce
 * `shouldInterceptRequest`te, yönlendirmelerde `shouldOverrideUrlLoading`de
 * yazılır. İlki arka plan iş parçacığında çalışır.
 */
class MainFrameUrl {

    @Volatile private var requested: String? = null
    @Volatile private var committed: String? = null

    fun onRequest(url: String) {
        requested = url
    }

    /** Belge açıldı: aynı adrese giden sonraki istekler artık alt kaynaktır. */
    fun onCommit(url: String) {
        committed = url
        if (same(requested, url)) requested = null
    }

    /**
     * [errorUrl] ana belgenin isteği mi. [started], `onPageStarted`in son
     * adresi: bildirilmeyen yönlendirmeler (ör. POST sonrası 307) için yedek;
     * belge zaten açıldıysa sayılmaz.
     */
    fun matches(errorUrl: String, started: String?): Boolean =
        same(errorUrl, requested) || same(errorUrl, started) && !same(errorUrl, committed)

    companion object {
        /** Çapa (#) dışında aynı adres. */
        fun same(a: String?, b: String?): Boolean =
            !a.isNullOrEmpty() && !b.isNullOrEmpty() &&
                a.substringBefore('#') == b.substringBefore('#')
    }
}
