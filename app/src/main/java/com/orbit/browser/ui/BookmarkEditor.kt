package com.orbit.browser.ui

import android.app.Activity
import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.orbit.browser.R
import com.orbit.browser.data.BrowserDb
import com.orbit.browser.util.UrlUtils

/** Yer imi adını ve adresini düzenleme penceresi (liste ve yer imleri çubuğu ortak). */
object BookmarkEditor {

    fun show(context: Context, db: BrowserDb, entry: BrowserDb.Entry, onSaved: () -> Unit = {}) {
        val pad = (20 * context.resources.displayMetrics.density).toInt()
        val nameInput = EditText(context).apply {
            hint = context.getString(R.string.bookmark_name_hint)
            setSingleLine()
            setText(entry.title)
        }
        val urlInput = EditText(context).apply {
            hint = context.getString(R.string.bookmark_url_hint)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(entry.url)
        }
        val form = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(nameInput)
            addView(urlInput)
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.bookmark_edit_title)
            .setView(form)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        // Dinleyici sonradan bağlanır: hatalı adreste pencere kapanmamalı.
        val save: View = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        save.setOnClickListener {
            val url = normalize(urlInput.text.toString(), entry.url)
            if (url.isEmpty()) {
                urlInput.error = context.getString(R.string.bookmark_url_invalid)
                urlInput.requestFocus()
                return@setOnClickListener
            }
            save.isEnabled = false
            db.updateBookmark(entry.url, url, nameInput.text.toString().trim()) { saved ->
                if ((context as? Activity)?.isDestroyed == true) return@updateBookmark
                if (saved) {
                    dialog.dismiss()
                    onSaved()
                } else {
                    save.isEnabled = true
                    urlInput.error = context.getString(R.string.bookmark_url_exists)
                    urlInput.requestFocus()
                }
            }
        }
    }

    /** Geçersizse boş döner. */
    private fun normalize(input: String, current: String): String {
        val text = input.trim()
        // Dokunulmayan adres olduğu gibi kalır (özel şemalı yer imleri bozulmasın).
        if (text == current) return current
        // Boş arama şablonu: arama sayılacak metin adres olarak kabul edilmez.
        val url = UrlUtils.normalizeOrSearch(text, "")
        val web = url.startsWith("http://", true) || url.startsWith("https://", true)
        return if (web && UrlUtils.host(url).isEmpty()) "" else url
    }
}
