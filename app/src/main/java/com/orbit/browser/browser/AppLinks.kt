package com.orbit.browser.browser

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import androidx.core.content.edit
import com.orbit.browser.util.UrlUtils

/**
 * Web bağlantısını açabilen yüklü uygulamalar (YouTube, Haritalar...) ve
 * kullanıcının site başına hatırlattığı seçim.
 */
class AppLinks(context: Context) {

    class App(val pkg: String, val label: String, val icon: Drawable?)

    /** Hatırlanan seçim: sitede kal ya da [pkg] uygulamasında aç. */
    class Choice(val pkg: String?) { val stay get() = pkg == null }

    private val app = context.applicationContext
    private val pm: PackageManager = app.packageManager
    private val sp = app.getSharedPreferences("orbit_app_links", Context.MODE_PRIVATE)

    // ------------------------------------------------------------ hatırlananlar

    val rememberedCount: Int get() = sp.all.size

    fun remembered(host: String): Choice? = when (val v = sp.getString(host, null)) {
        null -> null
        STAY -> Choice(null)
        else -> Choice(v)
    }

    fun remember(host: String, choice: Choice) {
        if (host.isNotEmpty()) sp.edit { putString(host, choice.pkg ?: STAY) }
    }

    fun forgetAll() = sp.edit { clear() }

    // ----------------------------------------------------------------- çözümleme

    /**
     * [uri] adresini açabilen, tarayıcı olmayan uygulamalar. Açık sayfayı da
     * ([from]) açabilen uygulama sayılmaz: kullanıcı o sitede zaten
     * tarayıcıda gezmeyi seçmiş demektir.
     */
    fun appsFor(uri: Uri, from: String?): List<App> {
        val found = query(webIntent(uri))
        if (found.isEmpty()) return emptyList()
        val skip = HashSet<String>()
        query(webIntent(Uri.fromParts("https", "", null)), ALL).mapTo(skip) { it.activityInfo.packageName }
        if (UrlUtils.isHttp(from)) {
            query(webIntent(Uri.parse(from))).mapTo(skip) { it.activityInfo.packageName }
        }
        return toApps(found.filter { it.activityInfo.packageName !in skip })
    }

    /** `intent:` bağlantısını açabilen uygulamalar. */
    fun appsFor(intent: Intent): List<App> = toApps(query(intent))

    private fun query(intent: Intent, flags: Int = 0): List<ResolveInfo> = try {
        pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY or flags).filter {
            it.activityInfo != null && it.activityInfo.exported && it.activityInfo.packageName != app.packageName
        }
    } catch (_: RuntimeException) {
        // Paket yöneticisi çok uzun adreslerde Binder sınırına takılabilir.
        emptyList()
    }

    private fun toApps(list: List<ResolveInfo>): List<App> =
        list.distinctBy { it.activityInfo.packageName }.take(MAX_APPS).map {
            val info = it.activityInfo.applicationInfo
            App(it.activityInfo.packageName, info.loadLabel(pm).toString(), runCatching { info.loadIcon(pm) }.getOrNull())
        }

    companion object {
        private const val STAY = "-"
        private const val MAX_APPS = 3
        private val ALL = if (Build.VERSION.SDK_INT >= 23) PackageManager.MATCH_ALL else 0

        fun webIntent(uri: Uri): Intent = Intent(Intent.ACTION_VIEW, uri)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun launch(context: Context, intent: Intent, pkg: String): Boolean = try {
            context.startActivity(Intent(intent).setPackage(pkg))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }

        /** Seçimin saklandığı ad: `www.` ve mobil önekler ayrı site sayılmaz. */
        fun siteKey(url: String?): String {
            val host = UrlUtils.host(url)
            for (p in PREFIXES) if (host.startsWith(p) && host.indexOf('.', p.length) > 0) return host.substring(p.length)
            return host
        }

        private val PREFIXES = arrayOf("www.", "m.", "mobile.")

        /** Aynı site içinde gezinme. Google aramasından Haritalar'a geçiş bunun dışındadır. */
        fun sameSite(from: String?, to: Uri): Boolean {
            if (siteKey(from) != siteKey(to.toString())) return false
            return !(isGoogleMaps(to) && !isGoogleMaps(Uri.parse(from)))
        }

        private fun isGoogleMaps(uri: Uri): Boolean =
            uri.path.orEmpty().startsWith("/maps") && siteKey(uri.toString()).startsWith("google.")
    }
}
