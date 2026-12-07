package com.orbit.browser.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.sqrt

/**
 * Sekme geçişinde gösterilen küçük ekran görüntüleri (yer tutucu).
 *
 * Uyuyan bir sekmeye dönüldüğünde WebView'i yeniden kurulur ve sayfa ilk
 * kareyi çizene kadar kap boş (siyah/beyaz) kalıyordu. Sekmeden ayrılırken
 * görünen alanın küçültülmüş bir kopyası alınır; o sekmeye dönülünce yeni
 * WebView'in üstünde, sayfa yeterince yüklenene ya da [TIMEOUT_MS] dolana
 * kadar gösterilir.
 *
 * Bellek: görüntüler RGB_565 ve en fazla yarı çözünürlükte, tek görüntü
 * [MAX_BYTES]'ı geçmez; ekrandaki dahil toplam en fazla [MAX_BITMAPS]
 * görüntü tutulur. Yalnızca bellekte durur, diske hiç yazılmaz (gizli
 * sekmeler dahil). Her görüntü yalnızca alındığı sekmeye ve aynı gizlilik
 * sınıfına gösterilir: gizli bir sekmenin görüntüsü normal sekmede (ya da
 * tersi) asla görünmez.
 */
internal class TabSnapshots(private val container: FrameLayout) {

    private class Snap(
        val bitmap: Bitmap,
        val scale: Float,
        val url: String,
        val incognito: Boolean
    )

    /** Ekranda olmayan sekmelerin görüntüleri; ekleme sırası = yaş. */
    private val stored = LinkedHashMap<Long, Snap>()

    private var overlay: ImageView? = null
    private var shown: Snap? = null
    private var shownTabId = NO_TAB

    /**
     * Gösterilen sekme kaydırma konumunu geri getirecek (durum paketiyle
     * uyandı ya da ölüm sonrası yedek kaydırma bekliyor): ilerleme
     * [HIDE_PROGRESS]'e ulaşınca kalkmaz, sayfa önce en üstte görünüp sonra
     * konuma atlıyordu. Yalnızca [release] ya da [TIMEOUT_MS] kaldırır.
     */
    private var waitForRestore = false

    private val timeout = Runnable { hide() }
    private val settle = Runnable { hide() }

    /**
     * [tab]'dan ayrılmadan, WebView'i kaptan çıkarılmadan hemen önce çağrılır.
     * Yer tutucu hâlâ bu sekmenin üstündeyse WebView henüz bir şey
     * çizmemiştir; yeni görüntü almak yerine eldeki geri konur.
     *
     * [next]: geçilen sekme. Yer açmak için görüntü bırakılırken onunki
     * korunur; yoksa üç ve daha fazla sekmede hedefin görüntüsü (genelde en
     * eskisi) tam gösterilmeden önce atılıyordu. Toplam sınır değişmez.
     */
    fun leave(tab: Tab, next: Tab? = null) {
        val keepId = next?.id ?: NO_TAB
        val s = shown
        if (s != null && shownTabId == tab.id) {
            detachOverlay()
            put(tab.id, s, keepId)
            return
        }
        hide()
        capture(tab, keepId)
    }

