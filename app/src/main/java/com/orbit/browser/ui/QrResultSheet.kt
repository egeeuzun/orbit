package com.orbit.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.util.TypedValue
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R

/**
 * Taranan QR kodun içeriği. Bağlantı kendiliğinden açılmaz: adres önce
 * gösterilir (sahte QR ile oltalamaya karşı), kullanıcı "Aç" der.
 */
class QrResultSheet(
    private val context: Context,
    private val text: String,
    private val onOpen: (url: String) -> Unit,
    private val onSearch: (query: String) -> Unit,
    /** tel:, mailto:, geo: gibi adresleri uygun uygulamada açar. */
    private val onExternal: (Uri) -> Unit,
) {

    sealed class Content {
        data class Web(val url: String) : Content()
        data class Wifi(val ssid: String, val password: String?) : Content()
        data class External(val uri: Uri) : Content()
        data class Text(val text: String) : Content()
    }

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    fun show() {
        val dialog = BottomSheetDialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(16))
            addSheetHandle()
        }
        val onSurface = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurface)
        val onVariant = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurfaceVariant)

        val content = parse(text)
        root.addView(label(context.getString(
            when (content) {
                is Content.Web -> R.string.qr_result_link
                is Content.Wifi -> R.string.qr_result_wifi
                else -> R.string.qr_result_text
            }
        ), 13f, onVariant, bold = true))

        val shown = when (content) {
            is Content.Web -> content.url
            is Content.Wifi -> content.ssid
            is Content.External -> content.uri.toString()
            is Content.Text -> content.text
        }
        root.addView(label(shown, 16f, onSurface).apply {
            setTextIsSelectable(true)
            setPadding(0, dp(8), 0, dp(16))
            maxLines = 12
        })

        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.END
        }
        fun button(label: Int, primary: Boolean, onClick: () -> Unit) {
            val b = if (primary) MaterialButton(context) else MaterialButton(
                context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
            )
            b.setText(label)
            b.setOnClickListener { dialog.dismiss(); onClick() }
            buttons.addView(b, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) })
        }

        when (content) {
            is Content.Web -> {
                button(R.string.qr_copy, false) { copy(content.url) }
                button(R.string.qr_open, true) { onOpen(content.url) }
            }
            is Content.Wifi -> {
                if (!content.password.isNullOrEmpty()) {
                    button(R.string.qr_wifi_copy_password, true) { copy(content.password) }
                } else {
                    button(R.string.qr_copy, true) { copy(content.ssid) }
                }
            }
            is Content.External -> {
                button(R.string.qr_copy, false) { copy(content.uri.toString()) }
                button(R.string.qr_open, true) { onExternal(content.uri) }
            }
            is Content.Text -> {
                button(R.string.qr_copy, false) { copy(content.text) }
                button(R.string.qr_search, true) { onSearch(content.text) }
            }
        }
        root.addView(buttons)

        dialog.setContentView(android.widget.ScrollView(context).apply { addView(root) })
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }

    private fun copy(value: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("QR", value))
        Toast.makeText(context, R.string.qr_copied, Toast.LENGTH_SHORT).show()
    }

    private fun label(s: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    companion object {
        private val EXTERNAL_SCHEMES = setOf("tel", "mailto", "sms", "smsto", "geo", "market")
        private val HOST_LIKE = Regex("""^[\w-]+(\.[\w-]+)+(:\d+)?(/\S*)?$""")

        /** QR metninin türü. Yalnızca http(s) web bağlantısı sayılır. */
        fun parse(raw: String): Content {
            val text = raw.trim()
            val lower = text.lowercase()
            if (lower.startsWith("http://") || lower.startsWith("https://")) {
                return Content.Web(text)
            }
            if (lower.startsWith("wifi:")) parseWifi(text)?.let { return it }
            val scheme = lower.substringBefore(':', "")
            if (scheme in EXTERNAL_SCHEMES) return Content.External(Uri.parse(text))
            // "orbit.example.com/x" gibi şemasız adresler.
            if (!text.contains(' ') && !text.contains('\n') && HOST_LIKE.matches(text) &&
                android.util.Patterns.WEB_URL.matcher(text).matches()
            ) return Content.Web(com.orbit.browser.util.LocalHosts.defaultScheme(text) + text)
            return Content.Text(text)
        }

        /** `WIFI:T:WPA;S:ağ;P:şifre;;` — `\` ile kaçışlı alanlar. */
        private fun parseWifi(text: String): Content.Wifi? {
            val fields = HashMap<Char, String>()
            var i = 5
            while (i < text.length) {
                if (i + 1 < text.length && text[i + 1] == ':') {
                    val key = text[i].uppercaseChar()
                    val sb = StringBuilder()
                    var j = i + 2
                    while (j < text.length && text[j] != ';') {
                        if (text[j] == '\\' && j + 1 < text.length) j++
                        sb.append(text[j]); j++
                    }
                    fields[key] = sb.toString()
                    i = j + 1
                } else i++
            }
            val ssid = fields['S']?.takeIf { it.isNotEmpty() } ?: return null
            return Content.Wifi(ssid, fields['P'])
        }
    }
}
