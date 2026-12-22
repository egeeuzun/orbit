package com.orbit.browser.pdf

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.concurrent.thread

/** Hazır bir PDF'i yazdırır: sayfa seçimini ve ölçeklemeyi sistem yapar. */
class PdfPrintAdapter(private val context: Context, private val uri: Uri, private val name: String) :
    PrintDocumentAdapter() {

    override fun onLayout(
        old: PrintAttributes?, new: PrintAttributes?, signal: CancellationSignal?,
        callback: LayoutResultCallback, extras: Bundle?
    ) {
        if (signal?.isCanceled == true) return callback.onLayoutCancelled()
        callback.onLayoutFinished(
            PrintDocumentInfo.Builder(name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), false
        )
    }

    override fun onWrite(
        pages: Array<out PageRange>?, destination: ParcelFileDescriptor, signal: CancellationSignal?,
        callback: WriteResultCallback
    ) {
        thread(name = "pdf-print") {
            try {
                context.contentResolver.openFileDescriptor(uri, "r")!!.use { source ->
                    FileInputStream(source.fileDescriptor).use { input ->
                        FileOutputStream(destination.fileDescriptor).use { input.copyTo(it) }
                    }
                }
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) {
                callback.onWriteFailed(e.message)
            }
        }
    }
}
