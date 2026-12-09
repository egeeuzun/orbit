package com.orbit.browser.data

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.orbit.browser.browser.OrbitWebView
import com.orbit.browser.util.UrlUtils

/**
 * Tek bir sitenin (alt alan adları dahil) çerezleri ve depolaması.
 *
 * WebView'de alan adına göre çerez silme API'si yok: site için görünen
 * çerezler okunup her biri süresi geçmiş olarak yeniden yazılır. Yalnızca
 * belirli bir yola (Path) bağlı çerezler kökten görünmediği için kalabilir;
 * bunlar da oturum sonunda ya da genel temizlikte gider.
 */
object SiteData {

    /** Görünümün profiline ait çerez yöneticisi (gizli sekmede ayrı profil). */
    fun cookiesFor(web: WebView?): CookieManager =
        (web as? OrbitWebView)?.cookies ?: CookieManager.getInstance()

    fun storageFor(web: WebView?): WebStorage {
        if (web != null && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            try {
                return WebViewCompat.getProfile(web).webStorage
            } catch (_: Throwable) {
            }
        }
        return WebStorage.getInstance()
    }

    /** Sitenin şu an görünen çerez sayısı (ana bilgisayar ve sitenin kökü). */
    fun cookieCount(host: String, cookies: CookieManager): Int = list(host, cookies).size

    /** Görüntülenen tek çerez: WebView yalnızca ad ve değeri verir. */
    data class Cookie(val host: String, val name: String, val value: String)

    /**
     * Sitenin şu an görünen çerezleri. Her çerez onu ilk gösteren ana
     * bilgisayarla listelenir (ana bilgisayar → www → site kökü).
     */
    fun list(host: String, cookies: CookieManager): List<Cookie> {
        val seen = HashSet<String>()
        val out = ArrayList<Cookie>()
        for (h in candidateHosts(host, emptyList())) {
            for (scheme in arrayOf("https", "http")) {
                val raw = cookies.getCookie("$scheme://$h/") ?: continue
                for (part in raw.split(';')) {
                    val p = part.trim()
                    if (p.isEmpty()) continue
                    val name = p.substringBefore('=')
                    val value = if ('=' in p) p.substringAfter('=') else ""
                    if (seen.add("$name=$value")) out.add(Cookie(h, name, value))
                }
            }
        }
        return out
    }

    /** Tek bir çerezi siler (ana bilgisayara özel ve alan geneli biçimleriyle). */
    fun delete(host: String, name: String, cookies: CookieManager) {
        val site = UrlUtils.site(host)
        for (h in candidateHosts(host, emptyList())) expireOne(cookies, h, site, name)
        cookies.flush()
    }

    private fun expireOne(cookies: CookieManager, h: String, site: String, name: String) {
        for (scheme in arrayOf("https", "http")) {
            val url = "$scheme://$h/"
            val secure = if (scheme == "https") "; Secure" else ""
            val base = "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/$secure"
            cookies.setCookie(url, base)
            cookies.setCookie(url, "$base; Domain=$h")
            cookies.setCookie(url, "$base; Domain=.$site")
        }
    }

    /** Desteklenmeyen WebView'de açık sayfanın kendi depolamasını siler. */
    const val CLEAR_PAGE_STORAGE_JS =
        "try{localStorage.clear()}catch(e){}try{sessionStorage.clear()}catch(e){}" +
            "try{caches.keys().then(function(k){k.forEach(function(n){caches.delete(n)})})}catch(e){}" +
            "try{indexedDB.databases().then(function(d){d.forEach(function(x){indexedDB.deleteDatabase(x.name)})})}catch(e){}"

    val fullSiteClear: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)

    /**
     * Sitenin çerezlerini ve depolamasını (localStorage, IndexedDB, önbellek
     * depoları) siler; [done] ana iş parçacığında, silinen çerez sayısıyla.
     */
    fun clear(host: String, cookies: CookieManager, storage: WebStorage, done: ((Int) -> Unit)? = null) {
        if (host.isEmpty()) {
            done?.invoke(0)
            return
        }
        // Yeni WebView: site (eTLD+1, Chromium'un kendi listesiyle) için
        // çerezler + localStorage + IndexedDB + önbellek tek çağrıda.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            val count = cookieCount(host, cookies)
            try {
                WebStorageCompat.deleteBrowsingDataForSite(storage, host) { done?.invoke(count) }
                return
            } catch (_: Throwable) {
                // Aşağıdaki elle silme yoluna düş.
            }
        }
        val site = UrlUtils.site(host)
        // Eski WebView. `deleteOrigin` localStorage'ı kapsamıyor; açık
        // sayfadaki localStorage çağıran tarafından ayrıca silinmeli.
        // Çerezler hemen (kapanışta süreç geri çağrıyı beklemeden ölebilir).
        val removed = expireCookies(candidateHosts(host, emptyList()), site, cookies)
        cookies.flush()
        for (h in setOf(host, site, "www.$site")) {
            storage.deleteOrigin("https://$h")
            storage.deleteOrigin("http://$h")
        }
        // Alt alan adlarının depolaması ve çerezleri: kayıtlı kökenlerden.
        storage.getOrigins { map ->
            val originHosts = ArrayList<String>()
            (map as? Map<*, *>)?.keys?.forEach { key ->
                val origin = key?.toString() ?: return@forEach
                val h = UrlUtils.host(origin)
                if (h.isNotEmpty() && UrlUtils.site(h) == site) {
                    originHosts.add(h)
                    storage.deleteOrigin(origin)
                }
            }
            val more = expireCookies(originHosts.toSet() - candidateHosts(host, emptyList()), site, cookies)
            if (more > 0) cookies.flush()
            done?.invoke(removed + more)
        }
    }

    private fun candidateHosts(host: String, extra: List<String>): Set<String> {
        val site = UrlUtils.site(host)
        return LinkedHashSet<String>().apply {
            add(host)
            add(site)
            add("www.$site")
            addAll(extra)
        }
    }

    private fun names(cookies: CookieManager, host: String): List<String> {
        val all = ArrayList<String>()
        for (scheme in arrayOf("https", "http")) {
            val raw = cookies.getCookie("$scheme://$host/") ?: continue
            raw.split(';').mapNotNullTo(all) { part ->
                part.substringBefore('=').trim().takeIf { it.isNotEmpty() }
            }
        }
        return all
    }

    private fun expireCookies(hosts: Set<String>, site: String, cookies: CookieManager): Int {
        val removed = HashSet<String>()
        for (h in hosts) {
            for (name in names(cookies, h).toSet()) {
                removed.add(name)
                expireOne(cookies, h, site, name)
            }
        }
        return removed.size
    }
}
