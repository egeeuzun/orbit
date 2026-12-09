package com.orbit.browser.data

import android.content.Context
import com.orbit.browser.util.UrlUtils
import java.io.File

/**
 * Sitelerin diskte gerçekten kapladığı depolama.
 *
 * `WebStorage.getOrigins()`'in verdiği kullanım güvenilir değil: Chromium,
 * önbellekteki başka kökenli (opaque) yanıtların boyutunu gizlilik için
 * kasten şişiriyor (yanıt başına ~7 MB). Emülatörde diskte 11 MB tutan
 * developer.android.com için 545 MB gösteriyordu. Bu yüzden boyut WebView'ın
 * kendi klasöründen okunur:
 *  - IndexedDB: klasör adı kökeni taşır (`https_github.com_0.indexeddb.leveldb`);
 *  - Service Worker önbelleği: her klasörün `index.txt` dosyasında köken yazar.
 * localStorage tek, ortak (sıkıştırılmış) bir veritabanında durduğu için
 * siteye bölünemez; o yüzden sayılmaz (köken başına en fazla ~5 MB).
 *
 * Yalnız varsayılan profil (gizli sekmeler sayılmaz). Yeni WebView'lar
 * veriyi `app_webview/Default` altında, eskiler doğrudan `app_webview`
 * altında tutar; ikisine de bakılır.
 */
object SiteStorageScan {

    class Usage {
        var indexedDb = 0L
        var cache = 0L
        val total: Long get() = indexedDb + cache
    }

    private val ORIGIN_RE = Regex("https?://[A-Za-z0-9.\\-]+(?::\\d+)?")

    /** Site (eTLD+1) → kullanım. Arka plan iş parçacığında çağrılmalı. */
    fun scan(context: Context): Map<String, Usage> {
        val out = HashMap<String, Usage>()
        val root = File(context.applicationInfo.dataDir, "app_webview")
        val base = File(root, "Default").takeIf { it.isDirectory } ?: root

        File(base, "IndexedDB").listFiles()?.forEach { dir ->
            val host = indexedDbHost(dir.name) ?: return@forEach
            out.getOrPut(UrlUtils.site(host)) { Usage() }.indexedDb += sizeOf(dir)
        }
        File(base, "Service Worker/CacheStorage").listFiles()?.forEach { dir ->
            val index = File(dir, "index.txt")
            if (!index.isFile || index.length() > 64 * 1024) return@forEach
            val origin = runCatching {
                ORIGIN_RE.find(String(index.readBytes(), Charsets.ISO_8859_1))?.value
            }.getOrNull() ?: return@forEach
            val host = UrlUtils.host(origin)
            if (host.isEmpty()) return@forEach
            out.getOrPut(UrlUtils.site(host)) { Usage() }.cache += sizeOf(dir)
        }
        return out
    }

    /** `https_www.github.com_0.indexeddb.leveldb` → `www.github.com`. */
    private fun indexedDbHost(name: String): String? {
        val i = name.indexOf(".indexeddb")
        if (i <= 0) return null
        val key = name.substring(0, i)
        val scheme = key.substringBefore('_')
        if (scheme != "https" && scheme != "http") return null
        val host = key.substringAfter('_').substringBeforeLast('_')
        return host.ifEmpty { null }
    }

    private fun sizeOf(f: File): Long {
        if (f.isFile) return f.length()
        var sum = 0L
        f.listFiles()?.forEach { sum += sizeOf(it) }
        return sum
    }
}
