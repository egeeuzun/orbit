package com.orbit.browser.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.orbit.browser.R
import com.orbit.browser.data.BrowserDb
import com.orbit.browser.databinding.ActivityListBinding
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/**
 * Geçmiş ve yer imleri; seçilen adres çağıran ekrana sonuç olarak döner.
 * Uzun basış tek girdiyi siler (aktarılan yüzlerce yer iminden istenmeyenler
 * için; eskiden yer imi yalnızca sayfası açılıp yıldızla kaldırılabiliyordu)
 * ya da yer imini düzenler.
 *
 * Geçmiş sayfa sayfa okunur: aktarılan 20.000 girdi belleğe birden alınmaz.
 */
class ListActivity : AppCompatActivity() {

    private lateinit var binding: ActivityListBinding
    private lateinit var db: BrowserDb
    private lateinit var adapter: EntryAdapter
    private lateinit var layout: LinearLayoutManager
    private var mode: String = MODE_HISTORY

    /** Arama kutusundaki metin; [loadedQuery] ise ekrandaki listenin sorgusu. */
    private var query = ""
    private var loadedQuery = ""
    private var searchItem: MenuItem? = null
    /** Yeniden kurulumda açılacak arama; `null`: arama kapalıydı. */
    private var restoredQuery: String? = null

    /** Her yeni listede artar: geciken eski sonuç yenisinin üstüne yazamaz. */
    private var generation = 0
    private var loading = false
    private var loadingFirstPage = false
    private var hasMore = false
    private var lastLoaded: BrowserDb.Entry? = null

    private val handler = Handler(Looper.getMainLooper())
    private val search = Runnable { load(scrollToTop = true) }

    private val closeSearch = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            searchItem?.collapseActionView()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Android 15+ kenardan kenara: araç çubuğu durum çubuğunun altına binmesin.
        SystemBars.fitContent(this)

