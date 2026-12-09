package com.orbit.browser.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader

/**
 * Chrome ve Firefox'tan yer imi ve geçmiş aktarımı.
 *
 * Android'de başka bir tarayıcının verisi okunamaz (uygulama sanal alanı);
 * kullanıcı masaüstü tarayıcının dışa aktardığı dosyayı seçer. Biçim
 * içerikten anlaşılır, dosya adına bakılmaz:
 *  - HTML (Netscape yer imi dosyası): Chrome ve Firefox'un "yer imlerini dışa aktar"ı;
 *  - JSON: Chrome profilindeki `Bookmarks`, Google Takeout `History.json`,
 *    Firefox yer imi yedeği (`.json`);
 *  - SQLite: Firefox `places.sqlite` (yer imi + geçmiş), Chrome `History`.
 *
 * Yalnızca http(s) adresleri alınır. Geçmiş en yeni [MAX_HISTORY] girdiyle
 * sınırlı (1 GB'lık cihazda veritabanı ve öneri sorguları şişmesin).
 */
object BrowserImport {

    data class Item(val url: String, val title: String, val time: Long, val visits: Int = 1)

    class Parsed {
        val bookmarks = ArrayList<Item>()
        val history = ArrayList<Item>()
    }

    /** [bookmarks]: eklenen yeni yer imi; [found]: dosyada bulunan toplam kayıt. */
    data class Result(val bookmarks: Int, val history: Int, val found: Int, val historySkipped: Boolean)

    class UnsupportedFile : Exception()

    private const val MAX_HISTORY = 20_000
    private const val MAX_TEXT_BYTES = 40L * 1024 * 1024
    /** 1601-01-01 ile 1970-01-01 arası (Chrome/WebKit zamanı), ms. */
    private const val WEBKIT_EPOCH_OFFSET_MS = 11_644_473_600_000L

    /** Arka plan iş parçacığında çağrılmalı. */
    fun import(context: Context, uri: Uri, saveHistory: Boolean): Result {
        val parsed = parse(context, uri)
        val history = if (saveHistory) {
            parsed.history.sortedByDescending { it.time }.take(MAX_HISTORY)
        } else emptyList()
        val db = BrowserDb.get(context)
        val b = db.importBookmarks(parsed.bookmarks)
        val h = db.importHistory(history)
        return Result(b, h, parsed.bookmarks.size + parsed.history.size, historySkipped = !saveHistory && parsed.history.isNotEmpty())
    }

    fun parse(context: Context, uri: Uri): Parsed {
        val resolver = context.contentResolver
        val head = ByteArray(16)
        val n = resolver.openInputStream(uri)?.use { readFully(it, head) } ?: throw UnsupportedFile()
        if (n >= 16 && String(head, Charsets.ISO_8859_1).startsWith("SQLite format 3")) {
            return parseSqlite(context, uri)
        }
        // UTF-8 BOM'u ve boşlukları atla.
        val first = (0 until n).map { head[it].toInt() and 0xFF }
            .firstOrNull { it != 0xEF && it != 0xBB && it != 0xBF && !it.toChar().isWhitespace() }
            ?.toChar()
        return when (first) {
            '{', '[' -> resolver.openInputStream(uri)!!.use { parseJson(it) }
            '<' -> parseHtml(readText(resolver.openInputStream(uri)!!))
            else -> throw UnsupportedFile()
        }
    }

    // ---------------------------------------------------------------- HTML

    private val ANCHOR = Regex("<A\\s([^>]*)>(.*?)</A>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HREF = Regex("HREF\\s*=\\s*\"([^\"]*)\"", RegexOption.IGNORE_CASE)
    private val ADD_DATE = Regex("ADD_DATE\\s*=\\s*\"(\\d+)\"", RegexOption.IGNORE_CASE)
    private val TAG = Regex("<[^>]*>")

