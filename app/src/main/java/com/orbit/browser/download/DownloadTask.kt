package com.orbit.browser.download

import android.util.Log
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Tek bir indirmenin motoru (IDM tarzı):
 *
 *  - Sunucu `Range` destekliyorsa dosya [connections] parçaya bölünür; her
 *    parça ayrı bağlantıyla aynı dosyanın kendi konumuna yazılır.
 *  - Parçası biten bağlantı boşta kalmaz: en çok kalan parçayı ortadan
 *    ikiye böler ve ikinci yarıyı üstlenir (dinamik bölme). Yavaş bir
 *    bağlantı yüzünden indirmenin sonu uzamaz.
 *  - Kopan bağlantı kaldığı yerden yeniden dener; duraklatılan indirme
 *    parçaların kayıtlı ilerlemesinden sürer.
 *  - `Range` yoksa tek bağlantıyla indirilir (duraklatınca baştan başlar).
 */
class DownloadTask(
    val item: DownloadItem,
    private val connections: Int,
    private val target: DownloadTarget,
    private val onProgress: (DownloadTask) -> Unit,
    private val onEnded: (DownloadTask) -> Unit,
) {

    /** Dışarıdan istenen durdurma: [DownloadItem.State.PAUSED] ya da CANCELED. */
    private val stopRequest = AtomicReference<DownloadItem.State?>(null)
    private val open = Collections.synchronizedSet(HashSet<HttpURLConnection>())
    private val inProgress = Collections.synchronizedSet(HashSet<DownloadItem.Segment>())
    private val failure = AtomicReference<Throwable?>(null)
    private val bytesSinceTick = AtomicLong(0)
    private val active = AtomicInteger(0)
    @Volatile private var channel: FileChannel? = null

    fun start() {
        Thread({ run() }, "download-${item.id}").apply { isDaemon = true }.start()
    }

    fun stop(state: DownloadItem.State) {
        stopRequest.compareAndSet(null, state)
        // Okumada bekleyen bağlantılar hemen kopar.
        synchronized(open) { open.toList() }.forEach { runCatching { it.disconnect() } }
    }

    private val stopped: Boolean get() = stopRequest.get() != null || failure.get() != null

    private fun run() {
        try {
            item.state = DownloadItem.State.RUNNING
            item.error = null
            DownloadStore.changed(persist = true)

            if (item.segments.isEmpty() || !item.resumable) probeAndPlan()
            if (stopped) return finish()

            channel = target.openChannel(item)
            runWorkers()
            finish()
        } catch (t: Throwable) {
            if (!stopped) failure.compareAndSet(null, t)
            finish()
        }
    }

    // ------------------------------------------------------------ hazırlık

    /** İlk istek: boyut, Range desteği, ETag; ardından parçalar planlanır. */
    private fun probeAndPlan() {
        val c = connect(item.url, from = 0, to = null, probe = true)
        try {
            val code = c.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            item.etag = c.getHeaderField("ETag")
            item.lastModified = c.getHeaderField("Last-Modified")
            // Bağlantı menüsünden başlayan indirmede tür önceden bilinmez:
            // uzantısız adres ".bin" adını alır, gerçek ad burada öğrenilir.
            val unknownType = item.mimeType?.endsWith("octet-stream") ?: true
            if (item.target == null && unknownType && item.fileName.endsWith(".bin")) {
                val type = c.getHeaderField("Content-Type")?.substringBefore(';')?.trim()
                item.mimeType = type
                item.fileName = android.webkit.URLUtil.guessFileName(
                    item.resolvedUrl ?: item.url, c.getHeaderField("Content-Disposition"), type
                )
            }
            val total: Long
            if (code == 206) {
                // "bytes 0-1234/1235"
                total = c.getHeaderField("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: -1
                item.resumable = total > 0
            } else {
                // contentLengthLong API 24+; başlık elle okunur.
                total = c.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1
                item.resumable = false
            }
            item.total = total
        } finally {
            c.disconnect()
            open.remove(c)
        }

        synchronized(item.segments) {
            item.segments.clear()
            val total = item.total
            if (item.resumable && total > 0) {
                val n = connections.coerceAtLeast(1)
                    .coerceAtMost((total / MIN_SEGMENT).toInt().coerceAtLeast(1))
                val size = total / n
                for (i in 0 until n) {
                    val start = i * size
                    val end = if (i == n - 1) total - 1 else start + size - 1
                    item.segments.add(DownloadItem.Segment(start, end))
                }
            } else {
                item.segments.add(DownloadItem.Segment(0, if (total > 0) total - 1 else -1))
            }
        }
        DownloadStore.changed(persist = true)
    }

    // --------------------------------------------------------- bağlantılar

    private fun runWorkers() {
        val workers = if (item.resumable) connections.coerceAtLeast(1) else 1
        val latch = CountDownLatch(workers)
        repeat(workers) { i ->
            Thread({
                try {
                    workerLoop()
                } catch (t: Throwable) {
                    if (stopRequest.get() == null) failure.compareAndSet(null, t)
                    // Diğer bağlantılar da bırakılır; ilerleme kayıtlı, sonra sürdürülebilir.
                    synchronized(open) { open.toList() }.forEach { runCatching { it.disconnect() } }
                } finally {
                    latch.countDown()
                }
            }, "download-${item.id}-$i").apply { isDaemon = true }.start()
        }
        // İlerleme: yarım saniyede bir hız ve bildirim, birkaç saniyede bir disk.
        var lastPersist = System.currentTimeMillis()
        var lastTick = System.currentTimeMillis()
        while (!latch.await(TICK_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            val now = System.currentTimeMillis()
            val bytes = bytesSinceTick.getAndSet(0)
            val dt = (now - lastTick).coerceAtLeast(1)
            // Yumuşatılmış hız: anlık değerle önceki değerin ortalaması.
            val instant = bytes * 1000 / dt
            item.speed = if (item.speed == 0L) instant else (item.speed * 2 + instant) / 3
            item.activeConnections = active.get()
            lastTick = now
            val persist = now - lastPersist > PERSIST_MS
            if (persist) lastPersist = now
            DownloadStore.changed(persist)
            onProgress(this)
        }
        item.speed = 0
        item.activeConnections = 0
    }

    /** Bir bağlantı: sıradaki parçayı alır; kalmadıysa en büyüğünü böler. */
    private fun workerLoop() {
        while (!stopped) {
            val seg = claim() ?: return
            try {
                active.incrementAndGet()
                download(seg)
            } catch (_: TooManyConnections) {
                // Sunucu bu kadar bağlantıya izin vermiyor: bu bağlantı çekilir,
                // parçası boşa çıkar ve kalan bağlantılardan biri devralır.
                Log.d(TAG, "sunucu bağlantı sınırı; bağlantı sayısı azaltılıyor")
                return
            } finally {
                active.decrementAndGet()
                inProgress.remove(seg)
            }
        }
    }

    private fun claim(): DownloadItem.Segment? = synchronized(item.segments) {
        item.segments.firstOrNull { it.remaining != 0L && it !in inProgress }?.let {
            inProgress.add(it)
            return it
        }
        if (!item.resumable) return null
        // Dinamik bölme: en çok kalanı ortadan ikiye ayır.
        val biggest = item.segments.filter { it in inProgress }.maxByOrNull { it.remaining } ?: return null
        val rem = biggest.remaining
        if (rem < MIN_SPLIT * 2) return null
        val newSeg = synchronized(biggest) {
            val pos = biggest.start + biggest.done
            val mid = pos + (biggest.end - pos + 1) / 2
            val s = DownloadItem.Segment(mid, biggest.end)
            biggest.end = mid - 1
            s
        }
        item.segments.add(item.segments.indexOf(biggest) + 1, newSeg)
        inProgress.add(newSeg)
        newSeg
    }

    private fun download(seg: DownloadItem.Segment) {
        var attempt = 0
        val buf = ByteArray(BUFFER)
        while (!stopped && seg.remaining != 0L) {
            var conn: HttpURLConnection? = null
            try {
                val from = seg.start + seg.done
                val ranged = item.resumable
                if (!ranged && seg.done > 0) {
                    // Range yok: kopan tek akış baştan alınır.
                    seg.done = 0
                }
                conn = connect(item.resolvedUrl ?: item.url, if (ranged) from else 0, if (ranged) seg.end else null)
                val code = conn.responseCode
                if (code == 429 || code == 503) {
                    // Bağlantı sınırı (ör. Hetzner 2'den fazlasına 429 veriyor).
                    if (active.get() > 1) throw TooManyConnections()
                    val wait = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
                    throw RetryLater("HTTP $code", ((wait ?: 2L) * 1000).coerceIn(1000, 30_000))
                }
                if (ranged && code != 206) {
                    // Dosya sunucuda değişmiş (If-Range tuttu ama 200 döndü) ya da adres süresi geçti.
                    if (code == 200) throw FatalDownloadException("Dosya sunucuda değişti")
                    if (code in 400..499 && item.resolvedUrl != null && item.resolvedUrl != item.url) {
                        item.resolvedUrl = null
                        throw IOException("HTTP $code, asıl adres deneniyor")
                    }
                    throw IOException("HTTP $code")
                }
                if (code !in 200..299) {
                    // Yönlendirilen adres (imzalı, süreli) geçersizleşmiş olabilir:
                    // bir kez asıl adresten yeniden çözülür.
                    if (code in 400..499 && item.resolvedUrl != null && item.resolvedUrl != item.url) {
                        item.resolvedUrl = null
                        throw IOException("HTTP $code, asıl adres deneniyor")
                    }
                    if (code in 400..499 && code != 408 && code != 429) throw FatalDownloadException("HTTP $code")
                    throw IOException("HTTP $code")
                }
                val input = conn.inputStream
                val ch = channel ?: throw IOException("Dosya açık değil")
                while (!stopped) {
                    val n = input.read(buf)
                    if (n < 0) break
                    // Sınır, yazma ve ilerleme tek kilit altında: parça bu
                    // arada [claim] tarafından bölünürse sonu kısalır; eskiden
                    // sınır kilitte okunup yazma dışarıda yapıldığından yeni
                    // sınırın ötesine taşan baytlar `done`'u parçadan büyük
                    // yapıyor, indirme bitmiyordu.
                    var len = n.toLong()
                    synchronized(seg) {
                        if (seg.end >= 0) {
                            val max = seg.end - (seg.start + seg.done) + 1
                            if (len > max) len = max
                        }
                        if (len > 0) {
                            write(ch, buf, len.toInt(), seg.start + seg.done)
                            seg.done += len
                        }
                    }
                    if (len > 0) {
                        bytesSinceTick.addAndGet(len)
                        attempt = 0
                    }
                    // Parça bölündüyse kendi sınırına ulaşan bağlantı erken kapanır.
                    if (seg.end >= 0 && seg.start + seg.done > seg.end) break
                }
                if (seg.end < 0 && !stopped) {
                    // Boyut bilinmiyordu: akışın sonu dosyanın sonu.
                    seg.end = seg.start + seg.done - 1
                    item.total = seg.done
                }
                if (seg.end >= 0 && seg.remaining > 0 && !stopped) throw IOException("Bağlantı erken kapandı")
            } catch (e: FatalDownloadException) {
                throw e
            } catch (e: TooManyConnections) {
                throw e
            } catch (e: RetryLater) {
                if (stopped) return
                attempt++
                if (attempt > MAX_RETRIES) throw IOException(e.message)
                try {
                    Thread.sleep(e.waitMs)
                } catch (_: InterruptedException) {
                    return
                }
            } catch (e: IOException) {
                if (stopped) return
                attempt++
                if (attempt > MAX_RETRIES) throw e
                Log.d(TAG, "parça ${seg.start}: deneme $attempt (${e.message})")
                try {
                    Thread.sleep((1000L * attempt).coerceAtMost(8000))
                } catch (_: InterruptedException) {
                    return
                }
            } finally {
                conn?.let { it.disconnect(); open.remove(it) }
            }
        }
    }

    private fun write(ch: FileChannel, buf: ByteArray, len: Int, position: Long) {
        val bb = ByteBuffer.wrap(buf, 0, len)
        var pos = position
        while (bb.hasRemaining()) pos += ch.write(bb, pos)
    }

    /** Yönlendirmeleri elle izler (http↔https geçişini Java kendisi izlemiyor). */
    private fun connect(start: String, from: Long, to: Long?, probe: Boolean = false): HttpURLConnection {
        var url = URL(start)
        repeat(MAX_REDIRECTS) {
            if (stopped && !probe) throw InterruptedIOException("durduruldu")
            val c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            item.userAgent?.let { c.setRequestProperty("User-Agent", it) }
            // Çerez yalnızca indirmenin başladığı siteye ve alt alanlarına gider.
            if (item.cookie != null && sameSite(url.host, URL(item.url).host)) c.setRequestProperty("Cookie", item.cookie)
            item.referer?.let { c.setRequestProperty("Referer", it) }
            // Sıkıştırma kapalı: aksi hâlde bayt aralıkları ve boyut tutmaz.
            c.setRequestProperty("Accept-Encoding", "identity")
            if (probe || from > 0 || to != null) {
                c.setRequestProperty("Range", "bytes=$from-${to ?: ""}")
                if (!probe && from > 0) (item.etag ?: item.lastModified)?.let { c.setRequestProperty("If-Range", it) }
            }
            open.add(c)
            val code = c.responseCode
            if (code in 300..399 && code != 304) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                open.remove(c)
                if (loc.isNullOrEmpty()) throw IOException("HTTP $code")
                url = URL(url, loc)
                return@repeat
            }
            if (probe || item.resolvedUrl == null) item.resolvedUrl = url.toString()
            return c
        }
        throw IOException("Çok fazla yönlendirme")
    }

    private fun sameSite(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        return com.orbit.browser.util.UrlUtils.sameSite(a.lowercase(), b.lowercase())
    }

    // ---------------------------------------------------------------- son

    private fun finish() {
        runCatching { channel?.force(false) }
        val stop = stopRequest.get()
        val err = failure.get()
        try {
            when {
                stop == DownloadItem.State.CANCELED -> {
                    closeChannel()
                    target.delete(item)
                    item.state = DownloadItem.State.CANCELED
                }
                stop == DownloadItem.State.PAUSED -> {
                    closeChannel()
                    item.state = DownloadItem.State.PAUSED
                }
                err != null -> {
                    closeChannel()
                    item.state = DownloadItem.State.FAILED
                    item.error = err.message ?: err.javaClass.simpleName
                    Log.w(TAG, "indirme başarısız: ${item.fileName}: ${item.error}")
                }
                item.segments.all { it.remaining == 0L } -> {
                    val total = item.downloaded
                    // Parçalar dosyayı boşluksuz ve örtüşmesiz kaplamalı.
                    if (item.resumable && !coversExactly(item.total)) {
                        throw IOException("Parçalar dosyayı kaplamıyor (${item.downloaded}/${item.total})")
                    }
                    runCatching { channel?.truncate(total) }
                    closeChannel()
                    item.total = total
                    target.publish(item)
                    item.state = DownloadItem.State.DONE
                    item.completedAt = System.currentTimeMillis()
                }
                else -> {
                    closeChannel()
                    item.state = DownloadItem.State.FAILED
                    item.error = item.error ?: "Tamamlanamadı"
                }
            }
        } catch (t: Throwable) {
            runCatching { closeChannel() }
            item.state = DownloadItem.State.FAILED
            item.error = t.message
            Log.w(TAG, "indirme bitirilemedi: ${item.fileName}: ${t.message}")
        }
        item.speed = 0
        DownloadStore.changed(persist = true)
        onEnded(this)
    }

    private fun coversExactly(total: Long): Boolean = synchronized(item.segments) {
        var next = 0L
        for (seg in item.segments.sortedBy { it.start }) {
            if (seg.start != next || seg.done != seg.end - seg.start + 1) return false
            next = seg.end + 1
        }
        next == total
    }

    private fun closeChannel() {
        runCatching { channel?.close() }
        channel = null
        target.close(item)
    }

    private class FatalDownloadException(msg: String) : IOException(msg)
    private class TooManyConnections : IOException("bağlantı sınırı")
    private class RetryLater(msg: String, val waitMs: Long) : IOException(msg)

    companion object {
        private const val TAG = "DownloadTask"
        private const val BUFFER = 64 * 1024
        /** Bu boyuttan küçük parçalara bölünmez. */
        private const val MIN_SEGMENT = 1L * 1024 * 1024
        /** Dinamik bölmede yarıların en küçük boyutu. */
        private const val MIN_SPLIT = 512L * 1024
        private const val MAX_RETRIES = 6
        private const val MAX_REDIRECTS = 10
        private const val TICK_MS = 500L
        private const val PERSIST_MS = 3000L
    }
}
