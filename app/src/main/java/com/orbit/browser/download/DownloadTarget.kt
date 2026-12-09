package com.orbit.browser.download

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap

/**
 * Dosyanın yazıldığı yer: herkese açık "İndirilenler" klasörü.
 *
 *  - Android 10+: MediaStore'da "bekleyen" (IS_PENDING) bir kayıt açılır,
 *    parçalar doğrudan ona konumlu yazılır, bitince görünür yapılır. İzin
 *    gerekmez.
 *  - Android 5–9: doğrudan `Download/` klasörüne yazılır; 6–9'da depolama
 *    izni gerekir ([canWrite]).
 */
class DownloadTarget(private val context: Context) {

    private val app = context.applicationContext
    private val descriptors = ConcurrentHashMap<Long, ParcelFileDescriptor>()

    /** Hedef yoksa oluşturur ve konumlu yazmaya açık bir kanal döndürür. */
    fun openChannel(item: DownloadItem): FileChannel {
        if (Build.VERSION.SDK_INT >= 29) {
            val uri = item.target?.let(Uri::parse) ?: createMediaStoreEntry(item)
            val pfd = app.contentResolver.openFileDescriptor(uri, "rw")
                ?: throw IOException("Dosya açılamadı")
            descriptors[item.id] = pfd
            return FileOutputStream(pfd.fileDescriptor).channel
        }
        val file = item.target?.let(::File) ?: createLegacyFile(item)
        file.parentFile?.mkdirs()
        return RandomAccessFile(file, "rw").channel
    }

    fun close(item: DownloadItem) {
        descriptors.remove(item.id)?.let { runCatching { it.close() } }
    }

    /** İndirme bitti: dosya galeride / dosya yöneticisinde görünür olur. */
    fun publish(item: DownloadItem) {
        val t = item.target ?: return
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            app.contentResolver.update(Uri.parse(t), values, null, null)
        } else {
            MediaScannerConnection.scanFile(app, arrayOf(t), arrayOf(item.mimeType), null)
        }
    }

    fun delete(item: DownloadItem) {
        val t = item.target ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) app.contentResolver.delete(Uri.parse(t), null, null)
            else File(t).delete()
        }
        item.target = null
    }

    /** Hedef hâlâ duruyor mu (kullanıcı dosya yöneticisinden silmiş olabilir). */
    fun exists(item: DownloadItem): Boolean {
        val t = item.target ?: return false
        return if (Build.VERSION.SDK_INT >= 29) {
            // Sorgu, bekleyen (IS_PENDING) kayıtları Android 10'da sahibine
            // bile göstermiyor; yarıda kalan indirme "silinmiş" sanılıp baştan
            // başlıyordu. Açabiliyorsak duruyor.
            runCatching {
                app.contentResolver.openFileDescriptor(Uri.parse(t), "r")?.use { true } ?: false
            }.getOrDefault(false)
        } else File(t).exists()
    }

    /** Dosyayı uygun uygulamada açan istek. */
    fun viewIntent(item: DownloadItem): Intent? {
        val t = item.target ?: return null
        val uri = if (Build.VERSION.SDK_INT >= 29) Uri.parse(t) else
            FileProvider.getUriForFile(app, app.packageName + ".downloads", File(t))
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, item.mimeType ?: "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun createMediaStoreEntry(item: DownloadItem): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, item.fileName)
            mimeFor(item)?.let { put(MediaStore.Downloads.MIME_TYPE, it) }
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("İndirilenler klasörüne yazılamıyor")
        item.target = uri.toString()
        // Aynı adda dosya varsa MediaStore yeni ad verir ("dosya (1).zip").
        app.contentResolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.let { n -> item.fileName = n }
        }
        DownloadStore.changed(persist = true)
        return uri
    }

    private fun createLegacyFile(item: DownloadItem): File {
        @Suppress("DEPRECATION")
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        dir.mkdirs()
        val base = item.fileName.substringBeforeLast('.', item.fileName)
        val ext = item.fileName.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var file = File(dir, item.fileName)
        var n = 1
        while (file.exists()) file = File(dir, "$base ($n)$ext").also { n++ }
        file.createNewFile()
        item.fileName = file.name
        item.target = file.absolutePath
        DownloadStore.changed(persist = true)
        return file
    }

    companion object {
        /**
         * MIME uzantıdan çıkarılır: sunucunun "application/octet-stream"
         * demesi MediaStore'un adın sonuna ".bin" eklemesine yol açıyordu.
         */
        fun mimeFor(item: DownloadItem): String? {
            val ext = item.fileName.substringAfterLast('.', "").lowercase()
            val byExt = if (ext.isNotEmpty()) MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) else null
            return byExt ?: item.mimeType?.takeUnless { it.isBlank() || it.endsWith("octet-stream") }
        }

        /** Android 6–9'da depolama izni var mı (5'te kurulumda verilir, 10+ gerekmez). */
        fun canWrite(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= 29) return true
            // Harici depolama takılı değilse (SD kartsız eski cihaz) yazılacak yer yok.
            if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) return false
            return Build.VERSION.SDK_INT < 23 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }
}
