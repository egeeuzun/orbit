package com.orbit.browser.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.orbit.browser.R
import com.orbit.browser.data.BrowserDb
import com.orbit.browser.data.SiteData
import com.orbit.browser.databinding.ActivityListBinding
import com.orbit.browser.databinding.ItemEntryBinding
import com.orbit.browser.util.UrlUtils
import kotlin.concurrent.thread

/**
 * Ayarlar → "Site verileri": hangi sitenin ne tuttuğu.
 *
 * WebView'de "çerezi olan bütün siteler" diye bir API yok. Liste iki
 * kaynaktan birleşir:
 *  - [WebStorage.getOrigins]: depolama kullanan kökenler ve kullandıkları
 *    bayt (IndexedDB, önbellek depoları vb. — kota yönetimindeki depolama);
 *  - geçmişteki ana bilgisayarlar: her biri için [SiteData.cookieCount].
 * Kökenler site (eTLD+1) altında toplanır. Boyutlar WebView'ın bildirdiği
 * (şişirilmiş) kullanımdan değil diskten okunur: [SiteStorageScan]. Geçmiş kapalıyken ya da silinmişken
 * yalnız depolaması olan siteler görünür. Gizli sekmelerin ayrı profili
 * listelenmez (oturum bitince zaten silinir).
 */
class SiteDataActivity : AppCompatActivity() {

    private lateinit var binding: ActivityListBinding
    private val adapter = Adapter()
    private val main = Handler(Looper.getMainLooper())
    private val cookies: CookieManager get() = CookieManager.getInstance()
    private val storage: WebStorage get() = WebStorage.getInstance()

