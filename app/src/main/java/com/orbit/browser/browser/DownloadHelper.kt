package com.orbit.browser.browser

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.URLUtil

/**
 * İndirmelerin tek giriş noktası (tarayıcı ve web uygulaması): Orbit'in kendi
 * indirme yöneticisi ([com.orbit.browser.download.Downloads]) ya da sistemin
 * DownloadManager'ı. Orbit'inkiyse başlatılan indirme döner.
 */
object DownloadHelper {

    private var lastUrl: String? = null
    private var lastTs: Long = 0

    fun enqueue(
        context: Context,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        size: Long,
        // İndirmeyi başlatan sekmenin profiline ait çerez yöneticisi
        // ([OrbitWebView.cookies]). Gizli sekmede gizli profilinki verilmeli;
        // varsayılan profil yerine konmaz, null ise çerez gönderilmez.
        cookies: CookieManager? = null,
        // İndirmenin istendiği sayfa.
        referer: String? = null
    ): com.orbit.browser.download.DownloadItem? {
        // Перехват в shouldInterceptRequest + системный DownloadListener могут
        // сработать на один URL подряд — запускаем одну реальную загрузку.
        val now = System.currentTimeMillis()
        if (url == lastUrl && now - lastTs < 1500) return null
        lastUrl = url
        lastTs = now

        val name = fileName(url, contentDisposition, mimeType)
        val cookie = try {
            cookies?.getCookie(url)?.takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
        val ref = refererFor(referer, url)

        // Orbit'in kendi yöneticisi: çok bağlantılı, ROM'un DownloadManager'ına
        // bağlı değil. Android 6–9'da depolama izni yoksa sistemine düşülür
        // (izni MainActivity indirmeden önce ister).
        val scheme = Uri.parse(url).scheme?.lowercase()
        if (com.orbit.browser.data.Prefs(context).builtinDownloader &&
            (scheme == "http" || scheme == "https") &&
            com.orbit.browser.download.DownloadTarget.canWrite(context)
        ) {
            return com.orbit.browser.download.Downloads.start(context, url, name, mimeType, size, userAgent, cookie, ref)
        }

        val request = DownloadManager.Request(Uri.parse(url)).apply {
            setMimeType(mimeType)
            setTitle(name)
            userAgent?.let { addRequestHeader("User-Agent", it) }
            // Oturum isteyen dosyalar (giriş arkasındaki ekler vb.) çerezsiz
            // DownloadManager isteğinde giriş sayfasına düşüyordu.
            cookie?.let { addRequestHeader("Cookie", it) }
            ref?.let { addRequestHeader("Referer", it) }
            setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS,
                name
            )
        }
        try {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
        } catch (_: Throwable) {
        }
        return null
    }

    fun fileName(url: String, contentDisposition: String?, mimeType: String?): String {
        val guess = URLUtil.guessFileName(url, contentDisposition, mimeType)
        // guessFileName без content-disposition роняет имена с точками
        // (AuroraStore-4.8.4.apk -> AuroraStore-4.bin): вернём нормальное
        // имя из пути, если сервер не прислал заголовок.
        if (!guess.endsWith(".bin", ignoreCase = true)) return guess
        val seg = url.substringBefore('?').substringAfterLast('/')
        return if (seg.contains('.') && !seg.contains("://") && seg.length > 4) seg else guess
    }

    /**
     * Tarayıcılardaki gibi sekmede gösterilecek PDF mi. Sitenin "indir" dediği
     * (`Content-Disposition: attachment`) dosya indirilir.
     */
    fun isViewablePdf(url: String, contentDisposition: String?, mimeType: String?): Boolean {
        if (!com.orbit.browser.util.UrlUtils.isHttp(url)) return false
        if (contentDisposition?.trim()?.startsWith("attachment", ignoreCase = true) == true) return false
        val type = mimeType?.substringBefore(';')?.trim().orEmpty().lowercase()
        if (type == com.orbit.browser.pdf.PdfPage.MIME) return true
        return (type.isEmpty() || type.endsWith("octet-stream")) &&
            fileName(url, contentDisposition, mimeType).endsWith(".pdf", ignoreCase = true)
    }

    /**
     * Tarayıcıların varsayılanı (strict-origin-when-cross-origin): aynı
     * kökende tam adres, başka kökende yalnız köken, https'ten http'ye hiç.
     */
    fun refererFor(page: String?, target: String): String? {
        if (page.isNullOrEmpty()) return null
        val from = Uri.parse(page)
        val to = Uri.parse(target)
        val fromScheme = from.scheme?.lowercase() ?: return null
        if (fromScheme != "http" && fromScheme != "https") return null
        if (from.host.isNullOrEmpty()) return null
        val toScheme = to.scheme?.lowercase()
        if (fromScheme == "https" && toScheme != "https") return null
        val sameOrigin = fromScheme == toScheme &&
            from.host.equals(to.host, ignoreCase = true) && from.port == to.port
        // Parça (#...) hiçbir zaman gönderilmez.
        val full = page.substringBefore('#')
        if (sameOrigin) return full
        val port = if (from.port != -1) ":${from.port}" else ""
        return "$fromScheme://${from.host}$port/"
    }
}
