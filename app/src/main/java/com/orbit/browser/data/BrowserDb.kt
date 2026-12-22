package com.orbit.browser.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.orbit.browser.util.UrlUtils
import java.util.concurrent.Executors

/**
 * Geçmiş ve yer imleri. Room yerine düz SQLite: hem APK'yı küçük tutar hem
 * de açılışta ek sınıf yükleme maliyeti çıkarmaz.
 */
class BrowserDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, NAME, null, VERSION) {

    private val io = Executors.newSingleThreadExecutor { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "browser-db").apply { isDaemon = true }
    }

    /**
     * Çevrimiçi arama önerileri için ayrı iş parçacığı. Eskiden ağ isteği
     * veritabanı sırasına giriyordu: yavaş bağlantıda her tuş vuruşu 2,5 s'ye
     * kadar bekleyebilen bir isteği kuyruğa ekliyor, arkasındaki geçmiş
     * yazımları ve yerel öneriler de onu bekliyordu.
     */
    private val net = Executors.newSingleThreadExecutor { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "suggest-net").apply { isDaemon = true }
    }

    /** Sırada bekleyen eskimiş çevrimiçi sorgular ağa hiç çıkmadan düşer. */
    @Volatile
    private var latestOnlineQuery: String = ""

    private val main = Handler(Looper.getMainLooper())

    init {
        // WAL: her ziyaret kaydında günlük dosyası yaratıp silmek ve iki kez
        // fsync yapmak yerine tek ekleme; okuyucular yazarı beklemez. Yavaş
        // eMMC'li cihazlarda sayfa sonu geçmiş yazımı ucuzlar.
        setWriteAheadLoggingEnabled(true)
    }

    /** Sorguyu arka planda çalıştırır, sonucu ana iş parçacığında verir. */
    private fun <T> async(work: () -> T, then: (T) -> Unit) {
        io.execute {
            val result = try {
                work()
            } catch (t: Throwable) {
                return@execute
            }
            main.post { then(result) }
        }
    }

    /** Adres çubuğu önerileri — her tuş vuruşunda çağrıldığı için ana iş parçacığından uzak. */
    fun suggestAsync(query: String, then: (List<Entry>) -> Unit) =
        async({ suggest(query) }, then)

    /**
     * Adres çubuğu önerileri: yer imleri ve geçmiş + isteğe bağlı seçili arama
     * motoru önerileri.
     *
     * [then] iki kez çağrılabilir: önce yerel sonuçlar hemen, sonra (varsa)
     * çevrimiçi önerilerle birlikte. Böylece yerel öneriler ağı beklemez ve
     * ağ isteği veritabanı iş parçacığını tıkamaz.
     */
    fun suggestWithOnlineAsync(
        query: String,
        includeOnline: Boolean,
        engineUrl: String,
        then: (local: List<Match>, online: List<Entry>) -> Unit
    ) {
        latestOnlineQuery = if (includeOnline) query else ""
        async({ matches(query, limit = 5) }) { local ->
            then(local, emptyList())
            if (!includeOnline) return@async
            net.execute {
                // Kullanıcı yazmaya devam ettiyse bu sorgu için ağa çıkılmaz.
                if (latestOnlineQuery != query) return@execute
                val online = try {
                    SearchSuggestions.fetch(query, engineUrl)
                } catch (_: Throwable) {
                    emptyList()
                }
                if (online.isEmpty() || latestOnlineQuery != query) return@execute
                main.post { then(local, online) }
            }
        }
    }

    /** Önce yer imleri, sonra geçmiş; aynı adres bir kez. */
    private fun matches(query: String, limit: Int): List<Match> {
        val out = LinkedHashMap<String, Match>()
        val pattern = containsPattern(query)
        readableDatabase.rawQuery(
            "SELECT url, title FROM bookmarks WHERE $MATCH " +
                "ORDER BY created DESC LIMIT ?",
            arrayOf(pattern, pattern, limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val url = c.getString(0)
                out[url] = Match(Entry(url, c.getString(1).orEmpty()), bookmark = true)
            }
        }
        for (entry in suggest(query, limit)) {
            if (out.size >= limit) break
            if (entry.url !in out) out[entry.url] = Match(entry, bookmark = false)
        }
        return out.values.toList()
    }

    /**
     * Büyük/küçük harf ayırmayan "içinde geçer" kalıbı. SQLite'ın `LIKE`'ı
     * yalnız ASCII harfleri eşler ("şeker" ile "Şeker" bulunmazdı); `GLOB`'da
     * her harf iki hâliyle yazılır. i/ı/I/İ tek harf sayılır: adresler
     * İngilizce, başlıklar Türkçe kurallıdır. Sorgudaki jokerler düz metindir.
     */
    private fun containsPattern(query: String): String = buildString {
        append('*')
        for (c in query) when {
            c in "iıIİ" -> append("[iıIİ]")
            c == '*' || c == '?' || c == '[' -> append('[').append(c).append(']')
            c.lowercaseChar() != c.uppercaseChar() ->
                append('[').append(c.lowercaseChar()).append(c.uppercaseChar()).append(']')
            else -> append(c)
        }
        append('*')
    }

    /** Başlangıç ekranı kısayolları. */
    fun topSitesAsync(limit: Int, then: (List<Entry>) -> Unit) =
        async({ topSites(limit) }, then)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE history (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "url TEXT NOT NULL," +
                "title TEXT," +
                "visits INTEGER NOT NULL DEFAULT 1," +
                "last_visit INTEGER NOT NULL)"
        )
        db.execSQL("CREATE UNIQUE INDEX history_url ON history(url)")
        db.execSQL("CREATE INDEX history_time ON history(last_visit DESC)")
        db.execSQL(
            "CREATE TABLE bookmarks (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "url TEXT NOT NULL," +
                "title TEXT," +
                "created INTEGER NOT NULL)"
        )
        db.execSQL("CREATE UNIQUE INDEX bookmarks_url ON bookmarks(url)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Şimdilik tek sürüm var. [VERSION] artırılırsa adımlar buraya yazılır;
        // tablolar silinip yeniden kurulmaz (kullanıcının geçmişi ve yer imleri).
    }

    // -------------------------------------------------------------------- geçmiş

    fun recordVisit(url: String, title: String?) {
        if (url.isBlank()) return
        io.execute {
            val db = writableDatabase
            val now = System.currentTimeMillis()
            val updated = db.compileStatement(
                "UPDATE history SET visits = visits + 1, last_visit = ?, " +
                    "title = COALESCE(NULLIF(?, ''), title) WHERE url = ?"
            ).use { st ->
                st.bindLong(1, now)
                st.bindString(2, title.orEmpty())
                st.bindString(3, url)
                st.executeUpdateDelete()
            }
            if (updated == 0) {
                db.insertWithOnConflict(
                    "history", null,
                    ContentValues().apply {
                        put("url", url)
                        put("title", title.orEmpty())
                        put("last_visit", now)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE
                )
            }
        }
    }

    /** Adres çubuğu önerileri: sık ve yeni ziyaret edilenler önce. */
    fun suggest(query: String, limit: Int = 6): List<Entry> {
        if (query.isBlank()) return emptyList()
        val pattern = containsPattern(query)
        val out = ArrayList<Entry>(limit)
        readableDatabase.rawQuery(
            "SELECT url, title FROM history WHERE $MATCH " +
                "ORDER BY visits DESC, last_visit DESC LIMIT ?",
            arrayOf(pattern, pattern, limit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(Entry(c.getString(0), c.getString(1).orEmpty()))
        }
        return out
    }

    /** Arka planda okur; yazımlarla aynı sırada olduğu için bekleyen silmeleri de görür. */
    fun historyPageAsync(query: String, after: Entry?, limit: Int, then: (List<Entry>) -> Unit) =
        async({ historyPage(query, after, limit) }, then)

    /**
     * Geçmişin [after] girdisinden sonraki sayfası (yeniden eskiye). OFFSET
     * yerine son girdinin zamanı ve kimliği kullanılır: arada silme olunca
     * satır atlanmaz ve derin sayfalar da indeksten ucuza okunur. Eşit
     * zamanda `id ASC`, `history_time` indeksinin kendi sırasıdır.
     */
    private fun historyPage(query: String, after: Entry?, limit: Int): List<Entry> {
        val where = ArrayList<String>(2)
        val args = ArrayList<String>(6)
        if (query.isNotEmpty()) {
            where.add(MATCH)
            val pattern = containsPattern(query)
            args.add(pattern)
            args.add(pattern)
        }
        if (after != null) {
            where.add("last_visit <= ? AND (last_visit < ? OR id > ?)")
            args.add(after.time.toString())
            args.add(after.time.toString())
            args.add(after.id.toString())
        }
        args.add(limit.toString())
        val filter = if (where.isEmpty()) "" else "WHERE " + where.joinToString(" AND ") + " "
        val out = ArrayList<Entry>(limit)
        readableDatabase.rawQuery(
            "SELECT url, title, last_visit, id FROM history " + filter +
                "ORDER BY last_visit DESC, id ASC LIMIT ?",
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                out.add(Entry(c.getString(0), c.getString(1).orEmpty(), c.getLong(2), c.getLong(3)))
            }
        }
        return out
    }

    fun history(limit: Int = 300): List<Entry> {
        val out = ArrayList<Entry>()
        readableDatabase.rawQuery(
            "SELECT url, title FROM history ORDER BY last_visit DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(Entry(c.getString(0), c.getString(1).orEmpty()))
        }
        return out
    }

    /** Başlangıç ekranındaki kısayollar: en çok ziyaret edilen siteler. */
    fun topSites(limit: Int = 12): List<Entry> {
        val out = ArrayList<Entry>(limit)
        val seen = HashSet<String>(limit * 2)
        readableDatabase.rawQuery(
            "SELECT url, title FROM history ORDER BY visits DESC, last_visit DESC LIMIT ?",
            arrayOf((limit * 6).toString())
        ).use { c ->
            while (c.moveToNext() && out.size < limit) {
                val url = c.getString(0)
                // Aynı siteden tek girdi yeter; ızgara alan adı bazlıdır.
                val host = com.orbit.browser.util.UrlUtils.host(url)
                if (host.isEmpty() || !seen.add(host)) continue
                out.add(Entry(url, c.getString(1).orEmpty()))
            }
        }
        return out
    }

    fun removeHistory(url: String) {
        io.execute { writableDatabase.delete("history", "url = ?", arrayOf(url)) }
    }

    fun clearHistory() {
        io.execute { writableDatabase.delete("history", null, null) }
    }

    // ----------------------------------------------------------------- yer imleri

    fun isBookmarked(url: String): Boolean =
        readableDatabase.rawQuery(
            "SELECT 1 FROM bookmarks WHERE url = ? LIMIT 1", arrayOf(url)
        ).use { it.moveToFirst() }

    fun addBookmark(url: String, title: String?) {
        io.execute {
            writableDatabase.insertWithOnConflict(
                "bookmarks", null,
                ContentValues().apply {
                    put("url", url)
                    put("title", title.orEmpty())
                    put("created", System.currentTimeMillis())
                },
                SQLiteDatabase.CONFLICT_REPLACE
            )
            notifyBookmarksChanged()
        }
    }

    fun removeBookmark(url: String) {
        io.execute {
            writableDatabase.delete("bookmarks", "url = ?", arrayOf(url))
            notifyBookmarksChanged()
        }
    }

    /**
     * Yer imleri değişince, yazım bittikten **sonra** ana iş parçacığında
     * çağrılır; değişikliğin hangi ekrandan geldiği fark etmez (yıldız, liste,
     * içe aktarma). Yalnızca ana iş parçacığından eklenip çıkarılır.
     */
    private val bookmarkListeners = ArrayList<() -> Unit>()

    fun addBookmarksListener(listener: () -> Unit) {
        bookmarkListeners.add(listener)
    }

    fun removeBookmarksListener(listener: () -> Unit) {
        bookmarkListeners.remove(listener)
    }

    private fun notifyBookmarksChanged() {
        main.post { bookmarkListeners.toList().forEach { it() } }
    }

    /** Arka planda okur; yazımlarla aynı sırada olduğu için bekleyenleri de görür. */
    fun bookmarksAsync(limit: Int, then: (List<Entry>) -> Unit) =
        async({ bookmarks(limit) }, then)

    fun searchBookmarksAsync(query: String, then: (List<Entry>) -> Unit) =
        async({ searchBookmarks(query) }, then)

    private fun searchBookmarks(query: String): List<Entry> {
        if (query.isEmpty()) return bookmarks()
        val pattern = containsPattern(query)
        val out = ArrayList<Entry>()
        readableDatabase.rawQuery(
            "SELECT url, title FROM bookmarks WHERE $MATCH ORDER BY created DESC",
            arrayOf(pattern, pattern)
        ).use { c ->
            while (c.moveToNext()) out.add(Entry(c.getString(0), c.getString(1).orEmpty()))
        }
        return out
    }

    /**
     * Yer imini yerinde günceller; `created` değişmediği için sırası korunur.
     * Yeni adres başka bir yer imindeyse ona dokunulmaz ve [then] `false` alır.
     */
    fun updateBookmark(oldUrl: String, url: String, title: String, then: (Boolean) -> Unit) =
        async({
            val changed = writableDatabase.updateWithOnConflict(
                "bookmarks",
                ContentValues().apply {
                    put("url", url)
                    put("title", title)
                },
                "url = ?", arrayOf(oldUrl),
                SQLiteDatabase.CONFLICT_IGNORE
            ) > 0
            if (changed) notifyBookmarksChanged()
            changed
        }, then)

    /** En yeni önce; [limit] negatifse hepsi. */
    fun bookmarks(limit: Int = -1): List<Entry> {
        val out = ArrayList<Entry>()
        readableDatabase.rawQuery(
            "SELECT url, title FROM bookmarks ORDER BY created DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(Entry(c.getString(0), c.getString(1).orEmpty()))
        }
        return out
    }

    /** Dışa aktarım: liste belleğe alınmadan eskiden yeniye tek tek verilir. Arka plan iş parçacığında. */
    fun forEachBookmark(action: (url: String, title: String, created: Long) -> Unit) {
        readableDatabase.rawQuery(
            "SELECT url, title, created FROM bookmarks ORDER BY created", null
        ).use { c ->
            while (c.moveToNext()) action(c.getString(0), c.getString(1).orEmpty(), c.getLong(2))
        }
    }

    // ------------------------------------------------------------------- aktarım

    /**
     * Dışarıdan gelen yer imleri; var olanlar korunur (başlığı ezilmez).
     * Eklenen yeni yer imi sayısını döndürür. Arka plan iş parçacığında.
     */
    fun importBookmarks(items: List<BrowserImport.Item>): Int {
        if (items.isEmpty()) return 0
        var added = 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (it in items) {
                val id = db.insertWithOnConflict(
                    "bookmarks", null,
                    ContentValues().apply {
                        put("url", it.url)
                        put("title", it.title.ifEmpty { UrlUtils.host(it.url) })
                        put("created", it.time)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE
                )
                if (id != -1L) added++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (added > 0) notifyBookmarksChanged()
        return added
    }

    /**
     * Dışarıdan gelen geçmiş; aynı adres varsa ziyaret sayısı ve son ziyaret
     * büyük olanla birleşir. İşlenen girdi sayısını döndürür.
     */
    fun importHistory(items: List<BrowserImport.Item>): Int {
        if (items.isEmpty()) return 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            val update = db.compileStatement(
                "UPDATE history SET visits = MAX(visits, ?), last_visit = MAX(last_visit, ?), " +
                    "title = CASE WHEN title IS NULL OR title = '' THEN ? ELSE title END WHERE url = ?"
            )
            val insert = db.compileStatement(
                "INSERT OR IGNORE INTO history (url, title, visits, last_visit) VALUES (?, ?, ?, ?)"
            )
            for (it in items) {
                update.bindLong(1, it.visits.toLong())
                update.bindLong(2, it.time)
                update.bindString(3, it.title)
                update.bindString(4, it.url)
                if (update.executeUpdateDelete() == 0) {
                    insert.bindString(1, it.url)
                    insert.bindString(2, it.title)
                    insert.bindLong(3, it.visits.toLong())
                    insert.bindLong(4, it.time)
                    insert.executeInsert()
                }
            }
            update.close()
            insert.close()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return items.size
    }

    /** [time] ve [id] yalnız geçmiş sayfalarında dolar (tarih başlığı ve sayfalama). */
    data class Entry(val url: String, val title: String, val time: Long = 0, val id: Long = 0)

    /** Yerel öneri; simgesi kaynağına göre seçilir. */
    data class Match(val entry: Entry, val bookmark: Boolean)

    companion object {
        private const val NAME = "orbit.db"
        private const val VERSION = 1
        private const val MATCH = "(url GLOB ? OR title GLOB ?)"

        @Volatile
        private var instance: BrowserDb? = null

        fun get(context: Context): BrowserDb =
            instance ?: synchronized(this) {
                instance ?: BrowserDb(context).also { instance = it }
            }
    }
}
