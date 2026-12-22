package com.orbit.browser.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Sayfaları alt alta gösterir; kaydırma, parmakla ve çift dokunarak
 * yakınlaştırma.
 *
 * Bellekte yalnızca görünen ve komşu sayfalar durur. Yakınlaştırınca bütün
 * sayfa büyütülmez, ekranda görünen bölümü ayrıca keskin çizilir ([Tile]):
 * bellek kullanımı yakınlaştırmayla artmaz.
 *
 * "Belge" koordinatı: ölçek 1'de, sayfa genişliği görünümün genişliği.
 */
class PdfView(context: Context) : View(context) {

    private class Tile(val page: Int, val rect: RectF, val scale: Float, val bitmap: Bitmap)

    var onPageChanged: ((page: Int, count: Int) -> Unit)? = null
    /** Çizim süreci öldü. */
    var onDead: (() -> Unit)? = null

    private var doc: PdfDocument? = null
    private var ratios = FloatArray(0)   // yükseklik / genişlik
    private var known = BooleanArray(0)
    private var tops = FloatArray(1)
    private val pages = HashMap<Int, Bitmap>()
    private val failed = HashSet<Int>()
    private val tiles = HashMap<Int, Tile>()

    private var scale = 1f
    private var offX = 0f                // ekran pikseli
    private var offY = 0f
    private var shownPage = -1
    private var pendingPage = -1f        // düzen bilinmeden istenen konum

