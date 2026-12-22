package com.orbit.browser.browser

import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Build
import android.os.SystemClock
import android.webkit.WebView
import com.orbit.browser.util.LocalHosts
import java.security.MessageDigest

/**
 * Kullanıcının "Yine de devam et" dediği sertifika hataları. Yalnızca
 * bellekte durur; süreç bitince unutulur, diske hiç yazılmaz.
 *
 * İstisna ana bilgisayar + port ve sertifikanın kendisine (SHA-256) bağlıdır:
 * başka bir sertifika gelirse yeniden sorulur. Gizli sekmelerin listesi
 * ayrıdır ve gizli oturumla birlikte silinir.
 *
 * WebView `proceed()` kararını kendi de saklar (profil başına, süreç boyunca)
 * ve açık TLS bağlantılarını yeniden kullanır; ikisinde de
 * `onReceivedSslError` bir daha gelmez. Bu yüzden:
 *  - uyarı simgesi geri çağrıya değil, sayfanın sertifikasına bakar
 *    ([isUntrusted]);
 *  - kaldırılan istisna bir süre [suspect] ile istek ağa çıkmadan yakalanır.
 */
object SslExceptions {

    private class Accepted(val fingerprint: String, val error: SslError)
    private class Revoked(val error: SslError, val at: Long)

    private class Store {
        /** Anahtar: `ana bilgisayar:port`. */
        val accepted = HashMap<String, Accepted>()
        val revoked = HashMap<String, Revoked>()
    }

    private val normal = Store()
    private val private = Store()
    private fun store(incognito: Boolean) = if (incognito) private else normal

    /**
     * Hatasına rağmen kabul edilmiş sertifikalar: ana bilgisayar özeti →
     * parmak izleri. İstisna kaldırılsa da süreç boyunca kalır, çünkü WebView
     * o sertifikayla sayfa göstermeyi sürdürebilir. Port tutulmaz: WebView'in
     * kararı da portu ayırt etmez. Adresler okunur hâlde saklanmaz.
     */
    private val flagged = HashMap<String, HashSet<String>>()

    /** İstek yolundaki ucuz ön denetim; false ise [suspect] çağrılmaz. */
    @Volatile
    var hasSuspects = false
        private set

    /** Kapatılamayan TLS bağlantılarının (Chromium: boşta en çok 5 dk) ömrü. */
    private const val REVOKED_MS = 10 * 60 * 1000L

    private fun key(url: String?): String? {
        if (url == null || !url.startsWith("https://", true) && !url.startsWith("wss://", true)) return null
        val hp = LocalHosts.parse(url) ?: return null
        return hp.host + ":" + (if (hp.port < 0) 443 else hp.port)
    }

    /** Kullanıcı devam etmeyi seçti. Parmak izi okunamıyorsa istisna eklenmez. */
    @Synchronized
    fun allow(incognito: Boolean, error: SslError): Boolean {
        val key = key(error.url) ?: return false
        val fp = fingerprint(error.certificate) ?: return false
        store(incognito).accepted[key] = Accepted(fp, error)
        store(incognito).revoked.remove(key)
        flag(key, fp)
        refreshSuspects()
        return true
    }

    /** Hata, kabul edilmiş bir istisnayla birebir aynı yer ve sertifika için mi. */
    @Synchronized
    fun isAllowed(incognito: Boolean, error: SslError): Boolean {
        val key = key(error.url) ?: return false
        val entry = store(incognito).accepted[key] ?: return false
        return entry.fingerprint == fingerprint(error.certificate)
    }

    /** [url] için geçerli istisnanın hatası; yoksa null. */
    @Synchronized
    fun errorFor(incognito: Boolean, url: String): SslError? =
        key(url)?.let { store(incognito).accepted[it]?.error }

    /** Çağıran ayrıca `WebView.clearSslPreferences` ile WebView'in kararını siler. */
    @Synchronized
    fun revoke(incognito: Boolean, url: String) {
        val key = key(url) ?: return
        val store = store(incognito)
        store.accepted.remove(key)?.let {
            store.revoked[key] = Revoked(it.error, SystemClock.elapsedRealtime())
        }
        refreshSuspects()
    }

