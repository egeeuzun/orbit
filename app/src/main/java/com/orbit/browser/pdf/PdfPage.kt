package com.orbit.browser.pdf

import android.net.Uri
import com.orbit.browser.util.UrlUtils
import org.json.JSONObject

/** Bir sekmede açık PDF. Sekmenin web sayfası altında durur; "geri" ona döner. */
class PdfPage(
    /** İndirilen dosya. */
    val uri: Uri,
    val name: String,
    /** İndirildiği adres (adres çubuğu için); web adresi değilse boş. */
    val url: String,
    /** Sekme yalnızca bu PDF için var: "geri" sekmeyi kapatır. */
    val ownsTab: Boolean = false,
    /** Kaldığı yer (bkz. [PdfView.position]). */
    var position: Float = 0f
) {
    fun toJson(): JSONObject = JSONObject()
        .put("uri", uri.toString()).put("name", name).put("url", url)
        .put("owns", ownsTab).put("pos", position.toDouble())

    companion object {
        const val MIME = "application/pdf"

        /** `blob:` ve `data:` adresleri kullanıcıya gösterilmez. */
        fun webUrl(url: String): String = if (UrlUtils.isHttp(url)) url else ""

        fun fromJson(o: JSONObject): PdfPage? {
            val uri = o.optString("uri").ifEmpty { return null }
            return PdfPage(
                Uri.parse(uri), o.optString("name"), o.optString("url"),
                o.optBoolean("owns"), o.optDouble("pos", 0.0).toFloat()
            )
        }
    }
}
