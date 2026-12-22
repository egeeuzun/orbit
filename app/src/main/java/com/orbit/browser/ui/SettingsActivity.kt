package com.orbit.browser.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Parcelable
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import com.orbit.browser.adblock.AdblockService
import com.orbit.browser.adblock.FilterLists
import com.orbit.browser.data.BookmarkExport
import com.orbit.browser.data.BrowserDb
import com.orbit.browser.data.BrowsingData
import com.orbit.browser.data.Prefs
import com.orbit.browser.databinding.ActivitySettingsBinding
import com.orbit.browser.databinding.RowHeaderBinding
import com.orbit.browser.databinding.RowNoteBinding
import com.orbit.browser.databinding.RowSettingBinding
import com.orbit.browser.databinding.RowSettingsNavBinding
import com.orbit.browser.databinding.RowSettingsNavHeaderBinding
import com.orbit.browser.databinding.RowSwitchBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ayarlar. `androidx.preference` yerine düz görünümler kullanıldı: bir
 * tarayıcıya kütüphane ve açılış maliyeti eklemeye değmiyor.
 *
 * Ana sayfa kategori listesidir; kategori aynı activity içinde açılır. Geniş
 * tablette kategoriler solda sabit durur, seçilenin ayarları sağda açılır. Satırlar
 * veri olarak üretilip tek RecyclerView'da gösterilir: zayıf cihazda yalnızca
 * görünen satırlar şişirilir, değişiklikte yalnızca etkilenen satır yenilenir.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: Prefs
    private lateinit var adblock: AdblockService
    private lateinit var layoutManager: LinearLayoutManager
    // Anahtar çevrilince bağlı satırlar (indirme bağlantısı, turbo alt ayarları, motor durumu) da güncellenir.
    private val adapter: SettingsAdapter = SettingsAdapter { refresh() }

    /** null: kategori listesi. */
    private var page: Page? = null
    private var query = ""
    /** Kategoriden dönünce ana liste aynı yerde dursun. */
    private var mainScroll: Parcelable? = null

    /** Tablet düzeni: sol bölmedeki kategori satırları. Telefonda boş. */
    private val navItems = LinkedHashMap<Page, View>()
    private val twoPane get() = binding.navList != null

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = goUp()
    }

    private enum class Page(val title: Int, val summary: Int, val icon: Int) {
        GENERAL(R.string.settings_general, R.string.settings_general_sum, R.drawable.ic_settings),
        APPEARANCE(R.string.settings_appearance, R.string.settings_appearance_sum, R.drawable.ic_palette),
        BLOCKING(R.string.settings_blocking, R.string.settings_blocking_sum, R.drawable.ic_shield),
        PRIVACY(R.string.settings_privacy, R.string.settings_privacy_sum, R.drawable.ic_lock),
        DOWNLOADS(R.string.settings_downloads, R.string.settings_downloads_sum, R.drawable.ic_download),
        PERFORMANCE(R.string.settings_performance, R.string.settings_performance_sum, R.drawable.ic_speed),
        DATA(R.string.settings_data, R.string.settings_data_sum, R.drawable.ic_bookmarks),
        ABOUT(R.string.settings_about, R.string.pref_about_orbit_sum, R.drawable.ic_info_outline)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Android 15+ kenardan kenara: araç çubuğu durum çubuğunun altına binmesin.
        SystemBars.fitContent(this)

        prefs = Prefs(this)
        adblock = AdblockService.get(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { if (twoPane || page == null) finish() else goUp() }
        onBackPressedDispatcher.addCallback(this, backCallback)

        if (!twoPane) binding.searchBox.limitContentWidth()
        layoutManager = LinearLayoutManager(this)
        binding.settingsList.layoutManager = layoutManager
        binding.settingsList.setHasFixedSize(true)
        binding.settingsList.itemAnimator = null
        binding.settingsList.adapter = adapter
        if (!twoPane) binding.settingsList.limitContentWidth()

        page = savedInstanceState?.getString(STATE_PAGE)?.let { name -> Page.values().firstOrNull { it.name == name } }
        @Suppress("DEPRECATION")
        mainScroll = savedInstanceState?.getParcelable(STATE_MAIN_SCROLL)

        binding.navList?.let { nav ->
            // Sağ bölme hiç boş kalmaz.
            if (page == null) page = NAV_FEATURES.first()
            buildNav(nav)
        }
        binding.searchClear?.setOnClickListener { binding.searchInput.setText("") }

        // Döndürme/yeniden yaratmada EditText metnini kendi geri yükler; izleyici yakalar.
        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val next = s?.toString()?.trim().orEmpty()
                if (next == query) return
                query = next
                if (next.isEmpty()) searchIndex = null
                show(typing = true)
                // Geri yükleme sırasında (henüz düzen yokken) kaydırma konumu ezilmesin.
                if (binding.settingsList.isLaidOut) layoutManager.scrollToPosition(0)
            }
        })

        show()
    }

    override fun onResume() {
        super.onResume()
        // Kendi kurallarım ekranından dönünce özet güncellensin.
        refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PAGE, page?.name)
        outState.putParcelable(STATE_MAIN_SCROLL, mainScroll)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Dik/yatay geçişte tek ve iki bölmeli düzen değişiyorsa ekran yeniden
        // kurulur; açık sayfa ve arama korunur. Sınırlar kaynak klasörünün adında.
        val wide = newConfig.smallestScreenWidthDp >= 600 && newConfig.screenWidthDp >= 720
        if (wide != twoPane) recreate()
    }

    // ------------------------------------------------------------------ gezinme

    private fun buildNav(nav: LinearLayout) {
        fun section(title: Int, pages: List<Page>) {
            RowSettingsNavHeaderBinding.inflate(layoutInflater, nav, true).root.setText(title)
            for (p in pages) {
                val item = RowSettingsNavBinding.inflate(layoutInflater, nav, true)
                item.navIcon.setImageResource(p.icon)
                item.navTitle.setText(p.title)
                item.root.setOnClickListener { selectPage(p) }
                navItems[p] = item.root
            }
        }
        section(R.string.settings_nav_features, NAV_FEATURES)
        section(R.string.settings_nav_browser, Page.values().filter { it !in NAV_FEATURES })
    }

    /** Sol bölmeden seçim; süren arama kapanır. */
    private fun selectPage(target: Page) {
        hideSearchKeyboard()
        if (page == target && query.isEmpty()) return
        page = target
        // Metin boşalınca izleyici sayfayı kendisi gösterir.
        if (binding.searchInput.length() > 0) binding.searchInput.setText("")
        show()
        layoutManager.scrollToPosition(0)
    }

    private fun hideSearchKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(binding.searchInput.windowToken, 0)
        binding.searchInput.clearFocus()
    }

    private fun openPage(target: Page) {
        if (target == Page.ABOUT) {
            // Tek satırlık bir sayfa açmak yerine doğrudan Hakkında.
            openAbout()
            return
        }
        mainScroll = layoutManager.onSaveInstanceState()
        hideSearchKeyboard()
        page = target
        show()
        layoutManager.scrollToPosition(0)
    }

    private fun goUp() {
        if (twoPane || page == null) {
            binding.searchInput.setText("")
            return
        }
        page = null
        show()
        mainScroll?.let { layoutManager.onRestoreInstanceState(it) } ?: layoutManager.scrollToPosition(0)
    }

    /** Sayfa ya da arama değişti: liste baştan bağlanır. */
    private fun show(typing: Boolean = false) {
        val current = page
        if (twoPane) {
            val searching = query.isNotEmpty()
            binding.pageTitle?.let {
                it.visibility = if (searching) View.GONE else View.VISIBLE
                if (current != null) it.setText(current.title)
            }
            binding.searchClear?.visibility = if (searching) View.VISIBLE else View.GONE
            // Arama tüm kategorileri tarar: o sırada hiçbiri seçili görünmez.
            for ((p, item) in navItems) item.isSelected = !searching && p == current
            backCallback.isEnabled = searching
        } else {
            supportActionBar?.title = getString(current?.title ?: R.string.settings)
            binding.searchBox.visibility = if (current == null) View.VISIBLE else View.GONE
            backCallback.isEnabled = current != null || query.isNotEmpty()
        }
        // Yazarken sonuçların çoğu aynı kalır; yalnızca değişen satırlar bağlanır.
        if (typing) adapter.update(currentRows()) else adapter.replace(currentRows())
    }

    /** Bir ayar değişti: yalnızca farklılaşan satırlar yenilenir. */
    private fun refresh() {
        searchIndex = null
        adapter.update(currentRows())
    }

    private fun currentRows(): List<SettingsRow> {
        if (twoPane && query.isNotEmpty()) return searchRows(query)
        page?.let { return pageRows(it) }
        return if (query.isEmpty()) categoryRows() else searchRows(query)
    }

    private val homeBackgroundPicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val app = applicationContext
        Thread({
            val ok = com.orbit.browser.data.HomeBackground.import(app, uri)
            runOnUiThread {
                if (ok) {
                    prefs.homeBackgroundStamp = System.currentTimeMillis()
                    if (!isFinishing) refresh()
                } else {
                    toast(getString(R.string.home_background_failed))
                }
            }
        }, "home-bg-import").start()
    }

    /** Chrome/Firefox dışa aktarım dosyası: biçim içerikten anlaşılır ([BrowserImport]). */
    private val importPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val progress = OrbitDialog(this)
            .setMessage(R.string.import_working)
            .setCancelable(false)
            .show()
        val app = applicationContext
        val saveHistory = prefs.saveHistory
        Thread({
            val result = runCatching {
                com.orbit.browser.data.BrowserImport.import(app, uri, saveHistory)
            }
            runOnUiThread {
                progress.dismiss()
                if (isFinishing) return@runOnUiThread
                val r = result.getOrNull()
                val message = when {
                    r == null -> getString(R.string.import_failed)
                    r.found == 0 -> getString(R.string.import_empty)
                    else -> buildString {
                        append(getString(R.string.import_done_msg, r.bookmarks, r.history))
                        if (r.historySkipped) append("\n\n").append(getString(R.string.import_history_skipped))
                    }
                }
                OrbitDialog(this)
                    .setTitle(R.string.pref_import)
                    .setMessage(message)
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
        }, "browser-import").start()
    }

    private fun chooseImportFile() {
        OrbitDialog(this)
            .setTitle(R.string.pref_import)
            .setMessage(R.string.import_help)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.import_choose) { _, _ ->
                runCatching { importPicker.launch(arrayOf("*/*")) }
                    .onFailure { toast(getString(R.string.import_failed)) }
            }
            .show()
    }

    private val exportPicker = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/html")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val app = applicationContext
        Thread({
            val result = runCatching { BookmarkExport.export(app, uri) }
            runOnUiThread {
                val count = result.getOrNull()
                val message = when (count) {
                    null -> app.getString(R.string.export_failed)
                    0 -> app.getString(R.string.export_empty)
                    else -> app.resources.getQuantityString(R.plurals.export_done, count, count)
                }
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            }
        }, "bookmark-export").start()
    }

    private fun exportBookmarks() {
        // Yer imi yokken seçiciyi hiç açma: boş bir dosya bırakmasın.
        BrowserDb.get(this).bookmarksAsync(1) { first ->
            if (isFinishing || isDestroyed) return@bookmarksAsync
            if (first.isEmpty()) {
                toast(getString(R.string.export_empty))
                return@bookmarksAsync
            }
            val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            runCatching { exportPicker.launch("orbit-bookmarks-$date.html") }
                .onFailure { toast(getString(R.string.export_failed)) }
        }
    }

    private fun chooseHomeBackground() {
        if (prefs.homeBackgroundStamp == 0L) {
            homeBackgroundPicker.launch("image/*")
            return
        }
        val options = arrayOf(
            getString(R.string.home_background_pick),
            getString(R.string.home_background_remove)
        )
        OrbitDialog(this)
            .setTitle(R.string.pref_home_background)
            .setItems(options) { _, which ->
                if (which == 0) {
                    homeBackgroundPicker.launch("image/*")
                } else {
                    com.orbit.browser.data.HomeBackground.clear(this)
                    prefs.homeBackgroundStamp = 0L
                    refresh()
                }
            }
            .show()
    }

    // ------------------------------------------------------------------ satırlar

    private fun categoryRows(): List<SettingsRow> {
        val rows = ArrayList<SettingsRow>()
        for (p in Page.values()) {
            // Gözle taranabilsin: arayüz, koruma, kaynaklar ve veri ayrı gruplar.
            if (p == Page.BLOCKING || p == Page.DOWNLOADS || p == Page.DATA) rows.add(SettingsRow.Gap)
            rows.add(categoryRow(p))
        }
        return rows
    }

    private fun categoryRow(p: Page): SettingsRow {
        val summary = if (p == Page.ABOUT) {
            getString(p.summary, com.orbit.browser.BuildConfig.VERSION_NAME)
        } else {
            getString(p.summary)
        }
        return SettingsRow.Action(p.title, getString(p.title), summary, p.icon).also { it.run = { openPage(p) } }
    }

    /** Aranabilir satır; [text] eşleşme için önceden sadeleştirilmiş başlık ve açıklama. */
    private class Indexed(val page: Page, val row: SettingsRow, val text: String)

    /**
     * Kategori sayfalarının satırları. İlk harfte kurulur, arama bitince ya da
     * bir ayar değişince bırakılır: her tuşta tüm sayfaları yeniden üretmek
     * 1 GB'lık cihazda tuş başına 50-70 ms tutuyordu.
     */
    private var searchIndex: List<Indexed>? = null

    private fun buildSearchIndex(): List<Indexed> = Page.values().flatMap { p ->
        pageRows(p).mapNotNull { row ->
            when (row) {
                is SettingsRow.Action -> Indexed(p, row, searchText(row.title, row.summary))
                is SettingsRow.Toggle -> Indexed(p, row, searchText(row.title, row.summary))
                else -> null
            }
        }
    }

    /** Ayraç satır sonu: arama alanı tek satır, eşleşme iki metne birden yayılamaz. */
    private fun searchText(title: String, summary: String?) = fold(title + "\n" + summary.orEmpty())

    private fun searchRows(text: String): List<SettingsRow> {
        val needle = fold(text)
        val index = searchIndex ?: buildSearchIndex().also { searchIndex = it }
        val out = ArrayList<SettingsRow>()
        var page: Page? = null
        for (item in index) {
            if (!item.text.contains(needle)) continue
            if (item.page != page) {
                page = item.page
                out.add(header(item.page.title))
            }
            out.add(item.row)
        }
        if (out.isEmpty()) out.add(SettingsRow.Note(R.string.settings_search_empty, getString(R.string.settings_search_empty), false))
        return out
    }

    /**
     * Türkçe noktalı/noktasız i: "İndirme", "indirme" ve "INDIRME" aynı sayılsın.
     * Yerel ayara bağlı küçültme, İngilizce metindeki "I"yı kaçırırdı.
     */
    private fun fold(s: String): String =
        s.replace('İ', 'i').replace('I', 'i').replace('ı', 'i').lowercase(Locale.ROOT).replace("\u0307", "")

    private fun header(title: Int) = SettingsRow.Header(title, getString(title))

    private fun action(
        title: Int,
        summary: String? = null,
        danger: Boolean = false,
        run: (() -> Unit)?
    ) = SettingsRow.Action(title, getString(title), summary, 0, danger).also { it.run = run }

    private fun toggle(
        title: Int,
        summary: Int,
        value: Boolean,
        indent: Boolean = false,
        set: (Boolean) -> Unit
    ) = SettingsRow.Toggle(title, getString(title), if (summary == 0) null else getString(summary), value, indent)
        .also { it.set = set }

    private fun pageRows(p: Page): List<SettingsRow> {
        val rows = ArrayList<SettingsRow>()
        when (p) {
            Page.GENERAL -> generalRows(rows)
            Page.APPEARANCE -> appearanceRows(rows)
            Page.BLOCKING -> blockingRows(rows)
            Page.PRIVACY -> privacyRows(rows)
            Page.DOWNLOADS -> downloadRows(rows)
            Page.PERFORMANCE -> performanceRows(rows)
            Page.DATA -> dataRows(rows)
            Page.ABOUT -> rows.add(action(R.string.pref_about_orbit,
                getString(R.string.pref_about_orbit_sum, com.orbit.browser.BuildConfig.VERSION_NAME)) { openAbout() })
        }
        return rows
    }

    private fun generalRows(rows: MutableList<SettingsRow>) {
        rows.add(action(R.string.search_engine, currentSearchName()) { chooseSearchEngine() })
        rows.add(toggle(R.string.pref_search_suggestions, R.string.pref_search_suggestions_sum,
            prefs.searchSuggestions) { prefs.searchSuggestions = it })
        rows.add(action(R.string.home_page, homePageSummary()) { editHomePage() })
        rows.add(action(R.string.pref_app_links, appLinkSummary()) { chooseAppLinks() })
        rows.add(toggle(R.string.pref_restore_tabs, R.string.pref_restore_tabs_sum, prefs.restoreTabs) {
            // Diskteki oturum burada silinmez: süreç ölümünde ayardan
            // bağımsız gerekir; bilerek çıkışta onDestroy siler.
            prefs.restoreTabs = it
        })
    }

    private fun appearanceRows(rows: MutableList<SettingsRow>) {
        rows.add(action(R.string.pref_theme, themeName()) { chooseTheme() })
        rows.add(action(R.string.pref_accent, getString(Accent.of(prefs).title)) { chooseAccent() })
        rows.add(toggle(R.string.pref_force_dark, 0, prefs.forceDarkWeb) { prefs.forceDarkWeb = it })
        rows.add(action(R.string.pref_url_bar, urlBarPositionSummary()) { chooseUrlBarPosition() })
        // Çubuk yalnız tablet düzeninde var; telefonda ayarı da gösterilmez.
        if (resources.configuration.smallestScreenWidthDp >= Prefs.TABLET_SW_THRESHOLD_DP) {
            rows.add(toggle(R.string.bookmarks_bar, R.string.pref_bookmarks_bar_sum, prefs.bookmarksBar) {
                prefs.bookmarksBar = it
            })
        }
        rows.add(header(R.string.settings_group_home))
        rows.add(action(
            R.string.pref_home_background,
            getString(if (prefs.homeBackgroundStamp != 0L) R.string.home_background_custom else R.string.home_background_none)
        ) { chooseHomeBackground() })
        rows.add(action(R.string.pref_reset_shortcuts, getString(R.string.pref_reset_shortcuts_sum)) {
            // Izgarayı elle düzenlerken çıkmaza girilmesin: kaldırılan
            // kısayollar buradan geri gelir.
            prefs.resetHomeShortcuts()
            toast(getString(R.string.shortcuts_reset_done))
        })
    }

    private fun blockingRows(rows: MutableList<SettingsRow>) {
        rows.add(toggle(R.string.pref_adblock, R.string.pref_adblock_sum, prefs.adBlockEnabled) {
            prefs.adBlockEnabled = it
            // Kapalıyken açılan uygulamada motor hiç yüklenmemiştir.
            if (it) adblock.start()
        })
        rows.add(action(R.string.pref_block_level, blockLevelSummary()) { chooseBlockLevel() })
        rows.add(toggle(R.string.pref_cosmetic, R.string.pref_cosmetic_sum, prefs.cosmeticFiltering) {
            prefs.cosmeticFiltering = it
        })
        rows.add(toggle(R.string.pref_generic_cosmetic, R.string.pref_generic_cosmetic_sum, prefs.genericCosmetic) {
            prefs.genericCosmetic = it
        })
        rows.add(header(R.string.settings_group_lists))
        rows.add(action(R.string.pref_filter_lists, listSummary()) { chooseLists() })
        rows.add(action(R.string.pref_update_lists, updateSummary()) { updateLists() })
        rows.add(action(R.string.pref_custom_rules, myRulesSummary()) {
            startActivity(Intent(this, MyRulesActivity::class.java))
        })
        rows.add(action(R.string.pref_custom_urls, customUrlsSummary()) { editCustomFilterUrls() })
        rows.add(SettingsRow.Gap)
        // Motor durumu: tıklanmayan bilgi satırı.
        rows.add(action(R.string.pref_engine_status, engineSummary(), run = null))
    }

    private fun privacyRows(rows: MutableList<SettingsRow>) {
        rows.add(header(R.string.settings_group_web))
        rows.add(toggle(R.string.pref_3p_cookies, 0, prefs.blockThirdPartyCookies) { prefs.blockThirdPartyCookies = it })
        rows.add(toggle(R.string.pref_dnt, 0, prefs.doNotTrack) { prefs.doNotTrack = it })
        rows.add(toggle(R.string.pref_webrtc, R.string.pref_webrtc_sum, prefs.blockWebRtc) { prefs.blockWebRtc = it })
        rows.add(toggle(R.string.pref_safe_browsing, R.string.pref_safe_browsing_sum, prefs.safeBrowsing) {
            prefs.safeBrowsing = it
        })
        rows.add(toggle(R.string.pref_js, 0, prefs.javaScriptEnabled) { prefs.javaScriptEnabled = it })
        rows.add(header(R.string.settings_group_history))
        rows.add(toggle(R.string.pref_history, 0, prefs.saveHistory) { prefs.saveHistory = it })
        rows.add(toggle(R.string.pref_clear_exit, 0, prefs.clearOnExit) { prefs.clearOnExit = it })
        rows.add(action(R.string.pref_site_data, getString(R.string.pref_site_data_sum)) {
            startActivity(Intent(this, SiteDataActivity::class.java))
        })
        // Geri alınamayan işlem diğerlerinden ayrı dursun.
        rows.add(SettingsRow.Gap)
        rows.add(action(R.string.pref_clear_now, danger = true) { confirmClearData() })
    }

    private fun downloadRows(rows: MutableList<SettingsRow>) {
        rows.add(toggle(R.string.pref_builtin_downloader, R.string.pref_builtin_downloader_sum,
            prefs.builtinDownloader) { prefs.builtinDownloader = it })
        if (prefs.builtinDownloader) {
            rows.add(action(R.string.pref_download_connections, prefs.downloadConnections.toString()) {
                chooseDownloadConnections()
            })
        }
        rows.add(toggle(R.string.pref_open_pdf, R.string.pref_open_pdf_sum, prefs.openPdf) { prefs.openPdf = it })
        rows.add(action(R.string.downloads_title) { startActivity(Intent(this, DownloadsActivity::class.java)) })
    }

    private fun performanceRows(rows: MutableList<SettingsRow>) {
        rows.add(action(R.string.pref_live_tabs, liveTabsSummary()) { chooseLiveTabs() })
        rows.add(toggle(R.string.pref_block_images, R.string.pref_block_images_sum, prefs.blockImages) {
            prefs.blockImages = it
        })
        rows.add(toggle(R.string.pref_optimizations, R.string.pref_optimizations_sum, prefs.optimizations) {
            prefs.optimizations = it
        })
        rows.add(toggle(R.string.pref_turbo_gpu, R.string.pref_turbo_gpu_sum, prefs.gpuEase) { prefs.gpuEase = it })
        rows.add(action(R.string.pref_site_exceptions, getString(R.string.pref_site_exceptions_sum)) {
            chooseSiteExceptions()
        })
        rows.add(header(R.string.settings_group_turbo))
        rows.add(SettingsRow.Note(R.string.pref_turbo_warning, getString(R.string.pref_turbo_warning), true))
        rows.add(toggle(R.string.pref_turbo, 0, prefs.turboPack) { prefs.turboPack = it })
        if (prefs.turboPack) {
            rows.add(toggle(R.string.pref_turbo_content_vis, 0, prefs.turboContentVis, indent = true) {
                prefs.turboContentVis = it
            })
            rows.add(toggle(R.string.pref_turbo_no_anim, 0, prefs.turboNoAnim, indent = true) {
                prefs.turboNoAnim = it
            })
            rows.add(toggle(R.string.pref_turbo_lib_cache, 0, prefs.turboLibCache, indent = true) {
                prefs.turboLibCache = it
            })
        }
    }

    private fun dataRows(rows: MutableList<SettingsRow>) {
        rows.add(action(R.string.pref_import, getString(R.string.pref_import_sum)) { chooseImportFile() })
        rows.add(action(R.string.pref_export, getString(R.string.pref_export_sum)) { exportBookmarks() })
    }

    // ------------------------------------------------------------------ eylemler

    private fun openAbout() = startActivity(Intent(this, AboutActivity::class.java))

    private fun confirmClearData() {
        OrbitDialog(this, danger = true)
            .setTitle(R.string.clear_data_title)
            .setMessage(R.string.clear_data_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.clear) { _, _ ->
                BrowsingData.clear(this)
                toast(getString(R.string.data_cleared))
            }
            .show()
    }

    private fun currentSearchName(): String =
        Prefs.SEARCH_ENGINES.entries.firstOrNull { it.value == prefs.searchEngine }?.key
            ?: prefs.searchEngine

    private fun chooseSearchEngine() {
        val names = Prefs.SEARCH_ENGINES.keys.toTypedArray()
        val values = Prefs.SEARCH_ENGINES.values.toList()
        val checked = values.indexOf(prefs.searchEngine)
        OrbitDialog(this)
            .setTitle(R.string.search_engine)
            .setSingleChoiceItems(names, checked) { dialog, which ->
                prefs.searchEngine = values[which]
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private val appLinkModes = listOf(
        Prefs.APP_LINKS_ASK to R.string.app_links_ask,
        Prefs.APP_LINKS_NEVER to R.string.app_links_never,
        Prefs.APP_LINKS_ALWAYS to R.string.app_links_always
    )

    private fun appLinkSummary(): String =
        getString(appLinkModes.first { it.first == prefs.appLinkMode }.second)

    private fun chooseAppLinks() {
        val links = com.orbit.browser.browser.AppLinks(this)
        val saved = links.rememberedCount
        val builder = OrbitDialog(this)
            .setTitle(R.string.pref_app_links)
            .setSingleChoiceItems(
                appLinkModes.map { getString(it.second) }.toTypedArray(),
                appLinkModes.indexOfFirst { it.first == prefs.appLinkMode }
            ) { dialog, which ->
                prefs.appLinkMode = appLinkModes[which].first
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
        // "Bu site için hatırla" ile kaydedilen seçimler buradan sıfırlanır.
        if (saved > 0) {
            builder.setNeutralButton(resources.getQuantityString(R.plurals.app_links_forget, saved, saved)) { _, _ ->
                links.forgetAll()
                toast(getString(R.string.app_links_forgotten))
            }
        }
        builder.show()
    }

    /** Başlangıç ekranının iç adresi (`orbit://home`) kullanıcıya gösterilmez. */
    private fun homePageSummary(): String =
        if (prefs.homePage == Prefs.HOME_URL) getString(R.string.home_start_screen) else prefs.homePage

    private fun editHomePage() {
        val input = EditText(this).apply {
            // Başlangıç ekranı seçiliyken alan boş açılır; ipucu ne anlama
            // geldiğini söyler. Boş kaydetmek başlangıç ekranına döner
            // (eskiden boş adres kaydediliyordu).
            setText(if (prefs.homePage == Prefs.HOME_URL) "" else prefs.homePage)
            hint = getString(R.string.home_page_hint)
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        OrbitDialog(this)
            .setTitle(R.string.home_page)
            .setView(pad(input))
            .setPositiveButton(R.string.save) { _, _ ->
                prefs.homePage = input.text.toString().trim().ifEmpty { Prefs.HOME_URL }
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun listSummary(): String {
        val on = prefs.enabledLists.size
        return "$on / ${FilterLists.CATALOG.size}"
    }

    private fun chooseLists() {
        val catalog = FilterLists.CATALOG
        val titles = catalog.map { it.title }.toTypedArray()
        val enabled = prefs.enabledLists
        val checked = BooleanArray(catalog.size) { enabled.contains(catalog[it].id) }

        OrbitDialog(this)
            .setTitle(R.string.pref_filter_lists)
            .setMultiChoiceItems(titles, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.save) { _, _ ->
                val next = HashSet<String>()
                catalog.forEachIndexed { i, list -> if (checked[i]) next.add(list.id) }
                prefs.enabledLists = next
                refresh()
                updateLists()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun updateSummary(): String {
        val last = prefs.lastListUpdate
        if (last == 0L) return getString(R.string.engine_loading)
        val days = (System.currentTimeMillis() - last) / (24 * 60 * 60 * 1000)
        return when {
            days <= 0L -> getString(R.string.updated_today)
            days == 1L -> getString(R.string.updated_yesterday)
            else -> getString(R.string.updated_days_ago, days)
        }
    }

    private fun updateLists() {
        toast(getString(R.string.updating_lists))
        adblock.refresh { ok ->
            // İndirme sürerken ekran kapatılmış olabilir.
            if (isFinishing || isDestroyed) return@refresh
            toast(getString(if (ok) R.string.lists_updated else R.string.lists_update_failed))
            refresh()
        }
    }

    private fun myRulesSummary(): String {
        val count = MyRulesActivity.countRules(prefs.customRules)
        return when {
            count == 0 -> getString(R.string.pref_custom_rules_sum)
            !prefs.customRulesEnabled -> getString(R.string.my_rules_off)
            else -> resources.getQuantityString(R.plurals.my_rules_count, count, count)
        }
    }

    private fun customUrlsSummary(): String {
        val count = prefs.customFilterUrls.size
        return if (count == 0) getString(R.string.pref_custom_urls_sum)
        else getString(R.string.custom_urls_added, count)
    }

    private fun chooseSiteExceptions() {
        val hosts = prefs.siteOverrides.keys.sorted()
        val names = if (hosts.isEmpty()) arrayOf(getString(R.string.no_exceptions)) else hosts.toTypedArray()
        OrbitDialog(this)
            .setTitle(R.string.pref_site_exceptions)
            .setItems(names) { _, which -> if (hosts.isNotEmpty()) editSiteProfile(hosts[which]) }
            .setPositiveButton(R.string.add_site) { _, _ -> addSiteException() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun addSiteException() {
        val input = EditText(this).apply {
            hint = "example.com"
            minLines = 1
        }
        OrbitDialog(this)
            .setTitle(R.string.add_site)
            .setView(pad(input))
            .setPositiveButton(R.string.save) { _, _ ->
                val host = input.text.toString().trim().trimStart('.').lowercase()
                if (host.isNotEmpty() && !host.contains('/')) {
                    val ov = prefs.siteOverrides.toMutableMap()
                    if (!ov.containsKey(host)) ov[host] = emptyMap()
                    prefs.siteOverrides = ov
                    toast(getString(R.string.saved))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun editSiteProfile(host: String) {
        val overrides = prefs.siteOverrides.toMutableMap()
        val current = overrides[host] ?: emptyMap()
        fun global(feature: String): Boolean = when (feature) {
            Prefs.FEATURE_BASE -> prefs.optimizations
            Prefs.FEATURE_GPU -> prefs.gpuEase
            Prefs.FEATURE_LIB -> prefs.turboPack && prefs.turboLibCache
            Prefs.FEATURE_CV -> prefs.turboPack && prefs.turboContentVis
            else -> prefs.turboPack && prefs.turboNoAnim
        }
        fun eff(feature: String) = current[feature] ?: global(feature)

        val density = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * density).toInt(), (12 * density).toInt(), (24 * density).toInt(), 0)
        }
        val labels = listOf(
            R.string.pref_optimizations to Prefs.FEATURE_BASE,
            R.string.pref_turbo_content_vis to Prefs.FEATURE_CV,
            R.string.pref_turbo_no_anim to Prefs.FEATURE_ANIM,
            R.string.pref_turbo_gpu to Prefs.FEATURE_GPU,
            R.string.pref_turbo_lib_cache to Prefs.FEATURE_LIB
        )
        val switches = labels.map { (titleRes, feature) ->
            val sw = com.google.android.material.materialswitch.MaterialSwitch(this).apply {
                text = getString(titleRes)
                textSize = 16f
                switchPadding = (16 * density).toInt()
                isChecked = eff(feature)
            }
            container.addView(
                sw,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            feature to sw
        }
        OrbitDialog(this)
            .setTitle(host)
            .setView(container)
            .setPositiveButton(R.string.save) { _, _ ->
                val newFlags = mutableMapOf<String, Boolean>()
                switches.forEach { (feature, sw) -> newFlags[feature] = sw.isChecked }
                overrides[host] = newFlags
                prefs.siteOverrides = overrides
            }
            .setNeutralButton(R.string.reset) { _, _ ->
                overrides.remove(host)
                prefs.siteOverrides = overrides
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun editCustomFilterUrls() {
        val currentText = prefs.customFilterUrls.joinToString("\n")
        val input = EditText(this).apply {
            setText(currentText)
            hint = "https://example.com/custom_filters.txt\nhttps://example.com/privacy_list.txt"
            minLines = 5
            maxLines = 12
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
        }
        OrbitDialog(this)
            .setTitle(R.string.pref_custom_urls)
            .setView(pad(input))
            .setPositiveButton(R.string.save) { _, _ ->
                val urls = input.text.toString()
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.startsWith("http://") || it.startsWith("https://") }
                    .toSet()
                prefs.customFilterUrls = urls
                refresh()
                updateLists()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun blockLevelSummary(): String = getString(
        if (prefs.blockingLevel == Prefs.BLOCK_STANDARD) R.string.block_level_standard_sum
        else R.string.block_level_strict_sum
    )

    private fun chooseBlockLevel() {
        val options = arrayOf(getString(R.string.block_level_standard), getString(R.string.block_level_strict))
        val values = intArrayOf(Prefs.BLOCK_STANDARD, Prefs.BLOCK_STRICT)
        OrbitDialog(this)
            .setTitle(R.string.pref_block_level)
            .setSingleChoiceItems(options, values.indexOf(prefs.blockingLevel).coerceAtLeast(0)) { dialog, which ->
                prefs.blockingLevel = values[which]
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun chooseDownloadConnections() {
        val options = arrayOf("1", "2", "4", "8")
        OrbitDialog(this)
            .setTitle(R.string.pref_download_connections)
            .setSingleChoiceItems(options, options.indexOf(prefs.downloadConnections.toString()).coerceAtLeast(0)) { d, which ->
                prefs.downloadConnections = options[which].toInt()
                d.dismiss()
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun liveTabsSummary(): String {
        val auto = com.orbit.browser.data.Prefs.autoLiveTabs(this)
        val ram = com.orbit.browser.data.Prefs.totalRam(this)
        return if (prefs.liveTabSetting == com.orbit.browser.data.Prefs.LIVE_TABS_AUTO) {
            getString(R.string.pref_live_tabs_auto_sum, auto, android.text.format.Formatter.formatShortFileSize(this, ram))
        } else {
            getString(R.string.pref_live_tabs_manual_sum, prefs.liveTabSetting, auto)
        }
    }

    private fun chooseLiveTabs() {
        val values = intArrayOf(com.orbit.browser.data.Prefs.LIVE_TABS_AUTO, 1, 2, 3, 4, 6, 8)
        val auto = com.orbit.browser.data.Prefs.autoLiveTabs(this)
        val labels = values.map {
            if (it == com.orbit.browser.data.Prefs.LIVE_TABS_AUTO) getString(R.string.pref_live_tabs_auto, auto)
            else it.toString()
        }.toTypedArray()
        val checked = values.indexOf(prefs.liveTabSetting).coerceAtLeast(0)
        OrbitDialog(this)
            .setTitle(R.string.pref_live_tabs)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                prefs.liveTabSetting = values[which]
                dialog.dismiss()
                refresh()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun themeName(): String = when (prefs.theme) {
        1 -> getString(R.string.theme_light)
        2 -> getString(R.string.theme_dark)
        else -> getString(R.string.theme_system)
    }

    private fun urlBarPositionSummary(): String = when (prefs.urlBarPosition) {
        Prefs.URL_BAR_TOP -> getString(R.string.pref_url_bar_sum_top)
        Prefs.URL_BAR_BOTTOM -> getString(R.string.pref_url_bar_sum_bottom)
        else -> getString(R.string.pref_url_bar_sum_auto)
    }

    private fun chooseUrlBarPosition() {
        val options = arrayOf(
            getString(R.string.url_bar_auto),
            getString(R.string.url_bar_top),
            getString(R.string.url_bar_bottom)
        )
        val values = arrayOf(Prefs.URL_BAR_AUTO, Prefs.URL_BAR_TOP, Prefs.URL_BAR_BOTTOM)
        val checked = values.indexOf(prefs.urlBarPosition).coerceAtLeast(0)
        OrbitDialog(this)
            .setTitle(R.string.pref_url_bar)
            .setSingleChoiceItems(options, checked) { dialog, which ->
                prefs.urlBarPosition = values[which]
                dialog.dismiss()
                refresh()
                // MainActivity onResume'da farkı yakalayıp yeniden yaratılır.
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun chooseAccent() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val current = Accent.of(prefs)
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), 0)
        }
        var dialog: androidx.appcompat.app.AlertDialog? = null
        for (line in Accent.values().toList().chunked(ACCENT_COLUMNS)) {
            val row = LinearLayout(this)
            for (accent in line) row.addView(accentSwatch(accent, accent == current) {
                dialog?.dismiss()
                if (accent == current) return@accentSwatch
                prefs.accent = accent.key
                // MainActivity farkı onResume'da yakalar.
                recreate()
            }, LinearLayout.LayoutParams(0, dp(56), 1f))
            grid.addView(row)
        }
        dialog = OrbitDialog(this)
            .setTitle(R.string.pref_accent)
            .setView(android.widget.ScrollView(this).apply { addView(grid) })
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Renk dairesi; seçili olanın çevresinde halka, içinde onay işareti var. */
    private fun accentSwatch(accent: Accent, selected: Boolean, onClick: () -> Unit): View {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val color = androidx.core.content.ContextCompat.getColor(this, accent.color)
        fun oval(fill: Int) = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(fill)
        }
        val circle = android.widget.ImageView(this).apply {
            val dot = oval(color)
            background = if (!selected) dot else android.graphics.drawable.LayerDrawable(
                arrayOf(oval(0).apply { setStroke(dp(2), color) }, dot)
            ).apply { setLayerInset(1, dp(4), dp(4), dp(4), dp(4)) }
            if (selected) {
                setImageResource(R.drawable.ic_check)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    androidx.core.content.ContextCompat.getColor(context, R.color.orbit_on_primary))
                scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(10), dp(10), dp(10), dp(10))
            }
        }
        return android.widget.FrameLayout(this).apply {
            contentDescription = getString(accent.title)
            isSelected = selected
            val ripple = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
            setBackgroundResource(ripple.resourceId)
            val size = dp(if (selected) 44 else 36)
            addView(circle, android.widget.FrameLayout.LayoutParams(size, size, android.view.Gravity.CENTER))
            setOnClickListener { onClick() }
        }
    }

    private fun chooseTheme() {
        val names = arrayOf(
            getString(R.string.theme_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark)
        )
        OrbitDialog(this)
            .setTitle(R.string.pref_theme)
            .setSingleChoiceItems(names, prefs.theme) { dialog, which ->
                prefs.theme = which
                AppCompatDelegate.setDefaultNightMode(
                    when (which) {
                        1 -> AppCompatDelegate.MODE_NIGHT_NO
                        2 -> AppCompatDelegate.MODE_NIGHT_YES
                        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                    }
                )
                dialog.dismiss()
                recreate()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun engineSummary(): String = buildString {
        append(
            when (adblock.state) {
                AdblockService.State.READY -> getString(R.string.engine_ready)
                AdblockService.State.LOADING -> getString(R.string.engine_loading)
                AdblockService.State.FAILED -> getString(R.string.engine_failed)
                AdblockService.State.IDLE -> "—"
            }
        )
        append(" · ")
        append(getString(R.string.blocked_total, adblock.blockedTotal.toString()))
    }

    private fun pad(view: View): View {
        val container = LinearLayout(this)
        val p = (20 * resources.displayMetrics.density).toInt()
        container.setPadding(p, p / 2, p, 0)
        container.addView(view)
        return container
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private companion object {
        const val STATE_PAGE = "page"
        const val ACCENT_COLUMNS = 5
        val NAV_FEATURES = listOf(Page.BLOCKING, Page.PRIVACY, Page.PERFORMANCE)
        const val STATE_MAIN_SCROLL = "mainScroll"
    }
}

/**
 * Listenin bir satırı. Tıklama işlevleri kurucu dışında: eşitlik yalnızca
 * görünen içeriğe baksın ki DiffUtil değişmeyen satırı yeniden bağlamasın.
 * [key] başlığın kaynak kimliğidir.
 */
private sealed class SettingsRow {
    abstract val key: Int

    data class Action(
        override val key: Int,
        val title: String,
        val summary: String?,
        val icon: Int = 0,
        val danger: Boolean = false
    ) : SettingsRow() {
        var run: (() -> Unit)? = null
    }

    data class Toggle(
        override val key: Int,
        val title: String,
        val summary: String?,
        val checked: Boolean,
        val indent: Boolean
    ) : SettingsRow() {
        lateinit var set: (Boolean) -> Unit
    }

    data class Header(override val key: Int, val title: String) : SettingsRow()

    data class Note(override val key: Int, val text: String, val warning: Boolean) : SettingsRow()

    object Gap : SettingsRow() {
        override val key = 0
    }
}

/**
 * Tıklama dinleyicisi bir kez bağlanır ve satırı tıklama anındaki konumdan
 * okur; [update] sonrası yeni işlevler kendiliğinden geçerli olur.
 */
private class SettingsAdapter(private val onToggled: () -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var rows: List<SettingsRow> = emptyList()
    /** Satırın gruptaki yerine göre zemini; köşeler yalnızca grubun uçlarında yuvarlak. */
    private var shapes = IntArray(0)

    private fun shapesOf(list: List<SettingsRow>): IntArray {
        fun card(i: Int) = list.getOrNull(i).let { it is SettingsRow.Action || it is SettingsRow.Toggle }
        return IntArray(list.size) { i ->
            when {
                card(i - 1) && card(i + 1) -> R.drawable.bg_setting_middle
                card(i - 1) -> R.drawable.bg_setting_bottom
                card(i + 1) -> R.drawable.bg_setting_top
                else -> R.drawable.bg_setting_single
            }
        }
    }

    fun replace(next: List<SettingsRow>) {
        rows = next
        shapes = shapesOf(next)
        notifyDataSetChanged()
    }

    fun update(next: List<SettingsRow>) {
        val old = rows
        val oldShapes = shapes
        val nextShapes = shapesOf(next)
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = next.size
            override fun areItemsTheSame(o: Int, n: Int) =
                old[o].javaClass == next[n].javaClass && old[o].key == next[n].key
            override fun areContentsTheSame(o: Int, n: Int) =
                old[o] == next[n] && oldShapes[o] == nextShapes[n]
        }, false)
        rows = next
        shapes = nextShapes
        diff.dispatchUpdatesTo(this)
    }

    /** Aynı zemin yeniden kurulmaz: kaydırırken çizim nesnesi üretilmesin. */
    private abstract class CardHolder(view: View) : RecyclerView.ViewHolder(view) {
        private var shape = 0

        fun bindShape(res: Int) {
            if (res == shape) return
            shape = res
            itemView.setBackgroundResource(res)
        }
    }

    private class ActionHolder(val b: RowSettingBinding) : CardHolder(b.root) {
        val titleColors = b.rowTitle.textColors
    }

    private class ToggleHolder(val b: RowSwitchBinding) : CardHolder(b.root) {
        val basePadding = b.root.paddingStart
    }

    private class HeaderHolder(val b: RowHeaderBinding) : RecyclerView.ViewHolder(b.root)

    private class NoteHolder(val b: RowNoteBinding) : RecyclerView.ViewHolder(b.root) {
        val textColors = b.root.textColors
    }

    private class GapHolder(view: View) : RecyclerView.ViewHolder(view)

    override fun getItemCount() = rows.size

    override fun getItemViewType(position: Int) = when (rows[position]) {
        is SettingsRow.Action -> R.layout.row_setting
        is SettingsRow.Toggle -> R.layout.row_switch
        is SettingsRow.Header -> R.layout.row_header
        is SettingsRow.Note -> R.layout.row_note
        SettingsRow.Gap -> R.layout.row_gap
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            R.layout.row_setting -> ActionHolder(RowSettingBinding.inflate(inflater, parent, false)).also { h ->
                h.b.root.setOnClickListener {
                    (rows.getOrNull(h.bindingAdapterPosition) as? SettingsRow.Action)?.run?.invoke()
                }
            }
            R.layout.row_switch -> ToggleHolder(RowSwitchBinding.inflate(inflater, parent, false)).also { h ->
                h.b.root.setOnClickListener {
                    val row = rows.getOrNull(h.bindingAdapterPosition) as? SettingsRow.Toggle
                        ?: return@setOnClickListener
                    row.set(!row.checked)
                    onToggled()
                }
                // Satır ve anahtar TalkBack'te tek öğe: başlık + açık/kapalı.
                h.b.root.accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = android.widget.Switch::class.java.name
                        info.isCheckable = true
                        @Suppress("DEPRECATION")
                        info.isChecked = h.b.rowSwitch.isChecked
                    }
                }
            }
            R.layout.row_header -> HeaderHolder(RowHeaderBinding.inflate(inflater, parent, false)).also {
                ViewCompat.setAccessibilityHeading(it.itemView, true)
            }
            R.layout.row_note -> NoteHolder(RowNoteBinding.inflate(inflater, parent, false))
            else -> GapHolder(inflater.inflate(R.layout.row_gap, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is CardHolder) holder.bindShape(shapes[position])
        when (val row = rows[position]) {
            is SettingsRow.Action -> {
                val h = holder as ActionHolder
                h.b.rowTitle.text = row.title
                if (row.danger) {
                    h.b.rowTitle.setTextColor(MaterialColors.getColor(h.b.root, androidx.appcompat.R.attr.colorError))
                } else {
                    h.b.rowTitle.setTextColor(h.titleColors)
                }
                bindSummary(h.b.rowSummary, row.summary)
                if (row.icon != 0) {
                    h.b.rowIcon.visibility = View.VISIBLE
                    h.b.rowIcon.setImageResource(row.icon)
                } else {
                    h.b.rowIcon.visibility = View.GONE
                }
                h.b.root.isClickable = row.run != null
                h.b.root.isFocusable = true
            }
            is SettingsRow.Toggle -> {
                val h = holder as ToggleHolder
                h.b.rowTitle.text = row.title
                bindSummary(h.b.rowSummary, row.summary)
                h.b.rowSwitch.isChecked = row.checked
                // Geri dönüştürülen satırda anahtar kayarak canlanmasın.
                h.b.rowSwitch.jumpDrawablesToCurrentState()
                val indent = if (row.indent) h.basePadding * 2 else h.basePadding
                h.b.root.setPaddingRelative(indent, h.b.root.paddingTop, h.b.root.paddingEnd, h.b.root.paddingBottom)
            }
            is SettingsRow.Header -> (holder as HeaderHolder).b.root.text = row.title
            is SettingsRow.Note -> {
                val h = holder as NoteHolder
                h.b.root.text = row.text
                if (row.warning) {
                    h.b.root.setTextColor(MaterialColors.getColor(h.b.root, androidx.appcompat.R.attr.colorError))
                } else {
                    h.b.root.setTextColor(h.textColors)
                }
            }
            SettingsRow.Gap -> {}
        }
    }

    private fun bindSummary(view: android.widget.TextView, summary: String?) {
        view.text = summary
        view.visibility = if (summary.isNullOrEmpty()) View.GONE else View.VISIBLE
    }
}
