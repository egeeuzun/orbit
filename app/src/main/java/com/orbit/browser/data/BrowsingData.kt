package com.orbit.browser.data

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import com.orbit.browser.browser.IncognitoProfiles
import com.orbit.browser.browser.SslExceptions

/** Çerezler, yerel depolama, geçmiş ve önbellek dosyaları. */
object BrowsingData {

    /** Her temizlikte artar; bellekteki geçmiş kopyaları (kapatılan sekmeler) buna bakar. */
    @Volatile
    var generation = 0
        private set

    /** Geçmiş silindi: kapatılan sekmeler yeniden açılamasın. */
    fun forgetClosedTabs() {
        generation++
    }

    fun clear(context: Context, clearHistory: Boolean = true) {
        if (clearHistory) forgetClosedTabs()
        CookieManager.getInstance().apply {
            removeAllCookies(null)
            flush()
        }
        WebStorage.getInstance().deleteAllData()
        // Sertifika istisnaları: Orbit'in listesi ve WebView'in kendi kararı.
        if (SslExceptions.clear()) IncognitoProfiles.clearSslPreferences(context)
        if (clearHistory) BrowserDb.get(context).clearHistory()
        context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
    }
}
