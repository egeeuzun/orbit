package com.orbit.browser.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import com.orbit.browser.R
import com.orbit.browser.adblock.AdblockService
import com.orbit.browser.adblock.FilterLists
import com.orbit.browser.data.BrowsingData
import com.orbit.browser.data.Prefs
import com.orbit.browser.databinding.ActivitySettingsBinding
import com.orbit.browser.databinding.RowSettingBinding

/**
 * Ayarlar. `androidx.preference` yerine düz görünümler kullanıldı: bir
 * tarayıcıya kütüphane ve açılış maliyeti eklemeye değmiyor.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: Prefs
    private lateinit var adblock: AdblockService

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Android 15+ kenardan kenara: araç çubuğu durum çubuğunun altına binmesin.
        SystemBars.fitContent(this)
        setupSystemBars()

        prefs = Prefs(this)
        adblock = AdblockService.get(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.settingsContainer.limitContentWidth()

        build()
    }

    private fun setupSystemBars() {
        val isNight = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isNight
        controller.isAppearanceLightNavigationBars = !isNight
    }

    private val homeBackgroundPicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val app = applicationContext
        Thread({
            val ok = com.orbit.browser.data.HomeBackground.import(app, uri)
            runOnUiThread {
                if (ok) {
                    prefs.homeBackgroundStamp = System.currentTimeMillis()
                    if (!isFinishing) build()
                } else {
                    toast(getString(R.string.home_background_failed))
                }
            }
        }, "home-bg-import").start()
    }

    /** Chrome/Firefox dışa aktarım dosyası: biçim içerikten anlaşılır ([BrowserImport]). */
    private val importPicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val progress = AlertDialog.Builder(this)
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
                AlertDialog.Builder(this)
                    .setTitle(R.string.pref_import)
                    .setMessage(message)
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
        }, "browser-import").start()
    }

    private fun chooseImportFile() {
        AlertDialog.Builder(this)
            .setTitle(R.string.pref_import)
            .setMessage(R.string.import_help)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.import_choose) { _, _ ->
                runCatching { importPicker.launch(arrayOf("*/*")) }
                    .onFailure { toast(getString(R.string.import_failed)) }
            }
            .show()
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
        AlertDialog.Builder(this)
            .setTitle(R.string.pref_home_background)
            .setItems(options) { _, which ->
                if (which == 0) {
                    homeBackgroundPicker.launch("image/*")
                } else {
                    com.orbit.browser.data.HomeBackground.clear(this)
                    prefs.homeBackgroundStamp = 0L
                    build()
                }
            }
            .show()
    }

    private fun build() {
        val c = binding.settingsContainer
        c.removeAllViews()

        header(R.string.settings_general)
        action(getString(R.string.search_engine), currentSearchName()) { chooseSearchEngine() }
        switch(
            getString(R.string.pref_search_suggestions),
            getString(R.string.pref_search_suggestions_sum),
            prefs.searchSuggestions
        ) { prefs.searchSuggestions = it }
        action(getString(R.string.home_page), homePageSummary()) { editHomePage() }
        action(getString(R.string.pref_app_links), appLinkSummary()) { chooseAppLinks() }
        action(
            getString(R.string.pref_home_background),
            getString(if (prefs.homeBackgroundStamp != 0L) R.string.home_background_custom else R.string.home_background_none)
        ) { chooseHomeBackground() }
        action(getString(R.string.pref_import), getString(R.string.pref_import_sum)) { chooseImportFile() }
        switch(
            getString(R.string.pref_restore_tabs),
            getString(R.string.pref_restore_tabs_sum),
            prefs.restoreTabs
        ) {
            // Diskteki oturum burada silinmez: süreç ölümünde ayardan
            // bağımsız gerekir; bilerek çıkışta onDestroy siler.
            prefs.restoreTabs = it
        }

        header(R.string.settings_blocking)
        switch(
            getString(R.string.pref_adblock), getString(R.string.pref_adblock_sum),
            prefs.adBlockEnabled
        ) {
            prefs.adBlockEnabled = it
            // Kapalıyken açılan uygulamada motor hiç yüklenmemiştir.
            if (it) adblock.start()
        }
        action(getString(R.string.pref_block_level), blockLevelSummary()) { chooseBlockLevel() }
        switch(
            getString(R.string.pref_cosmetic), getString(R.string.pref_cosmetic_sum),
            prefs.cosmeticFiltering
        ) { prefs.cosmeticFiltering = it }
        switch(
            getString(R.string.pref_generic_cosmetic),
            getString(R.string.pref_generic_cosmetic_sum),
            prefs.genericCosmetic
        ) { prefs.genericCosmetic = it }
        action(getString(R.string.pref_filter_lists), listSummary()) { chooseLists() }
        action(getString(R.string.pref_update_lists), updateSummary()) { updateLists() }
        action(
            getString(R.string.pref_custom_rules),
            getString(R.string.pref_custom_rules_sum)
        ) { editCustomRules() }
        action(
            getString(R.string.pref_custom_urls),
            customUrlsSummary()
        ) { editCustomFilterUrls() }

        header(R.string.settings_privacy)
        switch(getString(R.string.pref_js), null, prefs.javaScriptEnabled) {
            prefs.javaScriptEnabled = it
        }
        switch(getString(R.string.pref_3p_cookies), null, prefs.blockThirdPartyCookies) {
            prefs.blockThirdPartyCookies = it
        }
        switch(getString(R.string.pref_dnt), null, prefs.doNotTrack) { prefs.doNotTrack = it }
        switch(
            getString(R.string.pref_webrtc), getString(R.string.pref_webrtc_sum),
            prefs.blockWebRtc
        ) { prefs.blockWebRtc = it }
        switch(
            getString(R.string.pref_safe_browsing), getString(R.string.pref_safe_browsing_sum),
            prefs.safeBrowsing
        ) { prefs.safeBrowsing = it }
        switch(getString(R.string.pref_history), null, prefs.saveHistory) { prefs.saveHistory = it }
        switch(getString(R.string.pref_clear_exit), null, prefs.clearOnExit) {
            prefs.clearOnExit = it
        }
        action(getString(R.string.pref_site_data), getString(R.string.pref_site_data_sum)) {
            startActivity(android.content.Intent(this, SiteDataActivity::class.java))
        }
        action(getString(R.string.pref_clear_now), null) {
            AlertDialog.Builder(this)
                .setTitle(R.string.clear_data_title)
                .setMessage(R.string.clear_data_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.clear) { _, _ ->
                    BrowsingData.clear(this)
                    toast(getString(R.string.data_cleared))
                }
                .show()
        }

        header(R.string.settings_downloads)
        switch(
            getString(R.string.pref_builtin_downloader), getString(R.string.pref_builtin_downloader_sum),
            prefs.builtinDownloader
        ) { prefs.builtinDownloader = it; build() }
        if (prefs.builtinDownloader) {
            action(
                getString(R.string.pref_download_connections),
                prefs.downloadConnections.toString()
            ) { chooseDownloadConnections() }
            switch(
                getString(R.string.pref_open_pdf), getString(R.string.pref_open_pdf_sum), prefs.openPdf
            ) { prefs.openPdf = it }
        }
        action(getString(R.string.downloads_title), null) {
            startActivity(android.content.Intent(this, DownloadsActivity::class.java))
        }

        header(R.string.settings_performance)
        action(getString(R.string.pref_live_tabs), liveTabsSummary()) {
            chooseLiveTabs()
        }
        switch(
            getString(R.string.pref_block_images), getString(R.string.pref_block_images_sum),
            prefs.blockImages
        ) { prefs.blockImages = it }
        switch(
            getString(R.string.pref_optimizations), getString(R.string.pref_optimizations_sum),
            prefs.optimizations
        ) { prefs.optimizations = it }
        switch(
            getString(R.string.pref_turbo_gpu), getString(R.string.pref_turbo_gpu_sum),
            prefs.gpuEase
        ) { prefs.gpuEase = it }
        warning(getString(R.string.pref_turbo_warning))
        val turboRows = mutableListOf<RowSettingBinding>()
        turboRows += switch(
            getString(R.string.pref_turbo_content_vis), null, prefs.turboContentVis
        ) { prefs.turboContentVis = it }
        turboRows += switch(
            getString(R.string.pref_turbo_no_anim), null, prefs.turboNoAnim
        ) { prefs.turboNoAnim = it }
        turboRows += switch(
            getString(R.string.pref_turbo_lib_cache), null, prefs.turboLibCache
        ) { prefs.turboLibCache = it }
        switch(getString(R.string.pref_turbo), null, prefs.turboPack) {
            prefs.turboPack = it
            turboRows.forEach { r -> r.root.visibility = if (it) View.VISIBLE else View.GONE }
        }
        if (!prefs.turboPack) turboRows.forEach { r -> r.root.visibility = View.GONE }
        action(
            getString(R.string.pref_site_exceptions), getString(R.string.pref_site_exceptions_sum)
        ) { chooseSiteExceptions() }

        header(R.string.settings_appearance)
        action(getString(R.string.pref_theme), themeName()) { chooseTheme() }
        switch(getString(R.string.pref_force_dark), null, prefs.forceDarkWeb) {
            prefs.forceDarkWeb = it
        }
        action(getString(R.string.pref_url_bar), urlBarPositionSummary()) { chooseUrlBarPosition() }
        // Çubuk yalnız tablet düzeninde var; telefonda ayarı da gösterilmez.
        if (resources.configuration.smallestScreenWidthDp >= Prefs.TABLET_SW_THRESHOLD_DP) {
            switch(
                getString(R.string.bookmarks_bar), getString(R.string.pref_bookmarks_bar_sum),
                prefs.bookmarksBar
            ) { prefs.bookmarksBar = it }
        }
        action(getString(R.string.pref_reset_shortcuts), getString(R.string.pref_reset_shortcuts_sum)) {
            // Izgarayı elle düzenlerken çıkmaza girilmesin: kaldırılan
            // kısayollar buradan geri gelir.
            prefs.resetHomeShortcuts()
            Toast.makeText(this, R.string.shortcuts_reset_done, Toast.LENGTH_SHORT).show()
        }

        header(R.string.settings_about)
        action(getString(R.string.pref_about_orbit), getString(R.string.pref_about_orbit_sum, com.orbit.browser.BuildConfig.VERSION_NAME)) {
            startActivity(android.content.Intent(this, AboutActivity::class.java))
        }

        // Motor durumu, en altta bilgi satırı olarak.
        action(getString(R.string.app_name), engineSummary(), null)
    }

    // ------------------------------------------------------------------ satırlar

    private fun header(textRes: Int) {
        val tv = LayoutInflater.from(this)
            .inflate(R.layout.row_header, binding.settingsContainer, false) as android.widget.TextView
        tv.setText(textRes)
        binding.settingsContainer.addView(tv)
    }

    private fun row(): RowSettingBinding =
        RowSettingBinding.inflate(layoutInflater, binding.settingsContainer, false)

    private fun action(title: String, summary: String?, onClick: (() -> Unit)?): RowSettingBinding {
        val r = row()
        r.rowTitle.text = title
        bindSummary(r, summary)
        if (onClick != null) {
            r.root.setOnClickListener { onClick() }
        } else {
            r.root.isClickable = false
        }
        binding.settingsContainer.addView(r.root)
        return r
    }

    private fun switch(
        title: String,
        summary: String?,
        value: Boolean,
        onChange: (Boolean) -> Unit
    ): RowSettingBinding {
        val r = row()
        r.rowTitle.text = title
        bindSummary(r, summary)
        r.rowSwitch.visibility = View.VISIBLE
        r.rowSwitch.isChecked = value
        r.root.setOnClickListener {
            val next = !r.rowSwitch.isChecked
            r.rowSwitch.isChecked = next
            onChange(next)
            onSettingChanged(title)
        }
        binding.settingsContainer.addView(r.root)
        return r
    }

    private fun warning(text: String) {
        val tv = LayoutInflater.from(this)
            .inflate(R.layout.row_header, binding.settingsContainer, false) as android.widget.TextView
        tv.text = text
        tv.setTextColor(android.graphics.Color.rgb(200, 60, 50))
        tv.textSize = 13f
        tv.setPadding(tv.paddingLeft, (tv.paddingTop * 1.4f).toInt(), tv.paddingRight, tv.paddingBottom)
        binding.settingsContainer.addView(tv)
    }

    private fun bindSummary(r: RowSettingBinding, summary: String?) {
        if (summary.isNullOrEmpty()) {
            r.rowSummary.visibility = View.GONE
        } else {
            r.rowSummary.visibility = View.VISIBLE
            r.rowSummary.text = summary
        }
    }

    /** Engellemeyi etkileyen ayarlarda motorun yeniden derlenmesi gerekir. */
    private fun onSettingChanged(title: String) {
        if (title == getString(R.string.pref_adblock)) build()
    }

    // ------------------------------------------------------------------ eylemler

    private fun currentSearchName(): String =
        Prefs.SEARCH_ENGINES.entries.firstOrNull { it.value == prefs.searchEngine }?.key
            ?: prefs.searchEngine

    private fun chooseSearchEngine() {
        val names = Prefs.SEARCH_ENGINES.keys.toTypedArray()
        val values = Prefs.SEARCH_ENGINES.values.toList()
        val checked = values.indexOf(prefs.searchEngine)
        AlertDialog.Builder(this)
            .setTitle(R.string.search_engine)
            .setSingleChoiceItems(names, checked) { dialog, which ->
                prefs.searchEngine = values[which]
                dialog.dismiss()
                build()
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
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.pref_app_links)
            .setSingleChoiceItems(
                appLinkModes.map { getString(it.second) }.toTypedArray(),
                appLinkModes.indexOfFirst { it.first == prefs.appLinkMode }
            ) { dialog, which ->
                prefs.appLinkMode = appLinkModes[which].first
                dialog.dismiss()
                build()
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
        AlertDialog.Builder(this)
            .setTitle(R.string.home_page)
            .setView(pad(input))
            .setPositiveButton(R.string.save) { _, _ ->
                prefs.homePage = input.text.toString().trim().ifEmpty { Prefs.HOME_URL }
                build()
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

        AlertDialog.Builder(this)
            .setTitle(R.string.pref_filter_lists)
            .setMultiChoiceItems(titles, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.save) { _, _ ->
                val next = HashSet<String>()
                catalog.forEachIndexed { i, list -> if (checked[i]) next.add(list.id) }
                prefs.enabledLists = next
                build()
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
            build()
        }
    }

    private fun editCustomRules() {
        val input = EditText(this).apply {
            setText(prefs.customRules)
            hint = "||reklam.example.com^\nexample.com##.banner"
            minLines = 5
            maxLines = 12
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.pref_custom_rules)
            .setView(pad(input))
            .setPositiveButton(R.string.save) { _, _ ->
                prefs.customRules = input.text.toString()
                adblock.rebuild()
                toast(getString(R.string.lists_updated))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun customUrlsSummary(): String {
        val count = prefs.customFilterUrls.size
        return if (count == 0) getString(R.string.pref_custom_urls_sum)
        else getString(R.string.custom_urls_added, count)
    }

    private fun chooseSiteExceptions() {
        val hosts = prefs.siteOverrides.keys.sorted()
        val names = if (hosts.isEmpty()) arrayOf(getString(R.string.no_exceptions)) else hosts.toTypedArray()
        AlertDialog.Builder(this)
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
        AlertDialog.Builder(this)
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

        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val labels = listOf(
            R.string.pref_optimizations to Prefs.FEATURE_BASE,
            R.string.pref_turbo_content_vis to Prefs.FEATURE_CV,
            R.string.pref_turbo_no_anim to Prefs.FEATURE_ANIM,
            R.string.pref_turbo_gpu to Prefs.FEATURE_GPU,
            R.string.pref_turbo_lib_cache to Prefs.FEATURE_LIB
        )
        val switches = labels.map { (titleRes, feature) ->
            val sw = android.widget.Switch(this).apply {
                text = getString(titleRes)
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
        AlertDialog.Builder(this)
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
        AlertDialog.Builder(this)
            .setTitle(R.string.pref_custom_urls)
            .setView(pad(input))
            .setPositiveButton(R.string.save) { _, _ ->
                val urls = input.text.toString()
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.startsWith("http://") || it.startsWith("https://") }
                    .toSet()
                prefs.customFilterUrls = urls
                build()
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
        AlertDialog.Builder(this)
            .setTitle(R.string.pref_block_level)
            .setSingleChoiceItems(options, values.indexOf(prefs.blockingLevel).coerceAtLeast(0)) { dialog, which ->
                prefs.blockingLevel = values[which]
                dialog.dismiss()
                build()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun chooseDownloadConnections() {
        val options = arrayOf("1", "2", "4", "8")
        AlertDialog.Builder(this)
            .setTitle(R.string.pref_download_connections)
            .setSingleChoiceItems(options, options.indexOf(prefs.downloadConnections.toString()).coerceAtLeast(0)) { d, which ->
                prefs.downloadConnections = options[which].toInt()
                d.dismiss()
                build()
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
        AlertDialog.Builder(this)
            .setTitle(R.string.pref_live_tabs)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                prefs.liveTabSetting = values[which]
                dialog.dismiss()
                build()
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
        AlertDialog.Builder(this)
            .setTitle(R.string.pref_url_bar)
            .setSingleChoiceItems(options, checked) { dialog, which ->
                prefs.urlBarPosition = values[which]
                dialog.dismiss()
                build()
                // MainActivity onResume'da farkı yakalayıp yeniden yaratılır.
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun chooseTheme() {
        val names = arrayOf(
            getString(R.string.theme_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark)
        )
        AlertDialog.Builder(this)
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
}