    private val gap = 8 * resources.displayMetrics.density
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paper = Paint().apply { color = Color.WHITE }
    private val dst = RectF()
    private val src = Rect()

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "pdf-render") }
    private var busy = false
    private var released = false
    private var paused = false
    /** Belge ya da boyut değişince artar; eski çizimlerin sonucu atılır. */
    private var generation = 0

    private val scroller = OverScroller(context)
    private var scaling = false
    private val lowRam = (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).isLowRamDevice ||
        Runtime.getRuntime().maxMemory() <= 128L * 1024 * 1024
    private val maxPagePixels = if (lowRam) 2_000_000 else 5_000_000

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaling) return false
            moveTo(offX + dx, offY + dy)
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (scaling) return false
            scroller.fling(offX.toInt(), offY.toInt(), -vx.toInt(), -vy.toInt(), 0, maxX().toInt(), 0, maxY().toInt())
            postInvalidateOnAnimation()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomTo(if (scale > 1.05f) 1f else DOUBLE_TAP_SCALE, e.x, e.y)
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean = performClick()
    })

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            scaling = true
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoomTo(scale * d.scaleFactor, d.focusX, d.focusY)
            return true
        }

        override fun onScaleEnd(d: ScaleGestureDetector) {
            scaling = false
            requestRender()
        }
    })

    init {
        isFocusable = true
        isVerticalScrollBarEnabled = true
        setWillNotDraw(false)
    }

    // --------------------------------------------------------------- belge

    /** [at]: [position]'dan daha önce alınmış konum. */
    fun show(document: PdfDocument, at: Float = 0f) {
        generation++
        doc = document
        clearBitmaps()
        failed.clear()
        // İlk sayfa çizilene kadar A4 varsayılır.
        ratios = FloatArray(document.pageCount) { A4 }
        known = BooleanArray(document.pageCount)
        shownPage = -1
        pendingPage = at
        layoutPages()
        requestRender()
        invalidate()
    }

    /** Sayfa numarası + sayfanın içindeki oran. */
    val position: Float
        get() {
            if (pendingPage >= 0f) return pendingPage
            if (ratios.isEmpty() || width == 0) return 0f
            val y = offY / scale
            val p = pageAt(y)
            return p + ((y - tops[p]) / pageHeight(p)).coerceIn(0f, 0.99f)
        }

    /** Görünmüyorken bitmap'ler bırakılır; dönünce yeniden çizilir. */
    fun setPaused(value: Boolean) {
        if (paused == value) return
        paused = value
        if (value) {
            generation++
            clearBitmaps()
        } else {
            requestRender()
            invalidate()
        }
    }

    fun release() {
        released = true
        generation++
        scroller.forceFinished(true)
        clearBitmaps()
        val d = doc
        doc = null
        worker.execute { d?.close() }
        worker.shutdown()
    }

    private fun clearBitmaps() {
        pages.values.forEach { it.recycle() }
        pages.clear()
        tiles.values.forEach { it.bitmap.recycle() }
        tiles.clear()
    }

    // --------------------------------------------------------------- düzen

    private fun pageHeight(p: Int) = width * ratios[p]

    private fun layoutPages() {
        val n = ratios.size
        if (tops.size != n + 1) tops = FloatArray(n + 1)
        var y = 0f
        for (i in 0 until n) {
            tops[i] = y
            y += pageHeight(i) + gap
        }
        tops[n] = y
        if (pendingPage >= 0f && width > 0 && n > 0) {
            val p = pendingPage.toInt().coerceIn(0, n - 1)
            offY = (tops[p] + (pendingPage - p) * pageHeight(p)) * scale
            // Asıl sayfa boyutu öğrenilene kadar istenen konum korunur.
            if (known[p]) pendingPage = -1f
        }
        clamp()
    }

    private fun maxX() = max(0f, width * scale - width)
    private fun maxY() = max(0f, (tops.last() - gap) * scale - height)

    private fun clamp() {
        offX = offX.coerceIn(0f, maxX())
        offY = offY.coerceIn(0f, maxY())
    }

    private fun pageAt(docY: Float): Int {
        val i = java.util.Arrays.binarySearch(tops, 0, ratios.size, docY)
        return (if (i >= 0) i else -i - 2).coerceIn(0, max(0, ratios.size - 1))
    }

    private fun moveTo(x: Float, y: Float) {
        pendingPage = -1f
        offX = x
        offY = y
        clamp()
        awakenScrollBars()
        invalidate()
        requestRender()
    }

    private fun zoomTo(target: Float, fx: Float, fy: Float) {
        val next = target.coerceIn(1f, MAX_SCALE)
        val k = next / scale
        scale = next
        moveTo((offX + fx) * k - fx, (offY + fy) * k - fy)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (ratios.isEmpty()) return
        if (w != oldw && oldw > 0) {
            // Döndürme: aynı yerde kal, sayfaları yeni genişlikte çiz.
            val at = if (pendingPage >= 0f) pendingPage else {
                val y = offY / scale
                val p = pageAt(y)
                p + ((y - tops[p]) / (oldw * ratios[p])).coerceIn(0f, 0.99f)
            }
            generation++
            clearBitmaps()
            pendingPage = at
        }
        layoutPages()
        requestRender()
    }

    // --------------------------------------------------------------- çizim

    override fun onDraw(canvas: Canvas) {
        val n = ratios.size
        if (n == 0 || width == 0) return
        val first = pageAt(offY / scale)
        var p = first
        while (p < n && tops[p] * scale < offY + height) {
            dst.set(-offX, tops[p] * scale - offY, width * scale - offX, (tops[p] + pageHeight(p)) * scale - offY)
            val page = pages[p]
            if (page == null) canvas.drawRect(dst, paper) else canvas.drawBitmap(page, null, dst, paint)
            tiles[p]?.let { t ->
                src.set(0, 0, t.bitmap.width, t.bitmap.height)
                dst.set(
                    t.rect.left * scale - offX, (tops[p] + t.rect.top) * scale - offY,
                    t.rect.right * scale - offX, (tops[p] + t.rect.bottom) * scale - offY
                )
                canvas.drawBitmap(t.bitmap, src, dst, paint)
            }
            p++
        }
        val current = pageAt((offY + height / 3f) / scale)
        if (current != shownPage) {
            shownPage = current
            // Çizim sırasında başka görünümü değiştirmemek için bir tur sonra.
            post { if (!released) onPageChanged?.invoke(current, n) }
        }
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            moveTo(scroller.currX.toFloat(), scroller.currY.toFloat())
            postInvalidateOnAnimation()
            if (scroller.isFinished) requestRender()
        }
    }

    override fun computeVerticalScrollRange() = (tops.last() * scale).toInt()
    override fun computeVerticalScrollOffset() = offY.toInt()
    override fun computeVerticalScrollExtent() = height
    override fun canScrollVertically(direction: Int) = if (direction < 0) offY > 0 else offY < maxY()

    /**
     * Sıradaki en gerekli işi başlatır: görünen sayfalar, sonra görünen
     * bölümlerin keskin hâli, sonra komşu sayfalar. Aynı anda tek iş yürür;
     * hızlı kaydırınca geçilen sayfalar kuyrukta birikmez.
     */
    private fun requestRender() {
        val d = doc ?: return
        if (busy || released || paused || width == 0 || height == 0 || ratios.isEmpty()) return
        val first = pageAt(offY / scale)
        val last = max(first, pageAt((offY + height - 1) / scale))
        trim(first, last)

        val want = (first..last).firstOrNull(::missing)
        if (want != null) return renderPage(d, want)
        if (!scaling && scroller.isFinished) {
            for (p in first..last) {
                val rect = sharpRect(p) ?: continue
                return renderTile(d, p, rect)
            }
        }
        val near = intArrayOf(last + 1, first - 1).firstOrNull { it in ratios.indices && missing(it) }
        if (near != null) renderPage(d, near)
    }

    private fun missing(p: Int) = p !in pages && p !in failed

    private fun trim(first: Int, last: Int) {
        val it = pages.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key < first - 1 || e.key > last + 1) { e.value.recycle(); it.remove() }
        }
        val t = tiles.entries.iterator()
        while (t.hasNext()) {
            val e = t.next()
            if (e.key !in first..last || scale <= 1f && !blurry(e.key)) { e.value.bitmap.recycle(); t.remove() }
        }
    }

    /** Sayfanın hazır bitmap'i bu ölçekte bulanık mı kalıyor. */
    private fun blurry(p: Int): Boolean {
        val b = pages[p] ?: return false
        return b.width * 1.15f < width * scale
    }

    /** Yeniden keskin çizilmesi gereken görünür bölüm (sayfa içi belge koordinatı). */
    private fun sharpRect(p: Int): RectF? {
        if (!blurry(p)) return null
        val top = tops[p]
        val r = RectF(
            offX / scale, max(0f, offY / scale - top),
            min(width.toFloat(), (offX + width) / scale), min(pageHeight(p), (offY + height) / scale - top)
        )
        if (r.width() * scale < 1f || r.height() * scale < 1f) return null
        val t = tiles[p] ?: return r
        val slack = 2f / scale
        val covered = t.scale == scale && t.rect.left <= r.left + slack && t.rect.top <= r.top + slack &&
            t.rect.right >= r.right - slack && t.rect.bottom >= r.bottom - slack
        return if (covered) null else r
    }

    private fun renderPage(d: PdfDocument, p: Int) {
        val w = width
        run({ d.page(p, w, maxPagePixels) }) { page ->
            if (page == null) {
                failed.add(p)
                return@run
            }
            pages.put(p, page.bitmap)?.recycle()
            learn(p, page)
        }
    }

    private fun renderTile(d: PdfDocument, p: Int, rect: RectF) {
        val s = scale
        val w = width
        val x = (rect.left * s).toInt()
        val y = (rect.top * s).toInt()
        // Yukarı yuvarlanır: bir piksel eksik kalan bölüm durmadan yeniden çizilirdi.
        val tw = (ceil(rect.right * s).toInt() - x).coerceIn(1, w + 2)
        val th = (ceil(rect.bottom * s).toInt() - y).coerceIn(1, height + 2)
        run({ d.region(p, w, s, x, y, tw, th) }) { page ->
            // Olmazsa sayfanın bulanık hâli kalır; aynı istek yinelenmesin.
            val bitmap = page?.bitmap ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            val at = RectF(x / s, y / s, (x + tw) / s, (y + th) / s)
            tiles.put(p, Tile(p, at, s, bitmap))?.bitmap?.recycle()
        }
    }

    private fun run(work: () -> PdfDocument.Page?, done: (PdfDocument.Page?) -> Unit) {
        busy = true
        val gen = generation
        worker.execute {
            var dead = false
            val page = try {
                work()
            } catch (_: RemoteException) {
                dead = true
                null
            } catch (_: RuntimeException) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
            main.post {
                busy = false
                when {
                    released || gen != generation -> page?.bitmap?.recycle()
                    dead -> {
                        doc = null
                        onDead?.invoke()
                        return@post
                    }
                    else -> done(page)
                }
                invalidate()
                requestRender()
            }
        }
    }

    /** Gerçek sayfa boyutu; üstteki sayfa değişince ekrandaki içerik kaymaz. */
    private fun learn(p: Int, page: PdfDocument.Page) {
        val ratio = page.height.toFloat() / page.width
        val first = !known.any { it }
        known[p] = true
        if (!first && ratios[p] == ratio && pendingPage < 0f) return
        val anchor = pageAt(offY / scale)
        val inside = offY / scale - tops[anchor]
        ratios[p] = ratio
        // Belgelerin çoğunda bütün sayfalar aynı boydadır: ilk ölçü hepsine uygulanır.
        if (first) for (i in ratios.indices) if (!known[i]) ratios[i] = ratio
        layoutPages()
        if (pendingPage < 0f && anchor > p) {
            offY = (tops[anchor] + inside) * scale
            clamp()
        }
    }

    // --------------------------------------------------------------- girdi

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (ratios.isEmpty()) return false
        pinch.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL) {
            moveTo(offX, offY - event.getAxisValue(MotionEvent.AXIS_VSCROLL) * 64 * resources.displayMetrics.density)
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val step = when (keyCode) {
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE -> height * 0.9f
            KeyEvent.KEYCODE_PAGE_UP -> -height * 0.9f
            KeyEvent.KEYCODE_DPAD_DOWN -> height * 0.15f
            KeyEvent.KEYCODE_DPAD_UP -> -height * 0.15f
            else -> return super.onKeyDown(keyCode, event)
        }
        moveTo(offX, offY + step)
        return true
    }

    /** Araç çubuğundaki − / +; ekranın ortası yerinde kalır. */
    fun zoomBy(factor: Float) {
        if (ratios.isEmpty()) return
        scroller.forceFinished(true)
        zoomTo(scale * factor, width / 2f, height / 2f)
    }

    fun goToPage(page: Int) {
        if (page !in ratios.indices) return
        scroller.forceFinished(true)
        moveTo(offX, tops[page] * scale)
    }

    private companion object {
        const val A4 = 1.4142f
        const val MAX_SCALE = 6f
        const val DOUBLE_TAP_SCALE = 2.5f
    }
}