    /** Bütün istisnaları kaldırır. @return kaldırılan var mıydı */
    @Synchronized
    fun clear(): Boolean {
        val had = normal.accepted.isNotEmpty() || private.accepted.isNotEmpty()
        revokeAll(normal)
        revokeAll(private)
        refreshSuspects()
        return had
    }

    /**
     * Gizli oturum bitti. Ayrı profil varsa ağ bağlantıları da onunla gider;
     * yoksa ([sharedNetwork]) normal sekmelere geçmesin diye bir süre izlenir.
     * @return kaldırılan var mıydı
     */
    @Synchronized
    fun endPrivateSession(sharedNetwork: Boolean): Boolean {
        val had = private.accepted.isNotEmpty()
        if (sharedNetwork) {
            revokeAll(private)
        } else {
            private.accepted.clear()
            private.revoked.clear()
        }
        refreshSuspects()
        return had
    }

    private fun revokeAll(store: Store) {
        val now = SystemClock.elapsedRealtime()
        for ((key, entry) in store.accepted) store.revoked[key] = Revoked(entry.error, now)
        store.accepted.clear()
    }

    /**
     * [url], WebView'in bize sormadan açabileceği ama bu sekmede izin
     * verilmemiş bir yere mi gidiyor: istisnası az önce kaldırılmış, ya da
     * (gizli profil desteklenmiyorsa) yalnızca öbür tür sekmede kabul
     * edilmiş. Öyleyse gösterilecek hata döner. Arka plan iş parçacığından
     * çağrılır.
     */
    @Synchronized
    fun suspect(incognito: Boolean, url: String): SslError? {
        val key = key(url) ?: return null
        val own = store(incognito)
        if (own.accepted.containsKey(key)) return null
        val now = SystemClock.elapsedRealtime()
        var purged = false
        for (s in arrayOf(normal, private)) {
            purged = s.revoked.values.removeAll { now - it.at > REVOKED_MS } || purged
        }
        if (purged) refreshSuspects()
        var error = own.revoked[key]?.error
        if (error == null && !IncognitoProfiles.supported) {
            val other = store(!incognito)
            error = other.accepted[key]?.error ?: other.revoked[key]?.error
        }
        return error?.let { SslError(it.primaryError, it.certificate, url) }
    }

    private fun refreshSuspects() {
        hasSuspects = normal.revoked.isNotEmpty() || private.revoked.isNotEmpty() ||
            (normal.accepted.isNotEmpty() || private.accepted.isNotEmpty()) && !IncognitoProfiles.supported
    }

    /**
     * Gösterilen sayfa, hatasına rağmen kabul edilmiş bir sertifikayla mı
     * açıldı. Sertifikadan okunduğu için yenileme, geri/ileri ve WebView'in
     * sessizce geçirdiği yüklemelerde de doğrudur. Belli değilse (sayfa henüz
     * açılmadı, sekme uyuyor) güvenilmez sayılır.
     */
    @Synchronized
    fun isUntrusted(url: String, web: WebView?): Boolean {
        if (flagged.isEmpty()) return false
        val host = key(url)?.substringBeforeLast(':') ?: return false
        val certs = flagged[digest(host.toByteArray())] ?: return false
        val shown = web?.url?.let { key(it) }?.substringBeforeLast(':')
        if (shown != host) return true
        val fp = fingerprint(web.certificate) ?: return true
        return fp in certs
    }

    private fun flag(key: String, fingerprint: String) {
        flagged.getOrPut(digest(key.substringBeforeLast(':').toByteArray())) { HashSet() }.add(fingerprint)
    }

    /** SHA-256 parmak izi, iki noktalı onaltılık; sertifika okunamıyorsa null. */
    fun fingerprint(cert: SslCertificate?): String? = try {
        val der: ByteArray? = when {
            cert == null -> null
            Build.VERSION.SDK_INT >= 29 -> cert.x509Certificate?.encoded
            else -> SslCertificate.saveState(cert)?.getByteArray("x509-certificate")
        }
        der?.takeIf { it.isNotEmpty() }?.let(::digest)
    } catch (_: Throwable) {
        null
    }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(":") { "%02X".format(it) }
}
