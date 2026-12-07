package com.orbit.browser.browser

/**
 * Bir sayfanın ağ isteklerinin ana bilgisayar bazında özeti ("Ağ istekleri"
 * paneli için).
 *
 * `shouldInterceptRequest` arka plan iş parçacıklarından saniyede yüzlerce
 * kez çağrılır; bu yüzden istek başına satır tutulmaz, yalnızca ana bilgisayar
 * başına sayaç tutulur. Ana bilgisayar sayısı [MAX_HOSTS] ile sınırlıdır,
 * fazlası "diğer" kovasına yazılır — bellek sayfa ne kadar ağır olursa olsun
 * birkaç yüz küçük nesneyi geçmez.
 */
class RequestLog {

    class Host(val name: String) {
        var allowed = 0
        var blocked = 0
        var firstMs = 0L

        /** İlk engellenen adres; panelde "ne engellendi" göstermek için. */
        var sampleBlocked: String? = null

        /** Tür başına sayaç ("script", "image" ...); tembel kurulur. */
        private var types: HashMap<String, Int>? = null

        fun countType(type: String) {
            val m = types ?: HashMap<String, Int>(4).also { types = it }
            m[type] = (m[type] ?: 0) + 1
        }

        fun typeSummary(): String {
            val m = types ?: return ""
            return m.entries.sortedByDescending { it.value }
                .joinToString(", ") { "${it.key} ${it.value}" }
        }

        val total: Int get() = allowed + blocked
    }

    private val hosts = LinkedHashMap<String, Host>()
    private var startMs = System.currentTimeMillis()

    @Synchronized
    fun clear() {
        hosts.clear()
        startMs = System.currentTimeMillis()
    }

    @Synchronized
    fun record(host: String?, url: String, type: String, blocked: Boolean) {
        val key = host?.takeIf { it.isNotEmpty() } ?: "?"
        var h = hosts[key]
        if (h == null) {
            val name = if (hosts.size < MAX_HOSTS) key else OTHER
            h = hosts[name] ?: Host(name).also {
                it.firstMs = System.currentTimeMillis() - startMs
                hosts[name] = it
            }
        }
        if (blocked) {
            h.blocked++
            if (h.sampleBlocked == null) h.sampleBlocked = url.take(MAX_SAMPLE)
        } else {
            h.allowed++
        }
        h.countType(type)
    }

    /** Kopya döner; panel arka planda dolmaya devam eden kayıtla yarışmaz. */
    @Synchronized
    fun snapshot(): Snapshot {
        var allowed = 0
        var blocked = 0
        val rows = ArrayList<Row>(hosts.size)
        for (h in hosts.values) {
            allowed += h.allowed
            blocked += h.blocked
            rows.add(Row(h.name, h.allowed, h.blocked, h.firstMs, h.sampleBlocked, h.typeSummary()))
        }
        return Snapshot(allowed, blocked, rows)
    }

    class Row(
        val host: String,
        val allowed: Int,
        val blocked: Int,
        val firstMs: Long,
        val sampleBlocked: String?,
        val types: String
    )

    class Snapshot(val allowed: Int, val blocked: Int, val rows: List<Row>)

    private companion object {
        const val MAX_HOSTS = 300
        const val MAX_SAMPLE = 120
        const val OTHER = "…"
    }
}