        db = BrowserDb.get(this)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_HISTORY
        restoredQuery = savedInstanceState?.getString(STATE_QUERY)
        query = restoredQuery.orEmpty().trim()

        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setTitle(if (mode == MODE_BOOKMARKS) R.string.bookmarks else R.string.history)
        }
        binding.toolbar.setNavigationOnClickListener { finish() }
        onBackPressedDispatcher.addCallback(this, closeSearch)

        adapter = EntryAdapter(
            onClick = { entry ->
                setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_URL, entry.url))
                finish()
            },
            onLongClick = { entry -> showOptions(entry) },
            sectionOf = if (mode == MODE_HISTORY) ::dayLabel else null
        )
        layout = LinearLayoutManager(this)
        binding.list.layoutManager = layout
        binding.list.adapter = adapter
        binding.list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) = loadMoreIfNearEnd()
        })

        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val item = searchItem ?: return
        if (item.isActionViewExpanded) {
            outState.putString(STATE_QUERY, (item.actionView as SearchView).query.toString())
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(search)
        super.onDestroy()
    }

    /** İlk sayfa (yer imlerinde tüm liste). */
    private fun load(scrollToTop: Boolean = false) {
        val request = ++generation
        loadedQuery = query
        loading = true
        loadingFirstPage = true
        hasMore = false
        val done = { items: List<BrowserDb.Entry> ->
            if (request == generation && !isDestroyed) show(items, scrollToTop)
        }
        // Sorgu bekleyen yazımların arkasına girer: silme sonrası liste günceldir.
        if (mode == MODE_BOOKMARKS) {
            db.searchBookmarksAsync(loadedQuery, done)
        } else {
            db.historyPageAsync(loadedQuery, null, PAGE_SIZE, done)
        }
    }

    private fun show(items: List<BrowserDb.Entry>, scrollToTop: Boolean) {
        loading = false
        loadingFirstPage = false
        hasMore = mode == MODE_HISTORY && items.size == PAGE_SIZE
        lastLoaded = items.lastOrNull()
        // Gün sınırı her yeni listede yeniden hesaplanır (gece yarısı geçmiş olabilir).
        todayStart = 0
        adapter.submit(items)
        if (scrollToTop) binding.list.scrollToPosition(0)
        updateEmptyView()
    }

    private fun loadMoreIfNearEnd() {
        if (loading || !hasMore) return
        if (layout.findLastVisibleItemPosition() < adapter.itemCount - PREFETCH) return
        loading = true
        val request = generation
        db.historyPageAsync(loadedQuery, lastLoaded, PAGE_SIZE) { items ->
            if (request != generation || isDestroyed) return@historyPageAsync
            loading = false
            hasMore = items.size == PAGE_SIZE
            if (items.isNotEmpty()) lastLoaded = items.last()
            adapter.append(items)
            updateEmptyView()
        }
    }

    private fun updateEmptyView() {
        binding.emptyView.setText(
            when {
                loadedQuery.isNotEmpty() -> R.string.search_no_results
                mode == MODE_BOOKMARKS -> R.string.empty_bookmarks
                else -> R.string.empty_history
            }
        )
        binding.emptyView.visibility =
            if (adapter.itemCount == 0 && !hasMore) View.VISIBLE else View.GONE
    }

    private val dateFormat by lazy { DateFormat.getDateInstance(DateFormat.LONG) }
    private var todayStart = 0L
    private var yesterdayStart = 0L

    private fun dayLabel(entry: BrowserDb.Entry): String {
        if (todayStart == 0L) {
            val day = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            todayStart = day.timeInMillis
            // 24 saat çıkarmak yaz saati geçişinde günü kaydırırdı.
            day.add(Calendar.DAY_OF_MONTH, -1)
            yesterdayStart = day.timeInMillis
        }
        return when {
            entry.time >= todayStart -> getString(R.string.history_today)
            entry.time >= yesterdayStart -> getString(R.string.history_yesterday)
            else -> dateFormat.format(Date(entry.time))
        }
    }

    private fun showOptions(entry: BrowserDb.Entry) {
        val options = ArrayList<Int>()
        options.add(R.string.link_open_new_tab)
        options.add(R.string.link_open_private_tab)
        options.add(R.string.link_copy)
        options.add(R.string.link_share)
        if (mode == MODE_BOOKMARKS) options.add(R.string.entry_edit)
        options.add(R.string.entry_delete)
        AlertDialog.Builder(this)
            .setTitle(com.orbit.browser.util.UrlUtils.titleOrHost(entry.title, entry.url))
            .setItems(options.map { getString(it) }.toTypedArray()) { _, which ->
                when (options[which]) {
                    R.string.link_open_new_tab -> openIn(entry, OPEN_TAB)
                    R.string.link_open_private_tab -> openIn(entry, OPEN_PRIVATE)
                    R.string.link_copy -> LinkActions.copy(this, entry.url)
                    R.string.link_share -> LinkActions.share(this, entry.url, entry.title)
                    R.string.entry_edit -> BookmarkEditor.show(this, db, entry) { load() }
                    else -> delete(entry)
                }
            }
            .show()
    }

    private fun openIn(entry: BrowserDb.Entry, target: String) {
        setResult(
            Activity.RESULT_OK,
            Intent().putExtra(EXTRA_URL, entry.url).putExtra(EXTRA_OPEN_IN, target)
        )
        finish()
    }

    private fun delete(entry: BrowserDb.Entry) {
        if (mode == MODE_BOOKMARKS) db.removeBookmark(entry.url) else db.removeHistory(entry.url)
        // Liste baştan okunmaz: kaydırma konumu ve arama olduğu gibi kalır.
        adapter.remove(entry.url)
        // Yoldaki ilk sayfa silmeden önce sorgulanmış olabilir; yeniden istenir.
        if (loadingFirstPage) load(scrollToTop = true)
        updateEmptyView()
        binding.list.post { loadMoreIfNearEnd() }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val title = if (mode == MODE_BOOKMARKS) R.string.search_bookmarks else R.string.search_history
        val item = menu.add(0, ID_SEARCH, 0, title)
        val view = SearchView(supportActionBar?.themedContext ?: this)
        view.queryHint = getString(title)
        view.maxWidth = Int.MAX_VALUE
        item.setIcon(R.drawable.ic_search)
        item.actionView = view
        item.setShowAsAction(
            MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW
        )
        val clear = if (mode == MODE_HISTORY) menu.add(0, ID_CLEAR, 0, R.string.clear) else null
        clear?.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                closeSearch.isEnabled = true
                clear?.isVisible = false
                return true
            }

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                closeSearch.isEnabled = false
                clear?.isVisible = true
                setQuery("")
                return true
            }
        })
        searchItem = item
        restoredQuery?.let {
            item.expandActionView()
            view.setQuery(it, false)
        }
        restoredQuery = null
        // Geri yüklenen metinden sonra bağlanır: açılışın boş metni sorguyu silmesin.
        view.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextChange(newText: String): Boolean {
                setQuery(newText)
                return true
            }

            override fun onQueryTextSubmit(text: String): Boolean {
                view.clearFocus()
                return true
            }
        })
        return true
    }

    private fun setQuery(text: String) {
        val trimmed = text.trim()
        if (trimmed == query) return
        query = trimmed
        handler.removeCallbacks(search)
        // Her tuşta sorgu çalışmasın; arama silinince liste hemen döner.
        if (trimmed.isEmpty()) search.run() else handler.postDelayed(search, DEBOUNCE_MS)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == ID_CLEAR) {
            AlertDialog.Builder(this)
                .setMessage(R.string.pref_clear_now)
                .setPositiveButton(R.string.clear) { _, _ ->
                    db.clearHistory()
                    com.orbit.browser.data.BrowsingData.forgetClosedTabs()
                    load()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_URL = "url"
        /** Sonuçta varsa adres geçerli sekme yerine yeni (gizli) sekmede açılır. */
        const val EXTRA_OPEN_IN = "open_in"
        const val OPEN_TAB = "tab"
        const val OPEN_PRIVATE = "private"
        const val MODE_HISTORY = "history"
        const val MODE_BOOKMARKS = "bookmarks"
        private const val ID_CLEAR = 1
        private const val ID_SEARCH = 2
        private const val STATE_QUERY = "query"
        private const val PAGE_SIZE = 100
        /** Sona bu kadar satır kala sonraki sayfa istenir. */
        private const val PREFETCH = 30
        private const val DEBOUNCE_MS = 200L
    }
}
