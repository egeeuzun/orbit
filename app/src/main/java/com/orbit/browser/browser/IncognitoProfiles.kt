package com.orbit.browser.browser

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Gizli sekmelerin ayrı WebView profili.
 *
 * Eskiden gizli sekme normal sekmelerle aynı (varsayılan) profili
 * kullanıyordu: çerezler, IndexedDB, service worker'lar ve site izinleri
 * ortaktı. Gizli sekmede açılan oturum normal sekmede de açık görünüyor,
 * gizli sekme kapanınca da veriler kalıyordu. Yalnızca DOM storage
 * kapatılıyordu, bu da pek çok siteyi bozuyordu.
 *
 * Artık her gizli oturum (ilk gizli sekmenin açılmasından son gizli sekmenin
 * kapanmasına kadar) benzersiz adlı yeni bir profil alır:
 *  - Normal sekmelerle hiçbir site verisi paylaşılmaz.
 *  - Oturum bitince profilin çerezleri ve depolaması hemen silinir; sonraki
 *    gizli sekme yepyeni, boş bir profille başlar.
 *  - `ProfileStore.deleteProfile`, bu süreçte bir kez yüklenmiş profili
 *    silemiyor. Bu yüzden eski profillerin dizinleri bir sonraki açılışta,
 *    henüz hiçbiri yüklenmemişken [purgeStale] ile tamamen silinir.
 *
 * `MULTI_PROFILE`, WebView 123'ten eski sağlayıcılarda yok. Orada gizli sekme
 * eski davranışta kalır ve kullanıcıya çerezlerin ortak olduğu söylenir.
 */
object IncognitoProfiles {

    private const val PREFIX = "orbit-incognito-"
    private const val TAG = "IncognitoProfiles"

