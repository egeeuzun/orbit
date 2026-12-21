package com.orbit.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.orbit.browser.R

/** Bağlantıyı kopyalama ve paylaşma; sayfa menüsü, geçmiş ve yer imleri kullanır. */
object LinkActions {

    fun copy(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        try {
            cm.setPrimaryClip(ClipData.newPlainText("Orbit", text))
        } catch (_: RuntimeException) {
            // Çok uzun adres Binder sınırını aşabilir.
            return
        }
        // Android 13+ kopyalamayı kendisi bildirir.
        if (android.os.Build.VERSION.SDK_INT < 33) {
            Toast.makeText(context, R.string.qr_copied, Toast.LENGTH_SHORT).show()
        }
    }

    fun share(context: Context, url: String, title: String?) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
            putExtra(Intent.EXTRA_SUBJECT, title.orEmpty())
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.share)))
    }
}
