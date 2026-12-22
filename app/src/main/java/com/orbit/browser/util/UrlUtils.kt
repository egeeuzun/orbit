package com.orbit.browser.util

import android.net.Uri
import android.util.Patterns
import java.util.Locale

object UrlUtils {

    /**
     * Adres çubuğuna yazılanı ya URL'ye ya da arama sorgusuna çevirir.
     * Jelly'deki davranışın aynısı: boşluk içeriyorsa veya geçerli bir alan
     * adına benzemiyorsa arama motoruna gider.
     */
    fun normalizeOrSearch(input: String, searchTemplate: String): String {
        val text = input.trim()
        if (text.isEmpty()) return ""

        if (text.startsWith("about:") || text.startsWith("javascript:") ||
            text.startsWith("data:") || text.startsWith("file:") ||
            text.startsWith("content:")
        ) return text

        val hasScheme = text.startsWith("http://", true) ||
            text.startsWith("https://", true) ||
            text.startsWith("ftp://", true)

        if (hasScheme) return text

        // Modem arayüzü gibi yerel cihazlar çoğunlukla yalnızca http sunar.
        if (LocalHosts.looksLikeAddress(text)) return LocalHosts.defaultScheme(text) + text

        val looksLikeHost = !text.contains(' ') &&
            (Patterns.WEB_URL.matcher(text).matches() || text.matches(IP_PORT))

        if (looksLikeHost) return "https://$text"

        return searchTemplate.replace("%s", Uri.encode(text))
    }

    private val WEB_LINK = Regex("""https?://[^\s<>"“”«»]+""", RegexOption.IGNORE_CASE)

    /** Paylaşılan metindeki ilk bağlantı ("Başlık https://…"); yoksa null. */
    fun linkIn(text: String): String? {
        var url = WEB_LINK.find(text)?.value ?: return null
        // Cümlenin noktalaması adrese dahil değildir; "…/Orbit_(film)" gibi
        // adresin kendi parantezi ise kalır.
        while (true) {
            val last = url.last()
            val trailing = last in ".,;:!?'’…" || last == ')' && url.count { it == ')' } > url.count { it == '(' } ||
                last == ']' && url.count { it == ']' } > url.count { it == '[' }
            if (!trailing) break
            url = url.dropLast(1)
        }
        return url.takeIf { host(it).isNotEmpty() }
    }

    private val IP_PORT = Regex("""^\d{1,3}(\.\d{1,3}){3}(:\d+)?(/.*)?$""")

    /**
     * Kayıtlı alan adının yaklaşık hâli (eTLD+1): `m.hurriyet.com.tr` →
     * `hurriyet.com.tr`, `cdn.example.co.uk` → `example.co.uk`. Tam Public
     * Suffix List değil; iki harfli ülke uzantılarında yaygın ikinci düzey
     * adlar (com, co, org, gov...) tanınır. Birinci/üçüncü taraf ayrımı için
     * yeterli; IP adresleri olduğu gibi döner.
     */
    fun site(host: String): String {
        if (host.isEmpty() || host[0].isDigit() && host.last().isDigit() || host.contains(':')) return host
        val last = host.lastIndexOf('.')
        if (last <= 0) return host
        val second = host.lastIndexOf('.', last - 1)
        if (second < 0) return host
        val tldLen = host.length - last - 1
        val sld = host.substring(second + 1, last)
        if (tldLen == 2 && sld in SECOND_LEVEL) {
            val third = host.lastIndexOf('.', second - 1)
            return if (third < 0) host else host.substring(third + 1)
        }
        return host.substring(second + 1)
    }

    private val SECOND_LEVEL = hashSetOf(
        "com", "co", "org", "net", "gov", "edu", "ac", "gen", "bel", "k12", "av", "web",
        "ne", "or", "go", "mil", "nom", "biz", "info", "ltd", "plc", "sch", "nhs", "police", "tv", "pol"
    )

    /** İki ana bilgisayar aynı siteye mi ait (birinci taraf). */
    fun sameSite(a: String, b: String): Boolean =
        a == b || a.isNotEmpty() && b.isNotEmpty() && site(a) == site(b)

    fun host(url: String?): String {
        if (url.isNullOrEmpty()) return ""
        return try {
            Uri.parse(url).host?.lowercase(Locale.ROOT).orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    /** Adres çubuğunda gösterilecek sade biçim: şema ve `www.` atılır. */
    fun forDisplay(url: String?): String {
        if (url.isNullOrEmpty()) return ""
        var s = url
        for (p in arrayOf("https://", "http://")) if (s!!.startsWith(p)) { s = s.substring(p.length); break }
        if (s!!.startsWith("www.")) s = s.substring(4)
        return s.removeSuffix("/")
    }

    fun isHttp(url: String?): Boolean =
        url != null && (url.startsWith("http://") || url.startsWith("https://"))

    /** Kullanıcıya gösterilecek sekme başlığı. */
    fun titleOrHost(title: String?, url: String?): String =
        if (!title.isNullOrBlank()) title else forDisplay(url).ifEmpty { "Yeni sekme" }
}
