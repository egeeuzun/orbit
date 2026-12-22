package com.orbit.browser.download

/**
 * `data:` adresi çözücü. Adres zaten bellekte olduğundan ara kopya (alt
 * metin, ham bayt dizisi) üretilmez; sabit boyutlu tamponla akıtılır.
 * Android'e bağımlılığı yok.
 */
object DataUrl {

    /** [mime] boş olabilir; [offset] verinin başladığı konum. */
    class Header(val mime: String, val base64: Boolean, val offset: Int)

    fun header(url: String): Header? {
        if (!url.startsWith("data:", ignoreCase = true)) return null
        val comma = url.indexOf(',')
        // Başlık kısa olur; dev bir "başlık" kopyalanmasın.
        if (comma < 0 || comma > 1024) return null
        val parts = url.substring(5, comma).split(';').map { it.trim() }
        val mime = parts.first().takeIf { '/' in it }?.lowercase().orEmpty()
        return Header(mime, parts.size > 1 && parts.last().equals("base64", ignoreCase = true), comma + 1)
    }

    /** Veriyi parça parça [sink]'e verir. Bozuk base64 [IllegalArgumentException] atar. */
    fun decode(url: String, header: Header, sink: (ByteArray, Int) -> Unit) {
        val out = ByteArray(64 * 1024)
        var n = 0
        fun put(b: Int) {
            out[n++] = b.toByte()
            if (n == out.size) {
                sink(out, n)
                n = 0
            }
        }

        var i = header.offset
        var acc = 0
        var count = 0
        var padded = false
        while (i < url.length) {
            var c = url[i].code
            var escaped = false
            if (c == '%'.code && i + 2 < url.length) {
                val hi = Character.digit(url[i + 1], 16)
                val lo = Character.digit(url[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    c = hi * 16 + lo
                    escaped = true
                    i += 2
                }
            }
            i++
            if (header.base64) {
                if (c == ' '.code || c in 9..13) continue
                if (c == '='.code) {
                    padded = true
                    continue
                }
                val v = when (c) {
                    in 'A'.code..'Z'.code -> c - 'A'.code
                    in 'a'.code..'z'.code -> c - 'a'.code + 26
                    in '0'.code..'9'.code -> c - '0'.code + 52
                    '+'.code, '-'.code -> 62
                    '/'.code, '_'.code -> 63
                    else -> -1
                }
                require(v >= 0 && !padded) { "base64" }
                acc = (acc shl 6) or v
                if (++count == 4) {
                    put(acc shr 16)
                    put(acc shr 8)
                    put(acc)
                    acc = 0
                    count = 0
                }
            } else if (escaped || c < 0x80) {
                put(c)
            } else {
                // Kaçışlanmamış ASCII dışı karakter UTF-8 olarak yazılır.
                if (Character.isHighSurrogate(c.toChar()) && i < url.length && Character.isLowSurrogate(url[i])) {
                    c = Character.toCodePoint(c.toChar(), url[i++])
                }
                if (c < 0x800) {
                    put(0xC0 or (c shr 6))
                } else {
                    if (c < 0x10000) {
                        put(0xE0 or (c shr 12))
                    } else {
                        put(0xF0 or (c shr 18))
                        put(0x80 or ((c shr 12) and 0x3F))
                    }
                    put(0x80 or ((c shr 6) and 0x3F))
                }
                put(0x80 or (c and 0x3F))
            }
        }
        if (header.base64) {
            require(count != 1) { "base64" }
            if (count == 2) put(acc shr 4)
            if (count == 3) {
                put(acc shr 10)
                put(acc shr 2)
            }
        }
        if (n > 0) sink(out, n)
    }
}