    /** Sonuç süreç boyunca değişmez; sağlayıcının özellik listesi bir kez taranır. */
    val supported: Boolean by lazy {
        try {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Gizli sekmelerde seçilen site yakınlaştırmaları (host → yüzde). Diske
     * yazılmaz, böylece gizli sekmede açılan siteler ayarlarda iz bırakmaz;
     * oturum bitince silinir.
     */
    val zoom = HashMap<String, Int>()

    /** Açık gizli oturumun profil adı; gizli sekme yoksa null. */
    private var sessionName: String? = null

    /** Bu süreçte bir gizli WebView'in bağlandığı, henüz bitmemiş bir oturum var mı? */
    val hasSession: Boolean get() = sessionName != null

    /**
     * Yeni gizli WebView'i oturumun profiline bağlar ve o profilin çerez
     * yöneticisini döndürür. Desteklenmiyor ya da bağlanamadıysa null döner
     * (WebView varsayılan profilde kalır).
     *
     * WebView oluşturulur oluşturulmaz, ayarlardan, betiklerden ve ilk
     * gezinmeden önce çağrılmalıdır.
     */
    fun attach(web: WebView): CookieManager? {
        if (!supported) return null
        return try {
            val name = sessionName ?: (PREFIX + System.currentTimeMillis()).also { sessionName = it }
            WebViewCompat.setProfile(web, name)
            ProfileStore.getInstance().getOrCreateProfile(name).cookieManager
        } catch (t: Throwable) {
            // Sekmeyi çökertmek yerine eski kısıtlı moda düşülür (DOM
            // storage kapalı, önbellek yok); çağıran null'a göre davranır.
            Log.w(TAG, "Gizli profil bağlanamadı", t)
            null
        }
    }

    /**
     * Son gizli sekme kapandı: profilin verisi hemen silinir ve sonraki gizli
     * sekme için yeni bir profil açılır. Profilin kendisi bu süreçte
     * silinemediği için diskteki boş kabuğu bir sonraki açılışta gider.
     *
     * HTTP önbelleği de silinir: gizli sekme `LOAD_NO_CACHE`e rağmen önbelleğe
     * yazıyor ve `Profile` API'sinde önbelleği silen bir çağrı yok; yalnızca
     * `WebView.clearCache` (WebView'in profili için) var. Oturumun son
     * WebView'i yok edilmeden önce temizlendiyse [cacheCleared] true verilir.
     * Değilse (son gizli sekme uyutulmuş ya da oluşturucusu ölmüştü, ya da
     * [context] ile tüm sekmeler kapatılıyor) profile bağlı geçici bir WebView
     * üzerinden temizlenir; dosyaları doğrudan silmek, profil yüklüyken
     * çalışan ağ hizmetinin önbellek dizininin altından çekmek olurdu.
     */
    fun endSession(context: Context, cacheCleared: Boolean) {
        zoom.clear()
        com.orbit.browser.data.SitePermissions.clearIncognito()
        val name = sessionName
        sessionName = null
        if (SslExceptions.endPrivateSession(sharedNetwork = !supported) && !supported) {
            clearSslPreferences(context)
        }
        if (!supported) {
            // Ayrı profil yok: gizli sekme varsayılan profilin önbelleğine
            // yazdı. Canlı WebView'deki eski davranışla aynı şekilde temizlenir.
            if (!cacheCleared) clearHttpCache(context, null)
            return
        }
        // Bu oturumda hiç gizli WebView kurulmadıysa silinecek bir şey yok.
        name ?: return
        try {
            ProfileStore.getInstance().getProfile(name)?.let { profile ->
                profile.cookieManager.apply {
                    removeAllCookies(null)
                    flush()
                }
                profile.webStorage.deleteAllData()
                profile.geolocationPermissions.clearAll()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Gizli profil temizlenemedi", t)
        }
        if (!cacheCleared) clearHttpCache(context, name)
    }

    /**
     * [profileName] profilinin (null: varsayılan profil) disk önbelleğini
     * geçici, hiç gezinmemiş bir WebView ile siler. Silme Chromium'da profil
     * düzeyinde ve eşzamansız yürür; WebView'in hemen yok edilmesi onu
     * kesmez (kapanan son gizli sekmede de aynı sıra izleniyordu). Hiçbir
     * sayfa yüklenmez; maliyet görünümün kurulup yok edilmesidir ve gizli
     * oturum başına bir kez, yalnızca son gizli sekmenin WebView'i yoksa
     * ödenir. Başarısız olursa (ya da süreç silme bitmeden ölürse) ayrı
     * profildeki kalıntı bir sonraki açılışta [purgeStale] ile profil
     * dizininin tamamıyla birlikte gider.
     */
    private fun clearHttpCache(context: Context, profileName: String?) =
        withTemporaryWebView(context, profileName) { it.clearCache(true) }

    /**
     * WebView'in sakladığı sertifika kararlarını (`SslErrorHandler.proceed`)
     * varsayılan profilde ve açık gizli oturumun profilinde siler.
     */
    fun clearSslPreferences(context: Context) {
        withTemporaryWebView(context, null) { it.clearSslPreferences() }
        sessionName?.let { name -> withTemporaryWebView(context, name) { it.clearSslPreferences() } }
    }

    private fun withTemporaryWebView(context: Context, profileName: String?, action: (WebView) -> Unit) {
        var temp: WebView? = null
        try {
            temp = WebView(context)
            // Profil, WebView'e başka hiçbir şey yapılmadan önce bağlanmalı.
            if (profileName != null) WebViewCompat.setProfile(temp, profileName)
            action(temp)
        } catch (t: Throwable) {
            Log.w(TAG, "Profil verisi silinemedi", t)
        } finally {
            try {
                temp?.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Önceki çalıştırmalardan (ya da çökmeden) kalan gizli profilleri siler.
     * Bu süreçte henüz yüklenmemiş olmaları gerektiği için açılışta, ilk
     * gizli sekmeden bağımsız olarak çağrılır. Açık oturumun profiline
     * dokunulmaz.
     */
    fun purgeStale() {
        if (!supported) return
        try {
            val store = ProfileStore.getInstance()
            for (name in store.allProfileNames) {
                if (!name.startsWith(PREFIX) || name == sessionName) continue
                try {
                    store.deleteProfile(name)
                } catch (t: Throwable) {
                    Log.w(TAG, "Eski gizli profil silinemedi: $name", t)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Gizli profiller listelenemedi", t)
        }
    }
}
