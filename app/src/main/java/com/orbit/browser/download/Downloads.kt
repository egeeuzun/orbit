package com.orbit.browser.download

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.orbit.browser.R
import com.orbit.browser.data.Prefs
import com.orbit.browser.pdf.PdfPage
import com.orbit.browser.ui.MainActivity
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Orbit'in kendi indirme yöneticisi. Bazı üretici ROM'larında (Samsung,
 * Xiaomi...) sistem DownloadManager'ı kapalı, kısıtlı ya da yavaş;
 * buradaki indirmeler çok bağlantılı ve uygulamanın kendi ön plan
 * hizmetiyle yürür.
 */
object Downloads {

    private val tasks = ConcurrentHashMap<Long, DownloadTask>()
    @Volatile private var target: DownloadTarget? = null

    fun init(context: Context) {
        DownloadStore.load(context)
        if (target == null) target = DownloadTarget(context.applicationContext)
    }

    private fun target(context: Context): DownloadTarget {
        init(context)
        return target!!
    }

    fun start(
        context: Context,
        url: String,
        fileName: String,
        mimeType: String?,
        size: Long,
        userAgent: String?,
        cookie: String?,
        referer: String?,
    ): DownloadItem {
        init(context)
        val item = DownloadItem(
            id = System.currentTimeMillis(),
            url = url,
            fileName = fileName,
            mimeType = mimeType,
            userAgent = userAgent,
            cookie = cookie,
            referer = referer,
            createdAt = System.currentTimeMillis(),
        )
        item.mimeType = DownloadTarget.mimeFor(item) ?: mimeType
        if (size > 0) item.total = size
        DownloadStore.add(item)
        run(context, item)
        return item
    }

    fun resume(context: Context, id: Long) {
        val item = DownloadStore.get(id) ?: return
        if (tasks.containsKey(id) || item.state == DownloadItem.State.DONE || item.isLocal) return
        // Kanal yeniden açılınca hedef (MediaStore kaydı) yoksa sıfırdan başlar.
        if (item.target != null && !target(context).exists(item)) item.target = null
        // Hedef yoksa (iptalde silindi) eski ilerleme geçersiz: kalırsa yeni
        // boş dosyada "bitmiş" aralıklar atlanır ve dosya bozulur.
        if (item.target == null) synchronized(item.segments) { item.segments.clear() }
        if (item.state == DownloadItem.State.FAILED || item.state == DownloadItem.State.CANCELED) {
            if (!item.resumable) synchronized(item.segments) { item.segments.clear() }
        }
        run(context, item)
    }

    fun pause(id: Long) {
        tasks[id]?.stop(DownloadItem.State.PAUSED)
    }

    fun cancel(context: Context, id: Long) {
        if (LocalDownloads.cancel(id)) return
        val task = tasks[id]
        if (task != null) {
            task.stop(DownloadItem.State.CANCELED)
        } else {
            val item = DownloadStore.get(id) ?: return
            if (item.state != DownloadItem.State.DONE) {
                target(context).delete(item)
                item.state = DownloadItem.State.CANCELED
                DownloadStore.changed(persist = true)
            }
        }
    }

    /** Listeden kaldırır; [deleteFile] ise dosyayı da siler. */
    fun remove(context: Context, id: Long, deleteFile: Boolean) {
        tasks[id]?.stop(DownloadItem.State.CANCELED)
        val item = DownloadStore.get(id)
        // Süren yerel indirmenin dosyasını kendi yazıcısı siler (yarışmasın).
        if (!LocalDownloads.cancel(id) &&
            item != null && (deleteFile || item.state != DownloadItem.State.DONE)
        ) target(context).delete(item)
        DownloadStore.remove(id)
        DownloadNotifier.cancelDone(context, id)
    }

    fun pauseAll() = tasks.values.forEach { it.stop(DownloadItem.State.PAUSED) }

    fun open(context: Context, item: DownloadItem) {
        val t = target(context)
        if (!t.exists(item)) {
            Toast.makeText(context, R.string.download_file_missing, Toast.LENGTH_SHORT).show()
            return
        }
        val intent = viewIntent(context, item) ?: return
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.download_no_app, Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(context, R.string.download_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    /** PDF'ler (ayar açıksa) Orbit'te bir sekmede, diğer dosyalar uygun uygulamada açılır. */
    fun viewIntent(context: Context, item: DownloadItem): Intent? {
        val intent = target(context).viewIntent(item) ?: return null
        return if (isPdf(item) && Prefs(context).openPdf) MainActivity.pdfIntent(context, item.id) else intent
    }

    /** İndirilen PDF'in sekmede gösterilecek hâli; PDF değilse ya da dosyası yoksa null. */
    fun pdfPage(context: Context, item: DownloadItem, ownsTab: Boolean): PdfPage? {
        if (item.state != DownloadItem.State.DONE || !isPdf(item)) return null
        val uri = target(context).viewIntent(item)?.data ?: return null
        return PdfPage.downloaded(uri, item.fileName, PdfPage.webUrl(item.url), ownsTab)
    }

    /**
     * Görüntülenen PDF'i İndirilenler'e kaydeder: ağdan yeniden alınmaz,
     * önbellekteki kopya yazılır. [done] ana iş parçacığında çağrılır.
     */
    fun savePdf(context: Context, file: File, name: String, url: String, done: (Boolean) -> Unit) {
        val target = target(context)
        val now = System.currentTimeMillis()
        val fileName = if (name.endsWith(".pdf", ignoreCase = true)) name else "$name.pdf"
        val item = DownloadItem(now, LocalDownloads.storedUrl(url), fileName, PdfPage.MIME, null, null, null, now)
        thread(name = "pdf-save") {
            val ok = try {
                FileInputStream(file).channel.use { from ->
                    target.openChannel(item).use { to ->
                        val size = from.size()
                        var at = 0L
                        while (at < size) {
                            val n = from.transferTo(at, size - at, to)
                            if (n <= 0) throw IOException("Dosya yazılamadı")
                            at += n
                        }
                        item.total = size
                    }
                }
                target.close(item)
                target.publish(item)
                item.state = DownloadItem.State.DONE
                item.completedAt = System.currentTimeMillis()
                DownloadStore.add(item)
                true
            } catch (_: Exception) {
                target.close(item)
                target.delete(item)
                false
            }
            Handler(Looper.getMainLooper()).post { done(ok) }
        }
    }

    fun isPdf(item: DownloadItem): Boolean =
        item.mimeType.equals(PdfPage.MIME, ignoreCase = true) || item.fileName.endsWith(".pdf", ignoreCase = true)

    val activeCount: Int get() = tasks.size

    private fun run(context: Context, item: DownloadItem) {
        val app = context.applicationContext
        val connections = Prefs(app).downloadConnections
        val task = DownloadTask(
            item, connections, target(app),
            onProgress = { DownloadNotifier.progress(app) },
            onEnded = { t ->
                tasks.remove(t.item.id)
                DownloadNotifier.ended(app, t.item)
                if (tasks.isEmpty()) DownloadService.stop(app)
            },
        )
        item.state = DownloadItem.State.QUEUED
        tasks[item.id] = task
        DownloadStore.changed(persist = true)
        DownloadService.start(app)
        task.start()
    }

    /** Tarayıcı kapanırken: sürenler duraklatılmış olarak kaydedilir. */
    fun activeItems(): List<DownloadItem> = tasks.values.map { it.item }
}