    fun parseHtml(html: String): Parsed {
        if (!html.contains("NETSCAPE-Bookmark-file", ignoreCase = true) &&
            !html.contains("<DT>", ignoreCase = true)
        ) throw UnsupportedFile()
        val out = Parsed()
        for (m in ANCHOR.findAll(html)) {
            val attrs = m.groupValues[1]
            val url = unescape(HREF.find(attrs)?.groupValues?.get(1) ?: continue).trim()
            if (!isWeb(url)) continue
            val secs = ADD_DATE.find(attrs)?.groupValues?.get(1)?.toLongOrNull()
            val title = unescape(m.groupValues[2].replace(TAG, "")).trim()
            out.bookmarks.add(Item(url, title, sane(secs?.times(1000))))
        }
        return out
    }

    private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#\\d+|amp|lt|gt|quot|apos|nbsp);")

    private fun unescape(s: String): String = if ('&' !in s) s else ENTITY.replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
            else -> {
                val code = if (e.startsWith("#x")) e.substring(2).toIntOrNull(16) else e.substring(1).toIntOrNull()
                if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
            }
        }
    }

    // ---------------------------------------------------------------- JSON

    /**
     * Akışlı okuma (Takeout geçmişi onlarca MB olabilir; ağaç belleğe alınmaz).
     * URL taşıyan her nesne bir kayıttır:
     *  - Chrome `Bookmarks`: `url`, `name`, `date_added` (WebKit µs, metin);
     *  - Takeout: "Browser History" dizisinde `url`, `title`, `time_usec` (Unix µs);
     *  - Firefox yedeği: `uri`, `title`, `dateAdded` (Unix µs).
     */
    fun parseJson(input: InputStream): Parsed {
        val out = Parsed()
        JsonReader(InputStreamReader(BufferedInputStream(input), Charsets.UTF_8)).use { r ->
            r.isLenient = true
            when (r.peek()) {
                JsonToken.BEGIN_OBJECT -> readObject(r, out, history = false)
                JsonToken.BEGIN_ARRAY -> readArray(r, out, history = false)
                else -> throw UnsupportedFile()
            }
        }
        return out
    }

    private fun readArray(r: JsonReader, out: Parsed, history: Boolean) {
        r.beginArray()
        while (r.hasNext()) readValue(r, out, history)
        r.endArray()
    }

    private fun readValue(r: JsonReader, out: Parsed, history: Boolean) {
        when (r.peek()) {
            JsonToken.BEGIN_OBJECT -> readObject(r, out, history)
            JsonToken.BEGIN_ARRAY -> readArray(r, out, history)
            else -> r.skipValue()
        }
    }

    private fun readObject(r: JsonReader, out: Parsed, history: Boolean) {
        var url: String? = null
        var title = ""
        var webkitMicros: Long? = null
        var unixMicros: Long? = null
        r.beginObject()
        while (r.hasNext()) {
            val name = r.nextName()
            val token = r.peek()
            if (token == JsonToken.BEGIN_OBJECT || token == JsonToken.BEGIN_ARRAY) {
                readValue(r, out, history || name == "Browser History")
                continue
            }
            if (token != JsonToken.STRING && token != JsonToken.NUMBER) {
                r.skipValue()
                continue
            }
            val v = r.nextString()
            when (name) {
                "url", "uri" -> url = v
                "name", "title" -> if (title.isEmpty()) title = v
                "date_added", "last_visit_time" -> webkitMicros = v.toLongOrNull()
                "time_usec", "dateAdded" -> unixMicros = v.toLongOrNull()
                "lastModified" -> if (unixMicros == null) unixMicros = v.toLongOrNull()
            }
        }
        r.endObject()
        val u = url?.trim() ?: return
        if (!isWeb(u)) return
        val time = when {
            unixMicros != null -> unixMicros!! / 1000
            webkitMicros != null -> webkitMicros!! / 1000 - WEBKIT_EPOCH_OFFSET_MS
            else -> null
        }
        val item = Item(u, title.trim(), sane(time))
        if (history) out.history.add(item) else out.bookmarks.add(item)
    }

    // -------------------------------------------------------------- SQLite

    private fun parseSqlite(context: Context, uri: Uri): Parsed {
        // SQLite dosyası yerinde açılamaz (içerik URI'si); önbelleğe kopyalanır.
        val copy = File(context.cacheDir, "import-${System.nanoTime()}.sqlite")
        try {
            context.contentResolver.openInputStream(uri)!!.use { input ->
                copy.outputStream().use { input.copyTo(it, 64 * 1024) }
            }
            val db = SQLiteDatabase.openDatabase(
                copy.path, null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            db.use { return readSqlite(it) }
        } finally {
            for (suffix in arrayOf("", "-journal", "-wal", "-shm")) File(copy.path + suffix).delete()
        }
    }

    private fun readSqlite(db: SQLiteDatabase): Parsed {
        val tables = HashSet<String>()
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
            while (c.moveToNext()) tables.add(c.getString(0))
        }
        val out = Parsed()
        when {
            "moz_places" in tables -> {
                // Firefox: zamanlar Unix µs.
                query(db, out.history,
                    "SELECT url, title, visit_count, last_visit_date FROM moz_places " +
                        "WHERE last_visit_date IS NOT NULL AND hidden = 0 " +
                        "ORDER BY last_visit_date DESC LIMIT $MAX_HISTORY",
                    "SELECT url, title, visit_count, last_visit_date FROM moz_places " +
                        "WHERE last_visit_date IS NOT NULL ORDER BY last_visit_date DESC LIMIT $MAX_HISTORY"
                ) { it / 1000 }
                if ("moz_bookmarks" in tables) {
                    query(db, out.bookmarks,
                        "SELECT p.url, COALESCE(b.title, p.title), 1, b.dateAdded FROM moz_bookmarks b " +
                            "JOIN moz_places p ON p.id = b.fk WHERE b.type = 1"
                    ) { it / 1000 }
                }
            }
            "urls" in tables -> {
                // Chrome History: zamanlar 1601'den beri µs.
                query(db, out.history,
                    "SELECT url, title, visit_count, last_visit_time FROM urls WHERE hidden = 0 " +
                        "ORDER BY last_visit_time DESC LIMIT $MAX_HISTORY",
                    "SELECT url, title, visit_count, last_visit_time FROM urls " +
                        "ORDER BY last_visit_time DESC LIMIT $MAX_HISTORY"
                ) { it / 1000 - WEBKIT_EPOCH_OFFSET_MS }
            }
            else -> throw UnsupportedFile()
        }
        return out
    }

    /** İlk sorgu sütun eksikliğinden (eski sürüm) düşerse ikincisi denenir. */
    private fun query(
        db: SQLiteDatabase, into: MutableList<Item>, vararg sql: String, toMillis: (Long) -> Long
    ) {
        for (q in sql) {
            try {
                db.rawQuery(q, null).use { c ->
                    while (c.moveToNext()) {
                        val url = c.getString(0)?.trim() ?: continue
                        if (!isWeb(url)) continue
                        val raw = if (c.isNull(3)) null else c.getLong(3)
                        into.add(Item(url, c.getString(1).orEmpty().trim(), sane(raw?.let(toMillis)),
                            c.getInt(2).coerceAtLeast(1)))
                    }
                }
                return
            } catch (e: android.database.sqlite.SQLiteException) {
                into.clear()
            }
        }
    }

    // ---------------------------------------------------------------- yardımcılar

    private fun isWeb(url: String) =
        url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)

    /** Anlamsız zamanlar (0, gelecek, birim karışıklığı) yerine şimdi. */
    private fun sane(ms: Long?): Long {
        val now = System.currentTimeMillis()
        return if (ms == null || ms < 631_152_000_000L /* 1990 */ || ms > now + 86_400_000L) now else ms
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val r = input.read(buf, off, buf.size - off)
            if (r < 0) break
            off += r
        }
        return off
    }

    private fun readText(input: InputStream): String = input.use {
        val bytes = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val r = it.read(buf)
            if (r < 0) break
            total += r
            if (total > MAX_TEXT_BYTES) throw UnsupportedFile()
            bytes.write(buf, 0, r)
        }
        bytes.toString("UTF-8")
    }
}
