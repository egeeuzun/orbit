package com.orbit.browser.pdf

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import com.orbit.browser.browser.DownloadHelper
import com.orbit.browser.browser.WebViewFactory
import com.orbit.browser.data.Prefs
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Görüntülenecek PDF'i önbelleğe alır. İndirme yöneticisinden bağımsızdır:
 * listeye, bildirime ve İndirilenler klasörüne hiçbir şey yazılmaz.
 * Geri çağrılar ana iş parçacığındadır.
 */
class PdfFetch(context: Context, private val page: PdfPage, private val request: Request) {

    /** [cookies] PDF'i açan sekmenin profilinindir; [referer] bağlantının bulunduğu sayfa. */
    class Request(val userAgent: String?, val cookies: CookieManager?, val referer: String?)

    /** Yüzde; boyut bilinmiyorsa -1. */
    var onProgress: ((Int) -> Unit)? = null
    var onEnded: ((ok: Boolean) -> Unit)? = null

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var canceled = false
    @Volatile private var connection: HttpURLConnection? = null

    fun start() {
        thread(name = "pdf-fetch", isDaemon = true) {
            val folder = File(root(app), System.nanoTime().toString())
            val result = try {
                folder.mkdirs()
                File(folder, safeName(page.name)).also(::download)
            } catch (t: Throwable) {
                if (!canceled) Log.w(TAG, "PDF alınamadı: ${t.message}")
                null
            }
            if (result == null) folder.deleteRecursively()
            main.post {
                if (canceled) {
                    folder.deleteRecursively()
                    return@post
                }
                page.fetch = null
                if (result != null) page.file = result
                onEnded?.invoke(result != null)
            }
        }
    }

    fun cancel() {
        canceled = true
        onProgress = null
        onEnded = null
        // Bağlantıyı kapatmak ağ işidir, ana iş parçacığında yapılamaz.
        connection?.let { c -> thread(isDaemon = true) { runCatching { c.disconnect() } } }
    }

    private fun download(file: File) {
        val c = connect()
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            val total = c.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1
            var done = 0L
            var shown = -1
            c.inputStream.use { input ->
                FileOutputStream(file).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (canceled) throw IOException("vazgeçildi")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val percent = if (total > 0) (done * 100 / total).toInt().coerceAtMost(100) else -1
                        if (percent != shown) {
                            shown = percent
                            main.post { onProgress?.invoke(percent) }
                        }
                    }
                }
            }
            if (total >= 0 && done < total) throw IOException("Bağlantı erken kapandı")
        } finally {
            c.disconnect()
        }
    }

    /** Yönlendirmeler elle izlenir: çerez ve Referer her adrese göre yeniden seçilir. */
    private fun connect(): HttpURLConnection {
        var url = URL(page.url)
        repeat(MAX_REDIRECTS) {
            if (canceled) throw IOException("vazgeçildi")
            val c = url.openConnection() as HttpURLConnection
            connection = c
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            WebViewFactory.privacyHeaders(Prefs(app)).forEach { (k, v) -> c.setRequestProperty(k, v) }
            request.userAgent?.let { c.setRequestProperty("User-Agent", it) }
            c.setRequestProperty("Accept", "application/pdf,*/*;q=0.8")
            // Sıkıştırma kapalı: aksi hâlde boyut ve yüzde tutmaz.
            c.setRequestProperty("Accept-Encoding", "identity")
            val address = url.toString()
            runCatching { request.cookies?.getCookie(address) }.getOrNull()
                ?.takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("Cookie", it) }
            DownloadHelper.refererFor(request.referer, address)?.let { c.setRequestProperty("Referer", it) }
            val code = c.responseCode
            if (code !in 300..399 || code == 304) return c
            val location = c.getHeaderField("Location")
            c.disconnect()
            if (location.isNullOrEmpty()) throw IOException("HTTP $code")
            url = URL(url, location)
        }
        throw IOException("Çok fazla yönlendirme")
    }

    companion object {
        private const val TAG = "PdfFetch"
        private const val MAX_REDIRECTS = 10

        /** `res/xml/download_paths.xml` ile aynı olmalı. */
        private fun root(context: Context) = File(context.cacheDir, "pdf")

        /** Paylaşılınca görünen ad da budur; dosya sistemi sınırı 255 bayt. */
        private fun safeName(name: String): String {
            var base = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim()
            if (base.endsWith(".pdf", ignoreCase = true)) base = base.dropLast(4)
            return base.take(60).trimStart('.').ifEmpty { "document" } + ".pdf"
        }

        /** Hiçbir sekmenin kullanmadığı geçici kopyaları siler ([keep] dışındakiler). */
        fun purge(context: Context, keep: List<File>) {
            val folders = keep.mapNotNull { it.parentFile }.toSet()
            // Liste hemen alınır: az sonra başlayacak yeni bir PDF silinmesin.
            val stale = root(context).listFiles()?.filter { it !in folders }.orEmpty()
            if (stale.isNotEmpty()) thread(isDaemon = true) { stale.forEach { it.deleteRecursively() } }
        }
    }
}
