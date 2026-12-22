package com.orbit.browser.download

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import com.orbit.browser.R
import com.orbit.browser.browser.WebViewFactory
import org.json.JSONObject
import java.io.IOException
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * `blob:` ve `data:` indirmeleri: ağdan alınamaz (DownloadManager hata
 * atar). `data:` burada çözülür; `blob:` onu oluşturan sayfada okunup parça
 * parça köprüden gelir. Sonuç İndirilenler'e sıradan bir indirme olarak
 * girer, ama sürdürülemez ve yeniden denenemez.
 *
 * Güvenlik: köprü her sayfaya açık olduğundan yalnızca kullanıcının
 * başlattığı indirmeye özel, tahmin edilemez ve tek kullanımlık anahtarla,
 * o indirmenin WebView'inden, beklenen sıradaki ve bildirilen boyutu
 * aşmayan parça kabul edilir.
 */
object LocalDownloads {

    private const val TAG = "LocalDownloads"
    private const val JS_NAME = "OrbitBlob"
    private const val CHUNK = 256 * 1024
    /** [CHUNK] baytın base64 uzunluğu. */
    private const val MAX_CHUNK_TEXT = (CHUNK + 2) / 3 * 4
    private const val PROBE_MS = 3_000L
    private const val STALL_MS = 60_000L
    /** Depolama izni penceresinde bekleyebilecek en uzun süre. */
    private const val UNSTARTED_MS = 5 * 60_000L

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "local-download").apply { isDaemon = true } }
    private val jobs = ConcurrentHashMap<String, Job>()
    private val random = SecureRandom()

    /** Son isteğin uzunluğu + özeti: dev `data:` metni bellekte tutulmasın. */
    private var lastKey: Pair<Int, Int>? = null
    private var lastTs = 0L

    @Volatile private var hookScript: String? = null
    @Volatile private var readScript: String? = null

    fun handles(url: String): Boolean =
        url.startsWith("blob:", ignoreCase = true) || url.startsWith("data:", ignoreCase = true)

    /** Listeye yazılacak adres: `data:` verinin kendisini taşır, saklanmaz. */
    fun storedUrl(url: String): String =
        if (url.startsWith("data:", ignoreCase = true)) "data:" + DataUrl.header(url)?.mime.orEmpty() else url

    /** WebView kurulurken: köprü ve (destekleniyorsa) belge başı kancası. */
    @SuppressLint("JavascriptInterface", "AddJavascriptInterface")
    fun attach(web: WebView) {
        web.addJavascriptInterface(Bridge(WeakReference(web)), JS_NAME)
        if (!WebViewFactory.Features.documentStartScript) return
        try {
            val script = hookScript ?: asset(web.context, "orbit_blob_hook.js").also { hookScript = it }
            WebViewCompat.addDocumentStartJavaScript(web, script, setOf("*"))
        } catch (t: Throwable) {
            Log.w(TAG, "Blob kancası eklenemedi: ${t.message}")
        }
    }

    /** WebView yok ediliyor: ondan okunan indirmeler sürdürülemez. */
    fun detach(web: WebView) {
        jobs.values.forEach {
            if (it.isBlob && it.web.get() === web) it.fail(R.string.download_page_closed)
        }
        runCatching { web.removeJavascriptInterface(JS_NAME) }
    }

    /**
     * İndirmeyi hazırlar; blob hemen sayfadan alınmaya başlanır (adres az
     * sonra iptal edilebilir), diske yazım [Job.start] ile başlar. Aynı
     * adres art arda gelirse null. Ana iş parçacığında çağrılır.
     */
    fun prepare(context: Context, web: WebView, url: String, disposition: String?, mimeType: String?): Job? {
        val now = SystemClock.elapsedRealtime()
        val request = url.length to url.hashCode()
        if (request == lastKey && now - lastTs < 1500) return null
        lastKey = request
        lastTs = now
        Downloads.init(context)
        val job = Job(context.applicationContext, WeakReference(web), url, disposition, mimeType)
        jobs[job.token] = job
        job.grab(web)
        return job
    }

    /** Süren yerel indirmeyi iptal eder; yoksa false. */
    fun cancel(id: Long): Boolean {
        val job = jobs.values.firstOrNull { it.item?.id == id } ?: return false
        job.end(DownloadItem.State.CANCELED, null)
        return true
    }

    private fun asset(context: Context, name: String) =
        context.assets.open(name).bufferedReader().use { it.readText() }

    private fun randomHex(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Sayfanın verdiği adı tek bir güvenli dosya adına indirger. */
    private fun sanitize(raw: String): String {
        val clean = raw.take(500)
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cc}\\p{Cf}]"), "_")
            .trim().trim('.', ' ')
        var ext = clean.substringAfterLast('.', "")
        ext = if (ext.isNotEmpty() && ext.length <= 10 && ext != clean) ".$ext" else ""
        var base = clean.dropLast(ext.length)
        // Dosya sistemi sınırı 255 bayt; " (1)" eki için pay bırakılır.
        while (base.toByteArray().size > 180) base = base.dropLast(1)
        return base + ext
    }

    private fun extensionFor(mime: String?): String? = when (mime) {
        null, "", "application/octet-stream" -> null
        // Eski sürümlerin MimeTypeMap'inde eksik olabilenler.
        "text/csv" -> "csv"
        "application/json" -> "json"
        "text/plain" -> "txt"
        "image/svg+xml" -> "svg"
        else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
    }

    private fun fileName(suggested: String, disposition: String?, mime: String?): String {
        var name = sanitize(suggested)
        if (name.isEmpty() && disposition?.contains("filename", ignoreCase = true) == true) {
            name = sanitize(URLUtil.guessFileName("http://x/", disposition, mime))
        }
        if (name.isEmpty()) name = "download-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        if ('.' !in name) extensionFor(mime)?.let { name = "$name.$it" }
        return name
    }

    private fun cleanMime(raw: String?): String? =
        raw?.substringBefore(';')?.trim()?.lowercase()
            ?.takeIf { it.length in 3..100 && '/' in it && it != "application/octet-stream" }

    class Job internal constructor(
        private val app: Context,
        internal val web: WeakReference<WebView>,
        private var url: String,
        private val disposition: String?,
        private val listenerMime: String?,
    ) {
        internal val token = randomHex()
        /** Sayfadaki parça isteme işlevinin adı. */
        private val key = "__orbitBlob" + randomHex()
        internal val isBlob = url.startsWith("blob:", ignoreCase = true)
        private val storedUrl = storedUrl(url)

        @Volatile internal var item: DownloadItem? = null

        // Sayfadan (ya da data başlığından) gelen bilgi; ana iş parçacığında.
        private var ready = false
        private var pageName = ""
        private var pageMime: String? = null
        @Volatile private var size = -1L
        private var writing = false
        @Volatile private var lastActivity = SystemClock.elapsedRealtime()

        private val ended = AtomicBoolean(false)
        /** Yalnızca istenen parça kabul edilir. */
        private val awaiting = AtomicBoolean(false)
        @Volatile private var expected = 0

        // Yalnızca [io] iş parçacığında.
        private val target = DownloadTarget(app)
        private var channel: FileChannel? = null
        private var written = 0L
        private var lastNotify = 0L
        private val segment = DownloadItem.Segment(0, -1)

        private val watchdog = object : Runnable {
            override fun run() {
                if (ended.get()) return
                val idle = SystemClock.elapsedRealtime() - lastActivity
                if (idle > if (item == null) UNSTARTED_MS else STALL_MS) return fail(R.string.download_blob_failed)
                // Sayfa değiştiyse işlev de gitmiştir: hemen bırakılır.
                web.get()?.evaluateJavascript("typeof window['$key']") {
                    if (it == "\"undefined\"") fail(R.string.download_page_closed)
                }
                main.postDelayed(this, PROBE_MS)
            }
        }

        internal fun grab(web: WebView) {
            if (isBlob) {
                try {
                    val script = readScript ?: asset(app, "orbit_blob_read.js").also { readScript = it }
                    web.evaluateJavascript(
                        "(${script.trimEnd().trimEnd(';')})(${JSONObject.quote(url)},'$token','$key',$CHUNK);"
                    ) { if (it != "true") fail(R.string.download_blob_failed) }
                    main.postDelayed(watchdog, PROBE_MS)
                } catch (t: Throwable) {
                    Log.w(TAG, "Blob okunamadı: ${t.message}")
                    fail(R.string.download_blob_failed)
                }
                return
            }
            val header = DataUrl.header(url) ?: return fail(R.string.download_failed)
            // Adsız indirmede <a download> adı sayfaya sorulur; yanıt gelmezse beklenmez.
            val tail = JSONObject.quote(url.takeLast(32))
            val onName = { json: String? ->
                if (!ready) {
                    val name = runCatching { JSONObject("{\"n\":$json}").optString("n") }.getOrNull()
                    onReady(-1, header.mime.ifEmpty { listenerMime ?: "text/plain" }, name?.takeIf { it != "null" }.orEmpty())
                }
            }
            web.evaluateJavascript(
                "(function(l,t){var n=window.__orbitDl?window.__orbitDl.dataName(l,t):'';" +
                    "var a=document.querySelectorAll('a[download]');" +
                    "for(var i=0;!n&&i<a.length;i++){var h=a[i].href;" +
                    "if(h.length===l&&h.slice(-t.length)===t)n=a[i].getAttribute('download')}" +
                    "return n||''})(${url.length},$tail)"
            ) { onName(it) }
            main.postDelayed({ onName(null) }, 1500)
        }

        internal fun onReady(bytes: Long, mime: String, name: String) {
            if (ready || ended.get()) return
            ready = true
            lastActivity = SystemClock.elapsedRealtime()
            size = bytes
            pageMime = cleanMime(mime)
            pageName = name
            maybeWrite()
        }

        /** Listeye ekler ve yazmaya başlar; indirme çoktan düştüyse null. */
        fun start(): DownloadItem? {
            if (ended.get() || item != null) return null
            val mime = pageMime ?: cleanMime(listenerMime)
            val now = System.currentTimeMillis()
            val new = DownloadItem(
                now, storedUrl, fileName(pageName, disposition, mime), mime, null, null, null, now
            )
            new.state = DownloadItem.State.RUNNING
            item = new
            lastActivity = SystemClock.elapsedRealtime()
            DownloadStore.add(new)
            maybeWrite()
            return new
        }

        /** Hem kullanıcı tarafı ([start]) hem veri hazır olunca bir kez çalışır. */
        private fun maybeWrite() {
            val item = item ?: return
            if (!ready || writing || ended.get()) return
            writing = true
            val mime = pageMime ?: cleanMime(listenerMime)
            item.fileName = fileName(pageName, disposition, mime)
            item.mimeType = mime
            item.mimeType = DownloadTarget.mimeFor(item) ?: mime
            item.total = size
            synchronized(item.segments) { item.segments.add(segment) }
            DownloadStore.changed(persist = true)
            io.execute {
                guarded {
                    channel = target.openChannel(item)
                    if (!isBlob) writeData() else if (size == 0L) complete()
                    else main.post { request(0) }
                }
            }
        }

        private fun request(seq: Int) {
            if (ended.get()) return
            val view = web.get() ?: return fail(R.string.download_page_closed)
            expected = seq
            awaiting.set(true)
            lastActivity = SystemClock.elapsedRealtime()
            view.evaluateJavascript("window['$key']?(window['$key']($seq),true):false") {
                if (it != "true") fail(R.string.download_page_closed)
            }
        }

        /** Köprü iş parçacığında: sıra ve boyut denetlenir, yazım [io]'ya bırakılır. */
        internal fun onChunk(seq: Int, text: String) {
            if (!awaiting.compareAndSet(true, false) || seq != expected || text.length > MAX_CHUNK_TEXT) {
                return fail(R.string.download_blob_failed)
            }
            lastActivity = SystemClock.elapsedRealtime()
            io.execute {
                guarded {
                    val bytes = Base64.decode(text, Base64.DEFAULT)
                    if (bytes.size.toLong() != minOf(CHUNK.toLong(), size - written)) {
                        throw IOException("parça boyutu tutmuyor")
                    }
                    write(bytes, bytes.size)
                    if (written == size) complete() else main.post { request(seq + 1) }
                }
            }
        }

        private fun writeData() {
            val source = url
            url = ""
            val header = DataUrl.header(source) ?: throw IOException("data:")
            DataUrl.decode(source, header) { buf, n ->
                if (ended.get()) throw IOException("vazgeçildi")
                write(buf, n)
            }
            complete()
        }

        private fun write(buf: ByteArray, n: Int) {
            val ch = channel ?: throw IOException("Dosya açık değil")
            val bb = ByteBuffer.wrap(buf, 0, n)
            while (bb.hasRemaining()) ch.write(bb)
            written += n
            segment.done = written
            val now = SystemClock.elapsedRealtime()
            if (now - lastNotify > 300) {
                lastNotify = now
                DownloadStore.changed(persist = false)
            }
        }

        private inline fun guarded(block: () -> Unit) {
            if (ended.get()) return
            try {
                block()
            } catch (t: Throwable) {
                Log.w(TAG, "yazılamadı: ${t.message}")
                fail(R.string.download_failed)
            }
        }

        /** [io] iş parçacığında. */
        private fun complete() {
            val item = item ?: return
            if (!ended.compareAndSet(false, true)) return
            try {
                channel?.truncate(written)
                channel?.close()
                channel = null
                target.close(item)
                item.total = written
                target.publish(item)
                item.state = DownloadItem.State.DONE
                item.completedAt = System.currentTimeMillis()
            } catch (t: Throwable) {
                Log.w(TAG, "bitirilemedi: ${t.message}")
                discard(item, DownloadItem.State.FAILED, app.getString(R.string.download_failed))
            }
            release()
            report(item, null)
        }

        internal fun fail(reason: Int) = end(DownloadItem.State.FAILED, app.getString(reason))

        /** Başarısızlık ya da iptal: yarım dosya silinir. Her iş parçacığından çağrılabilir. */
        internal fun end(state: DownloadItem.State, error: String?) {
            if (!ended.compareAndSet(false, true)) return
            release()
            // Sıradaki yazımlardan sonra çalışır.
            io.execute {
                val item = item
                if (item != null) discard(item, state, error)
                report(item, error)
            }
        }

        private fun discard(item: DownloadItem, state: DownloadItem.State, error: String?) {
            runCatching { channel?.close() }
            channel = null
            target.close(item)
            target.delete(item)
            synchronized(item.segments) { item.segments.clear() }
            item.state = state
            item.error = error
        }

        /** Oturumu kapatır: anahtar artık geçersiz, sayfadaki Blob bırakılır. */
        private fun release() {
            jobs.remove(token)
            main.post {
                url = ""
                main.removeCallbacks(watchdog)
                if (isBlob) web.get()?.let {
                    runCatching { it.evaluateJavascript("window['$key']&&window['$key'](-1);", null) }
                }
            }
        }

        private fun report(item: DownloadItem?, error: String?) {
            if (item != null) {
                DownloadStore.changed(persist = true)
                DownloadNotifier.ended(app, item)
            }
            if (error != null) main.post {
                val failed = app.getString(R.string.download_failed)
                val text = if (error == failed) failed else "$failed: $error"
                Toast.makeText(app, text, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Sayfaya açılan yüzey; geçerli anahtar olmadan hiçbir şey yapmaz. */
    private class Bridge(private val web: WeakReference<WebView>) {
        private fun job(token: String?): Job? =
            token?.let { jobs[it] }?.takeIf { it.web.get() != null && it.web.get() === web.get() }

        @JavascriptInterface
        fun ready(token: String?, size: String?, mime: String?, name: String?) {
            val job = job(token)?.takeIf { it.isBlob } ?: return
            val bytes = size?.toLongOrNull()?.takeIf { it >= 0 } ?: return fail(token)
            val type = mime.orEmpty().take(200)
            val suggested = name.orEmpty().take(500)
            main.post { job.onReady(bytes, type, suggested) }
        }

        @JavascriptInterface
        fun chunk(token: String?, seq: Int, data: String?) {
            job(token)?.takeIf { it.isBlob }?.onChunk(seq, data.orEmpty())
        }

        @JavascriptInterface
        fun fail(token: String?) {
            val job = job(token) ?: return
            // Ana iş parçacığında: [Job.start] ile yarışmasın.
            main.post { job.fail(R.string.download_blob_failed) }
        }
    }
}
