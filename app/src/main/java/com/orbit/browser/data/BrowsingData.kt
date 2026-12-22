package com.orbit.browser.data

import android.content.Context
import java.io.File
import android.webkit.CookieManager
import android.webkit.WebStorage
import com.orbit.browser.browser.FaviconStore
import com.orbit.browser.browser.IncognitoProfiles
import com.orbit.browser.browser.SslExceptions
import com.orbit.browser.util.UrlUtils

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

    /** Geçmiş ve ondan kalan izler; yer imi ve sabit kısayol ikonları kalır. */
    fun clearHistory(context: Context) {
        forgetClosedTabs()
        val db = BrowserDb.get(context)
        db.clearHistory()
        val pinned = Prefs(context).pinnedShortcuts
        FaviconStore.clear(context) {
            (db.bookmarks() + pinned).mapTo(HashSet()) { UrlUtils.host(it.url) }
        }
    }

    fun clear(context: Context, clearHistory: Boolean = true) {
        CookieManager.getInstance().apply {
            removeAllCookies(null)
            flush()
        }
        WebStorage.getInstance().deleteAllData()
        // Sertifika istisnaları: Orbit'in listesi ve WebView'in kendi kararı.
        if (SslExceptions.clear()) IncognitoProfiles.clearSslPreferences(context)
        if (clearHistory) clearHistory(context)
        discardCache(context)
    }

    private const val TRASH = "cleared-"

    /**
     * Önbellek önce yeniden adlandırılıp yerinden kaldırılır (dosya sayısından
     * bağımsız, anlık), dosyalar arka planda silinir. Binlerce küçük dosyayı
     * ana iş parçacığında silmek ekranı donduruyordu. Süreç silme bitmeden
     * kapanırsa kalanı sonraki açılışta [purgeDiscarded] siler.
     */
    private fun discardCache(context: Context) {
        val app = context.applicationContext
        val trash = File(app.cacheDir, TRASH + System.nanoTime())
        trash.mkdirs()
        app.cacheDir.listFiles()?.forEach {
            if (it.name.startsWith(TRASH)) return@forEach
            if (!it.renameTo(File(trash, it.name))) it.deleteRecursively()
        }
        Thread({ purgeDiscarded(app) }, "cache-purge").start()
    }

    /** Arka plan iş parçacığında çağrılır. */
    fun purgeDiscarded(context: Context) {
        context.cacheDir.listFiles()?.forEach {
            if (it.name.startsWith(TRASH)) it.deleteRecursively()
        }
    }
}
