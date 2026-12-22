package com.orbit.browser.pdf

import android.graphics.Bitmap
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException

/** [PdfRenderService]'te açık bir belge. Çağrılar bekletir: arka planda kullanılmalı. */
class PdfDocument private constructor(private val service: IBinder, private val id: Int, val pageCount: Int) {

    class PasswordException : Exception()
    class Page(val width: Int, val height: Int, val bitmap: Bitmap)

    /** Bütün sayfa, [fitWidth] piksel genişliğinde (en çok [maxPixels] piksel). */
    @Throws(RemoteException::class)
    fun page(index: Int, fitWidth: Int, maxPixels: Int): Page? = render(index, fitWidth, maxPixels, 1f, 0, 0, 0, 0)

    /** Sayfanın, [fitWidth] * [zoom] genişliğe büyütülmüş hâlinden bir bölüm. */
    @Throws(RemoteException::class)
    fun region(index: Int, fitWidth: Int, zoom: Float, x: Int, y: Int, w: Int, h: Int): Page? =
        render(index, fitWidth, 0, zoom, x, y, w, h)

    private fun render(index: Int, fitWidth: Int, maxPixels: Int, zoom: Float, x: Int, y: Int, w: Int, h: Int): Page? =
        call(service, PdfRenderService.RENDER, {
            it.writeInt(id); it.writeInt(index); it.writeInt(fitWidth); it.writeInt(maxPixels)
            it.writeFloat(zoom); it.writeInt(x); it.writeInt(y); it.writeInt(w); it.writeInt(h)
        }) {
            if (it.readInt() != PdfRenderService.OK) null
            else Page(it.readInt(), it.readInt(), Bitmap.CREATOR.createFromParcel(it))
        }

    fun close() {
        try {
            call(service, PdfRenderService.CLOSE, { it.writeInt(id) }) { }
        } catch (_: RemoteException) {
            // Süreç zaten kapanmış.
        }
    }

    companion object {
        /** Açılamazsa `null`; parola istiyorsa [PasswordException]. [fd] kapatılmaz. */
        @Throws(RemoteException::class, PasswordException::class)
        fun open(service: IBinder, fd: ParcelFileDescriptor): PdfDocument? =
            call(service, PdfRenderService.OPEN, { fd.writeToParcel(it, 0) }) {
                when (it.readInt()) {
                    PdfRenderService.OK -> PdfDocument(service, it.readInt(), it.readInt())
                    PdfRenderService.PASSWORD -> throw PasswordException()
                    else -> null
                }
            }

        private inline fun <T> call(service: IBinder, code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): T {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                write(data)
                if (!service.transact(code, data, reply, 0)) throw RemoteException()
                return read(reply)
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }
}
