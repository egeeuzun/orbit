package com.orbit.browser.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.orbit.browser.R

/** Sayfadaki http dışı bağlantılar (`tel:`, `mailto:`, `intent:`): sekme ve web uygulaması ortak. */
object ExternalLinks {

    private val ALLOWED = setOf(
        "tel", "mailto", "sms", "mms", "geo", "market",
        "whatsapp", "tg", "t.me", "viber", "vk", "vksms", "ok",
        "skype", "zoommtg", "maps"
    )

    /** Bağlantı her durumda tüketilir: WebView bu şemaları açamaz. */
    fun open(context: Context, uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (uri.scheme?.lowercase() !in ALLOWED || !start(context, intent)) noApp(context)
    }

    /** Güvenli hâle getirilmiş `intent:` isteği ve sitenin verdiği yedek adres. */
    class Parsed(val intent: Intent, val fallback: String?)

    fun parse(uri: Uri): Parsed? {
        val intent = try {
            Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
        } catch (_: java.net.URISyntaxException) {
            return null
        }
        // Sayfa yalnızca tarayıcıdan açılmaya izin veren etkinlikleri
        // başlatabilsin; belirli bir bileşeni hedefleyemesin, izin veremesin.
        val fallback = intent.getStringExtra("browser_fallback_url")
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        intent.clipData = null
        intent.removeExtra("browser_fallback_url")
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        return Parsed(intent, fallback)
    }

    fun start(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    fun noApp(context: Context) =
        Toast.makeText(context, R.string.no_app_for_link, Toast.LENGTH_SHORT).show()
}
