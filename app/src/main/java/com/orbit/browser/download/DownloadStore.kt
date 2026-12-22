package com.orbit.browser.download

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.orbit.browser.R
import org.json.JSONArray
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * İndirme listesi: bellekte tutulur, `files/downloads.json` dosyasına
 * arka planda yazılır. Dinleyiciler ana iş parçacığında çağrılır.
 */
object DownloadStore {

    private const val TAG = "DownloadStore"
    private const val FILE = "downloads.json"

    private val items = CopyOnWriteArrayList<DownloadItem>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "download-store").apply { isDaemon = true } }
    @Volatile private var loaded = false
    private lateinit var file: File
    private lateinit var app: Context

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        app = context.applicationContext
        file = File(app.filesDir, FILE)
        try {
            if (file.exists()) {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) {
                    val item = DownloadItem.fromJson(arr.getJSONObject(i))
                    // Süreç öldüyse yarıda kalan indirmeler duraklatılmış sayılır.
                    if (item.isActive) item.state = DownloadItem.State.PAUSED
                    items.add(item)
                    // Yerel indirme sürdürülemez: yarım dosyası da kalmasın.
                    if (item.isLocal && item.state == DownloadItem.State.PAUSED) {
                        item.state = DownloadItem.State.FAILED
                        item.error = app.getString(R.string.download_page_closed)
                        deleteFiles(listOf(item))
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "İndirme listesi okunamadı: ${t.message}")
        }
    }

    fun all(): List<DownloadItem> = items.sortedByDescending { it.createdAt }

    fun get(id: Long): DownloadItem? = items.firstOrNull { it.id == id }

    fun add(item: DownloadItem) {
        items.add(item)
        changed(persist = true)
    }

    fun remove(id: Long) {
        items.removeAll { it.id == id }
        changed(persist = true)
    }

    fun removeFinished() {
        val finished = items.filter { !it.isActive && it.state != DownloadItem.State.PAUSED }
        items.removeAll(finished.toSet())
        changed(persist = true)
        // Başarısız / iptal edilenlerin yarım dosyaları listeyle birlikte gider.
        deleteFiles(finished.filter { it.state != DownloadItem.State.DONE })
    }

    private fun deleteFiles(list: List<DownloadItem>) {
        if (list.isEmpty()) return
        io.execute {
            val target = DownloadTarget(app)
            list.forEach { target.delete(it) }
            save()
        }
    }

    /** Durum değişti: dinleyicilere bildir, istenirse diske yaz. */
    fun changed(persist: Boolean) {
        if (persist) save()
        main.post { listeners.forEach { it() } }
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)

    /** Kuyrukta henüz başlamamış bir yazım var mı; varsa o zaten son durumu yazar. */
    private val saveQueued = AtomicBoolean(false)

    private fun save() {
        if (!loaded || !saveQueued.compareAndSet(false, true)) return
        io.execute {
            // Liste okunmadan önce: sonraki değişiklik kendi yazımını kuyruğa ekler.
            saveQueued.set(false)
            try {
                val snapshot = JSONArray().apply { items.forEach { put(it.toJson()) } }.toString()
                val tmp = File(file.path + ".tmp")
                tmp.writeText(snapshot)
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "İndirme listesi yazılamadı: ${t.message}")
            }
        }
    }
}
