package com.orbit.browser.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * Başlangıç ekranının kullanıcı fotoğrafı.
 *
 * Seçilen görsel olduğu gibi tutulmaz: uzun kenarı [STORE_MAX_PX]'e küçültülüp,
 * EXIF yönü uygulanarak `files/home_background.jpg`ye yazılır. Böylece kaynak
 * (galeri izni, silinen dosya, 50 MP fotoğraf) sonradan sorun çıkarmaz ve
 * çözme maliyeti küçük kalır. Gösterirken de [load] ekranın yarısı kadar
 * örneklenip RGB_565 ile çözer: üstünde yarı saydam katman olduğu için fark
 * edilmez, 1 GB'lık cihazda bellek dörtte birine iner.
 */
object HomeBackground {

    private const val TAG = "HomeBackground"
    private const val FILE = "home_background.jpg"
    private const val STORE_MAX_PX = 1600

    fun file(context: Context): File = File(context.filesDir, FILE)

    /** Arka plan iş parçacığında çağrılır; başarıda `true`. */
    fun import(context: Context, uri: Uri): Boolean = try {
        val cr = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalArgumentException("görsel değil")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= STORE_MAX_PX) sample *= 2
        val decoded = cr.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IllegalArgumentException("çözülemedi")
        val oriented = rotate(decoded, exifRotation(context, uri))
        val scaled = scaleDown(oriented, STORE_MAX_PX)
        val tmp = File(context.filesDir, "$FILE.tmp")
        FileOutputStream(tmp).use { scaled.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        if (!tmp.renameTo(file(context))) throw IllegalStateException("yazılamadı")
        true
    } catch (t: Throwable) {
        Log.w(TAG, "fotoğraf alınamadı: ${t.message}")
        false
    }

    fun clear(context: Context) {
        file(context).delete()
    }

    /** En az [minW]x[minH]'yi kaplayacak kadar örneklenmiş görsel; yoksa `null`. */
    fun load(context: Context, minW: Int, minH: Int): Bitmap? {
        val f = file(context)
        if (!f.exists()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= minW && bounds.outHeight / (sample * 2) >= minH) sample *= 2
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            })
        } catch (t: Throwable) {
            Log.w(TAG, "fotoğraf çözülemedi: ${t.message}")
            null
        }
    }

    private fun exifRotation(context: Context, uri: Uri): Int {
        if (Build.VERSION.SDK_INT < 24) return 0
        return try {
            context.contentResolver.openInputStream(uri)?.use {
                when (android.media.ExifInterface(it).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL
                )) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (t: Throwable) {
            0
        }
    }

    private fun rotate(b: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return b
        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        if (r !== b) b.recycle()
        return r
    }

    private fun scaleDown(b: Bitmap, maxPx: Int): Bitmap {
        val long = maxOf(b.width, b.height)
        if (long <= maxPx) return b
        val f = maxPx.toFloat() / long
        val r = Bitmap.createScaledBitmap(b, (b.width * f).toInt(), (b.height * f).toInt(), true)
        if (r !== b) b.recycle()
        return r
    }
}
