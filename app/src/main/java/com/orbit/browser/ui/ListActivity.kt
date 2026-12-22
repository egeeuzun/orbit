package com.orbit.browser.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import com.orbit.browser.R
import com.orbit.browser.data.BrowserDb
import com.orbit.browser.databinding.ActivityListBinding

/**
 * Geçmiş ve yer imleri; seçilen adres çağıran ekrana sonuç olarak döner.
 * Uzun basış tek girdiyi siler (aktarılan yüzlerce yer iminden istenmeyenler
 * için; eskiden yer imi yalnızca sayfası açılıp yıldızla kaldırılabiliyordu).
 */
class ListActivity : AppCompatActivity() {

    private lateinit var binding: ActivityListBinding
    private lateinit var db: BrowserDb
    private lateinit var adapter: EntryAdapter
    private var mode: String = MODE_HISTORY

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Android 15+ kenardan kenara: araç çubuğu durum çubuğunun altına binmesin.
        SystemBars.fitContent(this)

        db = BrowserDb.get(this)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_HISTORY

        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setTitle(if (mode == MODE_BOOKMARKS) R.string.bookmarks else R.string.history)
        }
        binding.toolbar.setNavigationOnClickListener { finish() }

        adapter = EntryAdapter(
            onClick = { entry ->
                setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_URL, entry.url))
                finish()
            },
            onLongClick = { entry -> showOptions(entry) }
        )
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter

        reload()
    }

    private fun reload() {
        // Sorgu bekleyen yazımların arkasına girer: silme sonrası liste günceldir.
        if (mode == MODE_BOOKMARKS) db.bookmarksAsync(-1, ::show) else db.historyAsync(::show)
    }

    private fun show(items: List<BrowserDb.Entry>) {
        if (isFinishing || isDestroyed) return
        adapter.submit(items)
        binding.emptyView.setText(
            if (mode == MODE_BOOKMARKS) R.string.empty_bookmarks else R.string.empty_history
        )
        binding.emptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showOptions(entry: BrowserDb.Entry) {
        val options = intArrayOf(
            R.string.link_open_new_tab, R.string.link_open_private_tab,
            R.string.link_copy, R.string.link_share, R.string.entry_delete
        )
        AlertDialog.Builder(this)
            .setTitle(com.orbit.browser.util.UrlUtils.titleOrHost(entry.title, entry.url))
            .setItems(options.map { getString(it) }.toTypedArray()) { _, which ->
                when (options[which]) {
                    R.string.link_open_new_tab -> openIn(entry, OPEN_TAB)
                    R.string.link_open_private_tab -> openIn(entry, OPEN_PRIVATE)
                    R.string.link_copy -> LinkActions.copy(this, entry.url)
                    R.string.link_share -> LinkActions.share(this, entry.url, entry.title)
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
        reload()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (mode == MODE_HISTORY) menu.add(0, ID_CLEAR, 0, R.string.clear)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == ID_CLEAR) {
            AlertDialog.Builder(this)
                .setMessage(R.string.pref_clear_now)
                .setPositiveButton(R.string.clear) { _, _ ->
                    db.clearHistory()
                    com.orbit.browser.data.BrowsingData.forgetClosedTabs()
                    reload()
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
    }
}
