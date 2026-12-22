package com.orbit.browser.pdf

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.orbit.browser.util.UrlUtils
import org.json.JSONObject
import java.io.File

/**
 * Bir sekmede açık PDF. Sekmenin web sayfası altında durur; "geri" ona döner.
 *
 * İki türü var: İndirilenler'deki bir dosya ([download]) ve siteden yalnızca
 * görüntülemek için alınan PDF ([temporary]). İkincisi önbellekte durur, sekme
 * kapanınca silinir; kullanıcı isterse İndirilenler'e kaydeder.
 */
class PdfPage private constructor(
    private val download: Uri?,
    val name: String,
    /** Geldiği adres (adres çubuğu için); web adresi değilse boş. */
    val url: String,
    /** Sekme yalnızca bu PDF için var: "geri" sekmeyi kapatır. */
    val ownsTab: Boolean,
    /** Kaldığı yer (bkz. [PdfView.position]). */
    var position: Float
) {
    /** Siteden görüntülemek için alındı, kullanıcı indirmedi. */
    val temporary: Boolean get() = download == null

    /** [temporary] PDF'in önbellekteki kopyası; henüz inmediyse ya da silindiyse null. */
    var file: File? = null
        get() = field?.takeIf { it.exists() }

    /** İndirilenler'de duruyor: yeniden kaydetmek gerekmez. */
    var saved: Boolean = download != null

    /** Başka uygulamaya verildi: o okurken silinmesin, sonraki açılışta temizlenir. */
    var shared: Boolean = false

    /** Yeniden almak için gereken istek bilgisi; diske yazılmaz. */
    var request: PdfFetch.Request? = null

    /** Süren alma işi. */
    var fetch: PdfFetch? = null

    fun uri(context: Context): Uri? = download ?: file?.let {
        FileProvider.getUriForFile(context, context.packageName + ".downloads", it)
    }

    fun cancelFetch() {
        fetch?.cancel()
        fetch = null
    }

    /** Sekmeden çıktı: geçici kopya silinir. Sekme yeniden açılırsa PDF adresinden alınır. */
    fun discard() {
        cancelFetch()
        if (!shared) file?.parentFile?.deleteRecursively()
        file = null
    }

    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("url", url).put("owns", ownsTab).put("pos", position.toDouble()).apply {
            if (download != null) put("uri", download.toString())
            else put("file", file?.path.orEmpty()).put("saved", saved)
        }

    companion object {
        const val MIME = "application/pdf"

        fun downloaded(uri: Uri, name: String, url: String, ownsTab: Boolean) =
            PdfPage(uri, name, url, ownsTab, 0f)

        fun fromWeb(url: String, name: String, ownsTab: Boolean, request: PdfFetch.Request) =
            PdfPage(null, name, url, ownsTab, 0f).also { it.request = request }

        /** `blob:` ve `data:` adresleri kullanıcıya gösterilmez. */
        fun webUrl(url: String): String = if (UrlUtils.isHttp(url)) url else ""

        fun fromJson(o: JSONObject): PdfPage? {
            val uri = o.optString("uri")
            val url = o.optString("url")
            if (uri.isEmpty() && url.isEmpty()) return null
            return PdfPage(
                uri.ifEmpty { null }?.let(Uri::parse), o.optString("name"), url,
                o.optBoolean("owns"), o.optDouble("pos", 0.0).toFloat()
            ).apply {
                if (temporary) {
                    file = o.optString("file").ifEmpty { null }?.let(::File)
                    saved = o.optBoolean("saved")
                }
            }
        }
    }
}