    data class Site(
        val site: String,
        /** Çerezlerin okunacağı ana bilgisayar (geçmişte görülen ya da sitenin kendisi). */
        val host: String,
        val cookies: Int,
        /** Diskte gerçekten kaplanan (IndexedDB + önbellek), bkz. [SiteStorageScan]. */
        val indexedDb: Long,
        val cache: Long,
        /** WebView bu site için depolama bildiriyor (boyutu diskten okunamasa da). */
        val hasStorage: Boolean
    ) {
        val bytes: Long get() = indexedDb + cache
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBars.fitContent(this)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setTitle(R.string.pref_site_data)
        }
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        binding.emptyView.setText(R.string.site_data_loading)
        binding.emptyView.visibility = View.VISIBLE
        load()
    }

    private fun load() {
        storage.getOrigins { raw ->
            // Yalnızca hangi sitelerin depolaması olduğu alınır; boyut diskten.
            val storageSites = HashSet<String>()
            (raw as? Map<*, *>)?.values?.forEach { v ->
                val o = v as? WebStorage.Origin ?: return@forEach
                val host = UrlUtils.host(o.origin)
                if (host.isNotEmpty() && o.usage > 0) storageSites.add(UrlUtils.site(host))
            }
            val app = applicationContext
            thread(name = "site-data", isDaemon = true) {
                val disk = runCatching { com.orbit.browser.data.SiteStorageScan.scan(app) }.getOrDefault(emptyMap())
                val hostBySite = LinkedHashMap<String, String>()
                runCatching { BrowserDb.get(app).history(HISTORY_SCAN) }.getOrDefault(emptyList()).forEach { e ->
                    val h = UrlUtils.host(e.url)
                    if (h.isNotEmpty() && UrlUtils.isHttp(e.url)) { val k = UrlUtils.site(h); if (k !in hostBySite) hostBySite[k] = h }
                }
                for (s in storageSites) if (s !in hostBySite) hostBySite[s] = s
                for (s in disk.keys) if (s !in hostBySite) hostBySite[s] = s
                val out = ArrayList<Site>()
                for ((site, host) in hostBySite) {
                    val n = runCatching { SiteData.cookieCount(host, cookies) }.getOrDefault(0)
                    val u = disk[site]
                    val has = site in storageSites || (u?.total ?: 0L) > 0
                    if (n > 0 || has) out.add(Site(site, host, n, u?.indexedDb ?: 0L, u?.cache ?: 0L, has))
                }
                out.sortWith(compareByDescending<Site> { it.bytes }.thenByDescending { it.cookies }.thenBy { it.site })
                main.post { if (!isFinishing) show(out) }
            }
        }
    }

    private fun show(items: List<Site>) {
        adapter.submit(items)
        if (items.isEmpty()) {
            binding.emptyView.setText(R.string.site_data_empty)
            binding.emptyView.visibility = View.VISIBLE
            supportActionBar?.subtitle = null
        } else {
            binding.emptyView.visibility = View.GONE
            val total = items.sumOf { it.bytes }
            supportActionBar?.subtitle = resources.getQuantityString(
                R.plurals.site_data_summary, items.size, items.size, Formatter.formatShortFileSize(this, total)
            )
        }
    }

    private fun summary(s: Site): String {
        val parts = ArrayList<String>(2)
        if (s.cookies > 0) parts.add(resources.getQuantityString(R.plurals.site_data_cookie_count, s.cookies, s.cookies))
        if (s.bytes > 0) parts.add(getString(R.string.site_data_storage, Formatter.formatShortFileSize(this, s.bytes)))
        else if (s.hasStorage) parts.add(getString(R.string.site_data_storage_small))
        return parts.joinToString(" · ")
    }

    /** Ayrıntı penceresindeki döküm: çerez, IndexedDB, önbellek. */
    private fun details(s: Site): String {
        val lines = ArrayList<String>(3)
        if (s.cookies > 0) lines.add(resources.getQuantityString(R.plurals.site_data_cookie_count, s.cookies, s.cookies))
        if (s.indexedDb > 0) lines.add(getString(R.string.site_data_idb, Formatter.formatShortFileSize(this, s.indexedDb)))
        if (s.cache > 0) lines.add(getString(R.string.site_data_cache, Formatter.formatShortFileSize(this, s.cache)))
        if (s.bytes == 0L && s.hasStorage) lines.add(getString(R.string.site_data_storage_small))
        return lines.joinToString("\n")
    }

    private fun openSite(s: Site) {
        val options = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        if (s.cookies > 0) {
            options.add(getString(R.string.site_data_view_cookies))
            actions.add { CookieListSheet(this, s.host, cookies) { load() }.show() }
        }
        options.add(getString(R.string.site_data_clear_all_for_site))
        actions.add { confirmClear(s) }
        AlertDialog.Builder(this)
            .setCustomTitle(dialogHeader(s))
            .setItems(options.toTypedArray()) { _, which -> actions[which]() }
            .show()
    }

    /** Başlık + döküm; AlertDialog başlığı tek satıra kısaltıldığı için özel görünüm. */
    private fun dialogHeader(s: Site): View {
        val d = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((24 * d).toInt(), (20 * d).toInt(), (24 * d).toInt(), (4 * d).toInt())
        }
        val onSurface = com.google.android.material.color.MaterialColors.getColor(
            box, com.google.android.material.R.attr.colorOnSurface)
        val onVariant = com.google.android.material.color.MaterialColors.getColor(
            box, com.google.android.material.R.attr.colorOnSurfaceVariant)
        box.addView(android.widget.TextView(this).apply {
            text = s.site
            textSize = 20f
            setTextColor(onSurface)
        })
        box.addView(android.widget.TextView(this).apply {
            text = details(s)
            textSize = 14f
            setTextColor(onVariant)
            setPadding(0, (6 * d).toInt(), 0, 0)
            setLineSpacing(0f, 1.15f)
        })
        return box
    }

    private fun confirmClear(s: Site) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.site_data_clear_title, s.site))
            .setMessage(R.string.site_data_clear_message_list)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.site_data_clear) { _, _ ->
                SiteData.clear(s.host, cookies, storage) {
                    android.widget.Toast.makeText(
                        this, getString(R.string.site_data_cleared, s.site), android.widget.Toast.LENGTH_SHORT
                    ).show()
                    // Depolama silme işlemi arka planda biter; liste biraz sonra yenilenir.
                    main.postDelayed({ if (!isFinishing) load() }, 300)
                }
            }
            .show()
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        private var items: List<Site> = emptyList()

        fun submit(list: List<Site>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val s = items[position]
            holder.binding.entryTitle.text = s.site
            holder.binding.entryUrl.text = summary(s)
            holder.itemView.setOnClickListener { openSite(s) }
        }

        override fun getItemCount() = items.size
    }

    private class Holder(val binding: ItemEntryBinding) : RecyclerView.ViewHolder(binding.root)

    companion object {
        /** Geçmişte bakılacak en fazla girdi; her site bir kez sayılır. */
        private const val HISTORY_SCAN = 2000
    }
}
