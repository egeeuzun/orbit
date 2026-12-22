package com.orbit.browser.pdf

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.util.SparseArray
import kotlin.system.exitProcess

/**
 * PDF'i Android'in kendi çizicisiyle, yetkisiz ayrı bir süreçte
 * (`isolatedProcess`) açar. PDF internetten gelen güvenilmez veridir: bozuk ya
 * da kötü niyetli bir dosya çiziciyi çökertirse tarayıcı ve sekmeler
 * etkilenmez, ele geçirirse de uygulamanın dosyalarına ulaşamaz.
 *
 * Yanıt, bitmap yazılır yazılmaz bırakılabilsin diye AIDL yerine doğrudan
 * [Parcel] ile verilir; bitmap ortak bellekten geçer.
 */
class PdfRenderService : Service() {

    private class Doc(val fd: ParcelFileDescriptor, val renderer: PdfRenderer)

    // Çizici aynı anda tek sayfa açabilir ve iş parçacığı güvenli değildir.
    private val docs = SparseArray<Doc>()
    private var nextId = 1

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (reply == null) return super.onTransact(code, data, null, flags)
            synchronized(docs) {
                when (code) {
                    OPEN -> open(data, reply)
                    RENDER -> render(data, reply)
                    CLOSE -> close(data.readInt())
                    else -> return super.onTransact(code, data, reply, flags)
                }
            }
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private fun open(data: Parcel, reply: Parcel) {
        val fd = ParcelFileDescriptor.CREATOR.createFromParcel(data)
        val renderer = try {
            PdfRenderer(fd)
        } catch (t: Throwable) {
            runCatching { fd.close() }
            reply.writeInt(if (t is SecurityException) PASSWORD else FAILED)
            return
        }
        val id = nextId++
        docs.put(id, Doc(fd, renderer))
        reply.writeInt(OK)
        reply.writeInt(id)
        reply.writeInt(renderer.pageCount)
    }

    /** Sayfanın [w]x[h] piksellik bir bölümünü çizer; `scale` nokta (1/72 inç) başına pikseldir. */
    private fun render(data: Parcel, reply: Parcel) {
        val doc = docs.get(data.readInt())
        val index = data.readInt()
        val fitWidth = data.readInt()
        val maxPixels = data.readInt()
        val zoom = data.readFloat()
        val x = data.readInt()
        val y = data.readInt()
        var w = data.readInt()
        var h = data.readInt()
        var bitmap: Bitmap? = null
        val start = reply.dataPosition()
        try {
            doc!!.renderer.openPage(index).use { page ->
                val pw = page.width.coerceAtLeast(1)
                val ph = page.height.coerceAtLeast(1)
                var scale = fitWidth.toFloat() / pw * zoom
                if (w <= 0) {
                    // Bütün sayfa: uzun sayfalar bellek sınırına sığacak kadar küçültülür.
                    val pixels = (pw * scale).toDouble() * (ph * scale)
                    if (pixels > maxPixels) scale *= Math.sqrt(maxPixels / pixels).toFloat()
                    w = (pw * scale).toInt().coerceIn(1, MAX_SIDE)
                    h = (ph * scale).toInt().coerceIn(1, MAX_SIDE)
                }
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bitmap = b
                // Sayfalar saydam çizilir; kâğıt rengini biz veririz.
                b.eraseColor(Color.WHITE)
                val m = Matrix().apply { setScale(scale, scale); postTranslate(-x.toFloat(), -y.toFloat()) }
                page.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                reply.writeInt(OK)
                reply.writeInt(pw)
                reply.writeInt(ph)
                b.writeToParcel(reply, 0)
            }
        } catch (_: Throwable) {
            reply.setDataPosition(start)
            reply.setDataSize(start)
            reply.writeInt(FAILED)
        } finally {
            bitmap?.recycle()
        }
    }

    private fun close(id: Int) {
        val doc = docs.get(id) ?: return
        docs.remove(id)
        runCatching { doc.renderer.close() }
        runCatching { doc.fd.close() }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Boş süreç önbellekte bekleyip bellek tutmasın.
        exitProcess(0)
    }

    companion object {
        const val OPEN = IBinder.FIRST_CALL_TRANSACTION
        const val RENDER = IBinder.FIRST_CALL_TRANSACTION + 1
        const val CLOSE = IBinder.FIRST_CALL_TRANSACTION + 2

        const val OK = 0
        const val FAILED = 1
        const val PASSWORD = 2

        private const val MAX_SIDE = 8192
    }
}
