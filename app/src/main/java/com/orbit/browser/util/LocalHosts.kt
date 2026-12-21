package com.orbit.browser.util

/**
 * Yerel ağ adresleri: modem/yönlendirici arayüzü, NAS, yazıcı ve
 * `localhost`. Bu cihazlar çoğunlukla yalnızca http sunar ya da kendi
 * imzaladığı sertifikayı kullanır. Android'e bağımlı değildir ve hiçbir
 * zaman DNS sorgusu yapmaz; yalnızca yazılı ada bakar.
 */
object LocalHosts {

    /** Adresin ana bilgisayarı (IPv6 köşeli parantezsiz) ve portu; yazılmadıysa -1. */
    class HostPort(val host: String, val port: Int)

    private val SUFFIXES = arrayOf(".localhost", ".local", ".lan", ".home", ".internal", ".home.arpa")
    private val NAME = Regex("""[a-z0-9_-]+(\.[a-z0-9_-]+)*""")

    /**
     * Şemalı ya da şemasız adresin yetki kısmını ayırır. `Uri.getHost`
     * eski Android'de IPv6 adreslerini yanlış böldüğü için kullanılmıyor.
     * Biçim bozuksa null.
     */
    fun parse(url: String): HostPort? {
        val authority = authority(url).substringAfterLast('@')
        val host: String
        val rest: String
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close < 0) return null
            host = authority.substring(1, close)
            rest = authority.substring(close + 1)
        } else {
            host = authority.substringBefore(':')
            rest = authority.substring(host.length)
        }
        if (host.isEmpty()) return null
        val port = when {
            rest.isEmpty() || rest == ":" -> -1
            rest[0] != ':' || rest.length > 6 || !rest.drop(1).all { it in '0'..'9' } -> return null
            else -> rest.substring(1).toInt().also { if (it > 65535) return null }
        }
        return HostPort(host.lowercase(java.util.Locale.ROOT), port)
    }

    private val SCHEME = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://""")

    private fun authority(url: String): String {
        val from = SCHEME.find(url)?.value?.length ?: 0
        val end = url.indexOfAny(charArrayOf('/', '\\', '?', '#'), from)
        return url.substring(from, if (end < 0) url.length else end)
    }

    /** Özel/yerel IP, yerel ad uzantısı ya da noktasız ad. */
    fun isLocal(host: String): Boolean {
        val h = host.lowercase(java.util.Locale.ROOT).removeSurrounding("[", "]").removeSuffix(".")
        if (h.contains(':')) return isLocalIpv6(h)
        if (!NAME.matches(h)) return false
        ipv4(h)?.let { return isLocalIpv4(it) }
        // Tamamı sayı (`134744072`, `0x8080808`) aslında bir IP yazımıdır.
        if (!h.contains('.')) return h[0] !in '0'..'9' || h.any { it !in '0'..'9' } && !h.startsWith("0x")
        return SUFFIXES.any { h.endsWith(it) }
    }

    /**
     * Adres çubuğuna şemasız yazılan metin yerel bir adres mi. Noktasız tek
     * kelime aramadır; `localhost`, port (`router:8080`) ya da sondaki eğik
     * çizgi (`router/`) adres olduğunu gösterir. `km/h` ve `ve/veya` gibi
     * metinler aramada kalır.
     */
    fun looksLikeAddress(text: String): Boolean {
        if (text.any { it.isWhitespace() } || SCHEME.containsMatchIn(text) || '@' in authority(text)) return false
        val hp = parse(text) ?: return false
        if (!isLocal(hp.host)) return false
        if (hp.host.contains('.') || hp.host.contains(':') || hp.host == "localhost") return true
        return hp.port >= 0 || text.endsWith("/")
    }

    /**
     * Şemasız adres için varsayılan şema. Yerel cihazlar çoğunlukla yalnızca
     * http dinler; 443, 8443, 9443 gibi portlar ise https'e ayrılmıştır.
     */
    fun defaultScheme(text: String): String {
        val hp = parse(text) ?: return "https://"
        return if (isLocal(hp.host) && hp.port % 1000 != 443) "http://" else "https://"
    }

    /** Başında sıfır olan parça sekizlik sayılır (`010.0.0.1` = 8.0.0.1), kabul edilmez. */
    private fun ipv4(h: String): IntArray? {
        val parts = h.split('.')
        if (parts.size != 4) return null
        return IntArray(4) { i ->
            val p = parts[i]
            if (p.isEmpty() || p.length > 3 || p.any { it !in '0'..'9' } || p.length > 1 && p[0] == '0') return null
            p.toInt().also { if (it > 255) return null }
        }
    }

    private fun isLocalIpv4(a: IntArray): Boolean =
        a[0] == 10 || a[0] == 127 ||
            a[0] == 172 && a[1] in 16..31 ||
            a[0] == 192 && a[1] == 168 ||
            a[0] == 169 && a[1] == 254

    private fun isLocalIpv6(host: String): Boolean {
        val h = host.substringBefore('%')
        if (h.any { it !in '0'..'9' && it !in 'a'..'f' && it != ':' && it != '.' }) return false
        // IPv4 eşlemeli: `::ffff:192.168.1.1`, Chromium'da `::ffff:c0a8:101`.
        if (h.startsWith("::ffff:")) {
            val tail = h.substring(7)
            ipv4(tail)?.let { return isLocalIpv4(it) }
            val groups = tail.split(':')
            if (groups.size != 2) return false
            val hi = groups[0].toIntOrNull(16) ?: return false
            val lo = groups[1].toIntOrNull(16) ?: return false
            return isLocalIpv4(intArrayOf(hi shr 8, hi and 255, lo shr 8, lo and 255))
        }
        val groups = h.split(':')
        if (groups.last().trimStart('0') == "1" && groups.dropLast(1).all { it.trimStart('0').isEmpty() }) return true
        val first = groups[0].toIntOrNull(16) ?: return false
        return first in 0xfc00..0xfdff || first in 0xfe80..0xfebf
    }
}