    /**
     * Yeni kurulan WebView'i kaba eklenmiş [tab] için, varsa kendi görüntüsünü
     * WebView'in hemen üstüne yerleştirir. Görüntü yoksa ya da artık o sayfaya
     * ait değilse eski davranış (boş kap) sürer.
     *
     * [restoring]: sekme kaydırma konumunu geri getirecek; yer tutucu
     * ilerlemeyle değil [release] ile (en geç [TIMEOUT_MS] sonra) kalkar.
     */
    fun show(tab: Tab, restoring: Boolean = false) {
        if (shown != null && shownTabId == tab.id) {
            // Aynı sekme yeniden seçildi (ör. oluşturucu öldükten sonra):
            // görüntü zaten yerinde, yalnızca süre yenilenir.
            container.removeCallbacks(settle)
            container.removeCallbacks(timeout)
            container.postDelayed(timeout, TIMEOUT_MS)
            waitForRestore = restoring
            return
        }
        hide()
        val s = stored.remove(tab.id) ?: return
        val usable = !s.bitmap.isRecycled &&
            s.incognito == tab.incognito &&
            !tab.isHome &&
            s.url == tab.displayUrl()
        if (!usable) {
            s.bitmap.recycle()
            return
        }
        val view = overlay ?: ImageView(container.context).also {
            it.scaleType = ImageView.ScaleType.MATRIX
            it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // Tıklanabilir değil: dokunuşlar alttaki WebView'e geçer.
            it.isClickable = false
            it.isFocusable = false
            overlay = it
        }
        val inverse = 1f / s.scale
        view.imageMatrix = Matrix().apply { setScale(inverse, inverse) }
        view.setImageBitmap(s.bitmap)
        val web = tab.webView
        val index = if (web != null && web.parent === container) container.indexOfChild(web) + 1 else 0
        try {
            container.addView(
                view, index,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        } catch (_: RuntimeException) {
            view.setImageDrawable(null)
            s.bitmap.recycle()
            return
        }
        shown = s
        shownTabId = tab.id
        waitForRestore = restoring
        container.postDelayed(timeout, TIMEOUT_MS)
    }

    /**
     * Sekmenin yükleme ilerlemesi; sayfa yeterince çizildiyse yer tutucu
     * kalkar. Konum geri getirilecekse beklenir ([release]).
     */
    fun onProgress(tab: Tab, progress: Int) {
        if (shown != null && shownTabId == tab.id && !waitForRestore && progress >= HIDE_PROGRESS) hide()
    }

    /**
     * [tab]'ın konumu geri geldi (ya da gelmesi beklenmiyor): yer tutucu
     * [delayMs] sonra kalkar; sayfanın kaydırılmış karesi bu arada çizilir.
     * Tekrar çağrı süreyi baştan alır; [TIMEOUT_MS] üst sınırı değişmez.
     */
    fun release(tab: Tab, delayMs: Long) {
        if (shown == null || shownTabId != tab.id) return
        container.removeCallbacks(settle)
        container.postDelayed(settle, delayMs)
    }

    /** Yer tutucuyu kaldırır ve görüntüsünü bırakır. */
    fun hide() {
        val s = shown ?: run {
            container.removeCallbacks(timeout)
            container.removeCallbacks(settle)
            return
        }
        detachOverlay()
        s.bitmap.recycle()
    }

    /** [tab]'ın görüntüsünü (saklanan ya da ekrandaki) bırakır; sekme kapanışı vb. */
    fun drop(tab: Tab) {
        if (shown != null && shownTabId == tab.id) hide()
        stored.remove(tab.id)?.bitmap?.recycle()
    }

    /** Tüm görüntüleri bırakır (bellek baskısı, tüm sekmeler kapandı). */
    fun clear() {
        hide()
        for (s in stored.values) s.bitmap.recycle()
        stored.clear()
    }

    private fun detachOverlay() {
        container.removeCallbacks(timeout)
        container.removeCallbacks(settle)
        waitForRestore = false
        overlay?.let {
            it.setImageDrawable(null)
            container.removeView(it)
        }
        shown = null
        shownTabId = NO_TAB
    }

    private fun put(tabId: Long, snap: Snap, keepId: Long) {
        stored.remove(tabId)?.let { if (it !== snap) it.bitmap.recycle() }
        evictFor(1, keepId)
        stored[tabId] = snap
    }

    /**
     * [incoming] yeni görüntüye yer açar; en eski saklanan görüntü bırakılır,
     * ama [keepId] sekmesininki (az sonra gösterilecek hedef) atlanır. Yer
     * yalnızca onu bırakarak açılabiliyorsa yeni görüntü sınırı aşmasın diye
     * [capture] hiç alınmaz (bkz. [hasRoomFor]).
     */
    private fun evictFor(incoming: Int, keepId: Long) {
        val onScreen = if (shown != null) 1 else 0
        val iter = stored.entries.iterator()
        while (stored.size + onScreen + incoming > MAX_BITMAPS && iter.hasNext()) {
            val entry = iter.next()
            if (entry.key == keepId) continue
            iter.remove()
            entry.value.bitmap.recycle()
        }
    }

    /** [evictFor] sonrası yeni görüntü sınırın içinde kalıyor mu? */
    private fun hasRoomFor(incoming: Int): Boolean {
        val onScreen = if (shown != null) 1 else 0
        return stored.size + onScreen + incoming <= MAX_BITMAPS
    }

    /**
     * Görünen alanı küçük ölçekli bir yazılım tuvaline çizer. Tuval ölçeği
     * küçük olduğundan Chromium da düşük çözünürlükte rasterleştirir; maliyet
     * tam boy bir ekran görüntüsünün küçük bir kısmıdır. Her hata ya da bellek yetmezliği
     * sessizce yutulur: yer tutucu olmadan eski davranış sürer.
     */
    private fun capture(tab: Tab, keepId: Long) {
        // Eski görüntü bayatladı; yenisi alınamazsa da gösterilmemeli.
        stored.remove(tab.id)?.bitmap?.recycle()
        val web = tab.webView ?: return
        if (tab.isHome || web.parent !== container || !web.isShown) return
        val w = web.width
        val h = web.height
        if (w <= 0 || h <= 0) return
        val scale = minOf(MAX_SCALE, sqrt(MAX_BYTES / (w.toFloat() * h * BYTES_PER_PIXEL)))
        val bw = (w * scale).toInt()
        val bh = (h * scale).toInt()
        if (bw <= 0 || bh <= 0) return
        evictFor(1, keepId)
        if (!hasRoomFor(1)) return
        var bitmap: Bitmap? = null
        try {
            bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565)
            val canvas = Canvas(bitmap)
            val s = bw.toFloat() / w
            canvas.scale(s, s)
            // View.draw kaydırmayı uygulamaz (onu ebeveyn yapar); görünen
            // alan için tuval kaydırma kadar geri çekilir.
            canvas.translate(-web.scrollX.toFloat(), -web.scrollY.toFloat())
            web.draw(canvas)
            stored[tab.id] = Snap(bitmap, s, tab.displayUrl(), tab.incognito)
        } catch (_: OutOfMemoryError) {
            bitmap?.recycle()
        } catch (_: Exception) {
            bitmap?.recycle()
        }
    }

    private companion object {
        const val NO_TAB = -1L
        const val MAX_BITMAPS = 2
        /** Tek görüntü için üst sınır (~0,6 MB). */
        const val MAX_BYTES = 600f * 1024f
        const val MAX_SCALE = 0.5f
        const val BYTES_PER_PIXEL = 2
        /** Bu ilerlemeden sonra sayfanın kendisi gösterilir. */
        const val HIDE_PROGRESS = 80
        const val TIMEOUT_MS = 3000L
    }
}
