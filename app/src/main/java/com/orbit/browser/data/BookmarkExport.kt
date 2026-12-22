package com.orbit.browser.data

import android.content.Context
import android.net.Uri
import java.io.IOException
import java.io.OutputStream

/**
 * Yer imlerini Netscape yer imi dosyası olarak yazar: Chrome ve Firefox'un da
 * okuduğu biçim; [BrowserImport.parseHtml] ile geri alınır. Yer imleri Android
 * yedeğine girmediği için başka telefona taşımanın yolu bu.
 */
object BookmarkExport {

    /** Yazılan yer imi sayısını döndürür. Arka plan iş parçacığında çağrılmalı. */
    fun export(context: Context, uri: Uri): Int =
        open(context, uri).bufferedWriter(Charsets.UTF_8).use { out ->
            write(out) { BrowserDb.get(context).forEachBookmark(it) }
        }

    /** "wt" var olan dosyayı kısaltır; bazı sağlayıcılar bu kipi tanımaz. */
    private fun open(context: Context, uri: Uri): OutputStream {
        val resolver = context.contentResolver
        return runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: resolver.openOutputStream(uri, "w")
            ?: throw IOException("openOutputStream")
    }

    fun write(out: Appendable, source: ((String, String, Long) -> Unit) -> Unit): Int {
        out.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
        out.append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
        out.append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n")
        var count = 0
        source { url, title, created ->
            out.append("    <DT><A HREF=\"").append(escape(url))
                .append("\" ADD_DATE=\"").append((created / 1000).toString())
                .append("\">").append(escape(title)).append("</A>\n")
            count++
        }
        out.append("</DL><p>\n")
        return count
    }

    /** `>` ve `"` de kaçırılır: içe aktarıcı öznitelikleri bu karakterlere kadar okur. */
    private fun escape(s: String): String = buildString(s.length) {
        for (c in s) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                '\n', '\r' -> append(' ')
                else -> append(c)
            }
        }
    }
}
