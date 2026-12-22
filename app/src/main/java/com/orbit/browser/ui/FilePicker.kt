package com.orbit.browser.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/** Sayfadaki dosya alanı için sistem seçicisi. Etkinlik başlamadan kurulmalıdır. */
class FilePicker(activity: ComponentActivity) {

    private var callback: ValueCallback<Array<Uri>>? = null

    private val launcher = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val pending = callback ?: return@registerForActivityResult
        callback = null
        pending.onReceiveValue(
            if (result.resultCode == Activity.RESULT_OK) {
                // `parseResult` eski WebView'lerde çoklu seçimin (clipData)
                // yalnızca ilk dosyasını veriyor.
                val clip = result.data?.clipData
                if (clip != null && clip.itemCount > 0) {
                    (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }.toTypedArray()
                } else {
                    WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
                }
            } else null
        )
    }

    fun open(next: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        callback?.onReceiveValue(null)
        callback = next
        return try {
            val intent = params.createIntent()
            if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            launcher.launch(intent)
            true
        } catch (_: ActivityNotFoundException) {
            callback = null
            false
        }
    }
}
