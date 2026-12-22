package com.orbit.browser.ui

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.color.MaterialColors
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import kotlin.math.max
import com.orbit.browser.AppVisibility
import com.orbit.browser.R
import com.orbit.browser.adblock.AdblockService
import com.orbit.browser.browser.AppLinks
import com.orbit.browser.browser.OrbitChromeClient
import com.orbit.browser.browser.DownloadHelper
import com.orbit.browser.browser.FaviconStore
import com.orbit.browser.browser.IncognitoProfiles
import com.orbit.browser.browser.LinkTarget
import com.orbit.browser.browser.LoadError
import com.orbit.browser.browser.MainFrameUrl
import com.orbit.browser.browser.NetworkReturn
import com.orbit.browser.browser.OrbitWebView
import com.orbit.browser.browser.OrbitWebViewClient
import com.orbit.browser.browser.PageTranslator
import com.orbit.browser.browser.Tab
import com.orbit.browser.browser.TabManager
import com.orbit.browser.browser.WebViewFactory
import com.orbit.browser.data.BrowserDb
import com.orbit.browser.data.BrowsingData
import com.orbit.browser.data.Prefs
import com.orbit.browser.databinding.ActivityMainBinding
import com.orbit.browser.databinding.ActivityMainTopBinding
import com.orbit.browser.databinding.ViewLoadErrorBinding
import com.orbit.browser.download.LocalDownloads
import com.orbit.browser.media.MediaKeepAliveService
import com.orbit.browser.media.MediaPlaybackTracker
import com.orbit.browser.util.UrlUtils

class MainActivity : AppCompatActivity(),
    OrbitWebViewClient.Callbacks,
    OrbitChromeClient.Host {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: Prefs

    /** Sitelerin kamera / mikrofon / konum istekleri (bkz. [PermissionPrompter]). */
    private val permissionPrompter = PermissionPrompter(this)

    /** Depolama izni beklenirken bekleyen indirme (Android 6–9). */
    private var pendingDownload: (() -> Unit)? = null
    private val storagePermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        val run = pendingDownload
        pendingDownload = null
        if (run == null) return@registerForActivityResult
        if (granted) {
            run()
        } else {
            // İzin yok: bu indirme sistem yöneticisiyle yapılır.
            val saved = prefs.builtinDownloader
            prefs.builtinDownloader = false
            try { run() } finally { prefs.builtinDownloader = saved }
        }
    }
    private lateinit var adblock: AdblockService
    private lateinit var db: BrowserDb
    private lateinit var tabs: TabManager
    private lateinit var suggestions: SuggestionAdapter

    /** Listede yalnızca "kopyaladığınız" satırı var; yazınca hemen kalkar. */
    private var clipRowShown = false

    /** Tablet sekme şeridi; telefonda ve alt çubuklu düzende null kalır. */
    private var tabStrip: TabStrip? = null

    /** Tablet çubuğundaki yer imi düğmesi (yalnız sekme şeridi düzeninde). */
    private var barBookmark: android.widget.ImageButton? = null
    private var barBookmarkUrl: String? = null

    /** Tablet yer imleri çubuğu; telefonda ve alt çubuklu düzende null. */
    private var bookmarksBar: BookmarksBar? = null

    /** Yer imi yazımı bitti: çubuk ve yıldız güncel durumu okur. */
    private val bookmarksListener: () -> Unit = {
        bookmarksBar?.refresh()
        barBookmarkUrl = null
        refreshChrome()
    }

    /**
     * Sayfa yükleniyor mu. Eskiden ilerleme çubuğunun görünürlüğünden
     * okunuyordu; çubuk kaldırılınca durum burada tutuluyor (yenile/durdur
     * düğmesi ve "geri" ile yüklemeyi iptal etme bunu kullanır).
     */
    private var isLoading = false

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    /** Tam ekrana girilirken kaydedilen sayfa kaydırma konumu. */
    private var fullscreenScrollY = 0

    /** Bir kare içinde birden çok tazeleme isteği tek çağrıya iner. */
    private var chromePending = false

    /** Başlangıç ekranı görünürken kısayolların yeniden sorgulanmasını engeller. */
    private var homeShown = false

    /** Adres çubuğunun en son hangi sekmeyi yansıttığı. Sekme değişince
     *  odak hâlâ EditText'te olsa bile URL çubuğu zorla güncellenir —
     *  aksi hâlde (Samsung TouchWiz gibi WebView'ın odağı kabul etmediği
     *  yerleşkelerde) yeni sekmede eski adres asılı kalır. */
    private var urlBarTabId: Long = -1L

    /** Adres çubuğu önerileri eşzamansız gelir; eskimiş sonuçlar atılır. */
    private var suggestToken = 0

    /** Öneri sorgusu tuş vuruşu başına değil, kısa bir duraksamadan sonra atılır. */
    private val suggestRunnable = Runnable { requestSuggestions() }

    /** Yenile/durdur düğmesinde en son hangi ikon çizildi; aynıysa dokunulmaz. */
    private var appliedReloadLoading: Boolean? = null

    /** Arama ipucunun hangi motor için üretildiği; motor değişmedikçe metin yeniden kurulmaz. */
    private var hintEngineUrl: String? = null
    private var hintText: String = ""

    /** QR tarayıcıdan dönen metin önce gösterilir; kendiliğinden açılmaz. */
    private val qrScanner = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val text = result.data?.getStringExtra(QrScanActivity.EXTRA_TEXT)
        if (result.resultCode != RESULT_OK || text.isNullOrEmpty()) return@registerForActivityResult
        QrResultSheet(
            this, text,
            onOpen = { url -> openFromQr(url) },
            onSearch = { q -> openFromQr(UrlUtils.normalizeOrSearch(q, prefs.searchEngine)) },
            onExternal = { uri -> openExternally(uri) }
        ).show()
    }

    fun scanQr() {
        hideKeyboard()
        hideSuggestions()
        qrScanner.launch(Intent(this, QrScanActivity::class.java))
    }

    /** Başlangıç ekranındaysa aynı sekmede, sayfadaysa yeni sekmede açılır. */
    private fun openFromQr(url: String) {
        if (url.isBlank()) return
        val tab = tabs.current
        if (tab == null || tab.showsHome) {
            load(url)
        } else {
            tabs.newTab(url, incognito = tab.incognito)
            refreshChromeNow()
        }
    }

    private val filePicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = fileCallback ?: return@registerForActivityResult
        fileCallback = null
        callback.onReceiveValue(
            if (result.resultCode == Activity.RESULT_OK) {
                // `parseResult` eski WebView'lerde çoklu seçimin (clipData)
                // yalnızca ilk dosyasını veriyor.
                val clip = result.data?.clipData
                if (clip != null && clip.itemCount > 0) {
                    (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }.toTypedArray()
                } else {
                    WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
                }
            } else null
        )
    }

    private val pickUrl = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringExtra(ListActivity.EXTRA_URL)?.let { url ->
                when (result.data?.getStringExtra(ListActivity.EXTRA_OPEN_IN)) {
                    ListActivity.OPEN_TAB -> openForeground(url, incognito = false)
                    ListActivity.OPEN_PRIVATE -> openForeground(url, incognito = true)
                    else -> load(url)
                }
            }
        }
    }

    private var appliedNightMode = -1

    /** Bu çalıştırmada üst adres çubuklu (klasik/tablet) düzen mi kullanıldı? */
    private var urlBarOnTop: Boolean = false

    /** Setting görüntüsü hangi konumla açıldı — Ayarlar'dan değişirse `onResume`
     *  farkı yakalar ve activity yeniden yaratılır. */
    private var appliedUrlBarPosition: String = Prefs.URL_BAR_AUTO

    /** Uygulama şu an görünür mü — medya durumu değiştiğinde bekletici
     *  hizmetin başlatılıp başlatılmayacağı buna bakar. */
    private var foreground = false

    /**
     * Uygulamanın bir etkinliği yeniden görünür oldu: oluşturucu bağı için
     * son çare kapanır, bağ geri alınır (Ayarlar gibi bir etkinlikle öne
     * dönülse de). Bkz. [WebViewFactory.applyRendererPriority].
     */
    private val appVisibilityListener = AppVisibility.Listener { visible ->
        if (!::tabs.isInitialized) return@Listener
        // Öne dönüş: bayrağı AppVisibility kapattı, sekmeler geri bağlanır.
        // Arka plana geçiş: COMPLETE bundan hemen önce geldiyse (sistem onu
        // onStop'tan ~90 ms önce gönderiyor) bağ şimdi bırakılır.
        if (visible || WebViewFactory.rendererLastResort) tabs.updateRendererPriority()
    }

    /**
     * Sayfa sesi arka plandayken başlar ya da biterse bekletici bildirim
     * ona göre açılıp kapanır: radyo susunca bildirim de gider.
     */
    private val mediaStateListener = object : MediaPlaybackTracker.Listener {
        override fun onPlaybackChanged(playing: Boolean) = onMediaStateChanged(playing)

        override fun onResumeRequested() {
            if (foreground || isFinishing || !::tabs.isInitialized) return
            // Duraklatılmış sayfa "oynat" iletisinden önce uyandırılır;
            // oynatma başlamazsa süre dolunca yine durur.
            tabs.resumeFromBackground()
            scheduleBackgroundPause()
        }
    }

    /**
     * Arka planda ses sustuktan bir süre sonra sayfa da durdurulur. Eskiden
     * duraklatma yalnızca [onStop] anında ses yoksa yapılıyordu: sonradan
     * biten ya da bildirimden duraklatılan seste sayfanın betikleri ve ağ
     * yoklamaları kullanıcı dönene kadar sürüyordu. Bekleme, çalma
     * listesinde iki parça arasında hizmet kapanmasın diye: Android 12+
     * arka plandan yeniden başlatmaya izin vermeyebilir.
     */
    private val backgroundPause = Runnable {
        if (foreground || isFinishing || MediaPlaybackTracker.isPlaying) return@Runnable
        // Bildirimden duraklatıldıysa hizmet "Oynat" düğmesiyle kalır;
        // sayfa kendi kendine sustuysa bildirim de gider.
        if (!MediaKeepAliveService.userPaused) MediaKeepAliveService.stop(this)
        // Zamanlayıcılar süreç geneli: web uygulaması penceresi öndeyken durdurulmaz.
        if (!AppVisibility.isVisible) tabs.pauseForBackground()
    }

    private fun scheduleBackgroundPause() {
        recoveryHandler.removeCallbacks(backgroundPause)
        recoveryHandler.postDelayed(backgroundPause, BACKGROUND_PAUSE_DELAY_MS)
    }

    private fun onMediaStateChanged(playing: Boolean) {
        if (foreground || isFinishing) return
        // Arka planda ses başladı/bitti: son çare açıksa oluşturucu ses
        // sürerken korunur, susunca yine ana süreçten önce öldürülebilir.
        // Sistem ses durumu (isMusicActive) gecikebilir; dinleyicinin
        // bildirdiği değer kullanılır.
        if (::tabs.isInitialized && WebViewFactory.rendererLastResort) {
            tabs.updateRendererPriority(playing || MediaKeepAliveService.userPaused)
        }
        if (playing) {
            recoveryHandler.removeCallbacks(backgroundPause)
            startMediaService()
        } else {
            scheduleBackgroundPause()
        }
    }

    /** Bildirim başlığı için sekmenin adı ve alan adı iletilir. */
    private fun startMediaService() {
        val tab = tabs.current
        MediaKeepAliveService.start(
            this,
            tab?.title?.takeIf { it.isNotBlank() },
            UrlUtils.host(tab?.displayUrl())
        )
    }

    /** Стартовый экран показывает «Loading filters…», пока движок не собран;
     * listener поднимает перерисовку, когда состояние меняется (READY → «Total…»). */
    private val engineListener: (AdblockService.State) -> Unit = { refreshChrome() }

    // ------------------------------------------------------------------ yaşam döngüsü

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedNightMode = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        // Ayarlardaki tercih + ekran kısa kenarına göre üst mü alt mı adres
        // çubuğu kullanılacağını seç. İki layout aynı view kimliklerini taşır,
        // bu yüzden `ActivityMainBinding.bind` her ikisiyle de çalışır.
        val earlyPrefs = Prefs(this)
        val sw = resources.configuration.smallestScreenWidthDp
        appliedUrlBarPosition = earlyPrefs.urlBarPosition
        urlBarOnTop = earlyPrefs.effectiveUrlBarPosition(sw) == Prefs.URL_BAR_TOP
        val layoutRes = if (urlBarOnTop) R.layout.activity_main_top else R.layout.activity_main
        val rootView = layoutInflater.inflate(layoutRes, null)
        binding = ActivityMainBinding.bind(rootView)
        setContentView(rootView)
        setupSystemBars()
        // Pencere arka planı çizimini kaldır: üstteki düzenler tüm ekranı
        // kapladığından 1 GB RAM/zayıf GPU'lu cihazlarda overdraw engellenir.
        window.setBackgroundDrawable(null)

        prefs = Prefs(this)
        adblock = AdblockService.get(this)
        adblock.addListener(engineListener)
        db = BrowserDb.get(this)

        tabs = TabManager(
            context = this,
            container = binding.webContainer,
            prefs = prefs,
            adblock = adblock,
            clientCallbacks = this,
            chromeHost = this,
            onDownload = { url, ua, disposition, mime, size, source ->
                if (prefs.openPdf && DownloadHelper.isViewablePdf(url, disposition, mime)) {
                    viewPdf(url, ua, disposition, mime, source)
                } else startDownload(url, ua, disposition, mime, size, source)
            }
        )
        // Kapanan sekmenin bekleyen yeniden yükleme/kaydırma işleri iptal edilir.
        tabs.onTabClosed = { tab ->
            if (recoveryTab === tab) recoveryTab = null
            recoveryHandler.removeCallbacksAndMessages(tab)
        }

        setupUrlBar()
        setupNavBar()
        setupTabStrip()
        setupHome()
        setupBackHandling()

        // Önce recreate()/süreç ölümü: sekmeler [Prefs.restoreTabs]'tan
        // bağımsız geri gelir. Bu durumda `intent` hâlâ ilk açılışın
        // ACTION_VIEW'idir; yeniden açılmamalı, sekmesi zaten listede.
        val restoredFromState = savedInstanceState != null && restoreInstanceTabs(savedInstanceState)
        if (!restoredFromState) {
            // Durum paketi yok (başlatıcı simgesi, görev sistemce silinmiş,
            // dış bağlantı). Sekmeler yalnızca "Sekmeleri geri yükle" açıksa
            // diskteki son oturumdan gelir; kapalıyken süreç öldürülmüş olsa
            // bile geri gelmez.
            val initialUrl = startUrl(intent)
            val pdf = startPdf(intent)
            val restore = prefs.restoreTabs
            if (!restore) prefs.savedSession = ""
            val restored = restore && tabs.restoreSession(selectRestored = initialUrl == null && pdf == null)
            if (initialUrl != null) {
                // Eski sekmelerin yanında yeni sekmede açılır.
                tabs.newTab(initialUrl).fromExternal = isExternalLink(intent)
            } else if (pdf != null) {
                tabs.newPdfTab(pdf, incognito = false, parent = null)
            } else if (!restored) {
                tabs.newTab(prefs.homePage)
            }
        }
        com.orbit.browser.pdf.PdfFetch.purge(this, tabs.tabs.mapNotNull { it.pdf?.file })
        refreshChrome()
        warmUpWebView()
        MediaPlaybackTracker.setListener(mediaStateListener)
        AppVisibility.addListener(appVisibilityListener)
    }

    /**
     * WebView sağlayıcısını ilk kareden sonra, boştayken yükler.
     *
     * Başlangıç ekranında artık WebView kurulmuyor; bu, uygulamanın açılışını
     * hızlandırıyor ama sağlayıcının yüklenme maliyetini ilk gezinmeye
     * erteliyor olurdu. `CookieManager.getInstance()` görünüm ve oluşturucu
     * kurmadan yalnızca sağlayıcıyı ayağa kaldırır — pahalı olan kısım budur.
     */
    private fun warmUpWebView() {
        // Önceki çalıştırmalardan kalan gizli profiller, bu süreçte henüz
        // yüklenmemişken silinir (yüklendikten sonra silinemiyorlar).
        binding.root.postDelayed({
            if (!isFinishing) IncognitoProfiles.purgeStale()
        }, WARM_UP_DELAY_MS)
        binding.root.postDelayed({
            if (isFinishing || tabs.current?.isLive == true) return@postDelayed
            try {
                CookieManager.getInstance()
            } catch (_: Throwable) {
                // WebView yoksa ilk gezinmede zaten hata verilecek.
            }
        }, WARM_UP_DELAY_MS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        startPdf(intent)?.let { pdf ->
            hideKeyboard()
            hideSuggestions()
            // Aynı dosya zaten bir sekmede açıksa o sekmeye geçilir.
            val open = tabs.tabs.firstOrNull { it.pdf?.uri(this) == pdf.uri(this) }
            if (open != null) tabs.select(open)
            else tabs.newPdfTab(pdf, incognito = false, parent = tabs.current)
            refreshChromeNow()
            return
        }
        startUrl(intent)?.let { url ->
            // Yeni sekmeye geçmeden önce adres çubuğunu temizle: bazı OEM
            // yerleşkelerinde (Samsung TouchWiz gibi) WebView yüklenirken
            // odak EditText'e otomatik atlıyor ve odaklıyken adres güncellemesi
            // yapılamıyor — sonucunda yeni sekmede eski URL görünüyordu.
            hideKeyboard()
            hideSuggestions()
            tabs.newTab(url).fromExternal = isExternalLink(intent)
            refreshChromeNow()
        }
    }

    /** Başka uygulamadan açılan bağlantı mı: "geri" sonunda o uygulamaya döner. */
    private fun isExternalLink(intent: Intent?): Boolean = intent?.action == Intent.ACTION_VIEW

    /**
     * İndirilenler'den ya da bildirimden açılan PDF. İstekte yalnızca indirme
     * numarası bulunur: bu etkinlik dışarıya açık, başka bir uygulama dosya
     * ya da gösterilecek adres veremesin.
     */
    private fun startPdf(intent: Intent?): com.orbit.browser.pdf.PdfPage? {
        if (intent?.action != ACTION_OPEN_PDF) return null
        com.orbit.browser.download.DownloadStore.load(this)
        val item = com.orbit.browser.download.DownloadStore.get(intent.getLongExtra(EXTRA_DOWNLOAD_ID, -1)) ?: return null
        return com.orbit.browser.download.Downloads.pdfPage(this, item, ownsTab = true)
    }

    /** Paylaşılan metin, açılan bağlantı veya arama sorgusu. */
    private fun startUrl(intent: Intent?): String? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_WEB_SEARCH -> intent.getStringExtra("query")
                ?.let { UrlUtils.normalizeOrSearch(it, prefs.searchEngine) }
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
                ?.let { UrlUtils.normalizeOrSearch(it, prefs.searchEngine) }
            else -> null
        }?.takeIf { it.isNotBlank() }
    }

    override fun onResume() {
        super.onResume()
        // Yer imleri listesinden dönüşte düğme durumu yeniden okunur.
        barBookmarkUrl = null
        bookmarksBar?.refresh()
        val currentNightMode = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        if (appliedNightMode != -1 && appliedNightMode != currentNightMode) {
            appliedNightMode = currentNightMode
            recreate()
            return
        }
        // Kullanıcı Ayarlar'da adres çubuğu konumunu değiştirmiş olabilir;
        // etkin konum (auto → mevcut ekran için hesaplanmış) değişmişse
        // yeni layout'u seçmek için activity'yi yeniden yarat.
        val nowEffective = prefs.effectiveUrlBarPosition(
            resources.configuration.smallestScreenWidthDp
        )
        val wasEffective = if (urlBarOnTop) Prefs.URL_BAR_TOP else Prefs.URL_BAR_BOTTOM
        if (nowEffective != wasEffective) {
            appliedUrlBarPosition = prefs.urlBarPosition
            recreate()
            return
        }
        setupSystemBars()
        // Tam ekran video sırasında uygulamadan çıkıp dönüldüyse sistem
        // çubukları geri gelmiş olabilir; yeniden gizle.
        if (customView != null) hideSystemBars()
        tabs.onResume()
        tabs.updateTheme()
        // Ayarlardan dönülmüş olabilir: kozmetik ve performans çalışma zamanı
        // canlı görünüme eklenir ya da kaldırılır.
        tabs.tabs.forEach { tab ->
            tab.webView?.let {
                WebViewFactory.applyCosmeticRuntime(this, it, prefs)
                WebViewFactory.applyPerfRuntime(this, it, prefs)
                // JavaScript / üçüncü taraf çerez / DNT ayarları açık sekmelere;
                // JavaScript değiştiyse sayfa yenilenir (yalnızca yeni belgede etkili).
                if (WebViewFactory.applyPrivacyRuntime(it, prefs) && !tab.isHome) it.reload()
            }
        }
        if (tabs.current?.isHome == true) binding.homeView.refresh(db)
        refreshChromeNow()
    }

    override fun onPause() {
        super.onPause()
        tabs.onPause()
        tabs.saveSession()
        adblock.flushCounters()
    }

    override fun onStop() {
        super.onStop()
        pdfPane?.setPaused(true)
        networkReturn?.stop()
        // Uygulama tam olarak arka planda: süreç görev listesinde göründüğünde
        // sistem her an öldürebilir. Ses (radyo/video) çalıyor olabileceği için
        // hafif bir foreground bildirim ile süreç canlı tutulur. Kullanıcı
        // bildirimdeki "Durdur" düğmesiyle her an sonlandırabilir.
        // onPause değil onStop kullanılıyor: kısa süreli odak kayıpları
        // (alert dialog, izin sorusu) ile bildirim havalanmasın.
        //
        // Bildirim koşulsuz gösterilmiyor: hiç ses çalmayan bir sayfadan
        // çıkıldığında "Orbit ses çalıyor" demek yanlıştı. Süreci ancak
        // sayfa duyulabilir bir medya çaldığını bildirdiğinde canlı tutuyoruz.
        foreground = false
        // Arka planda oluşturucu yeniden başlatılmaz: bekleyen gecikmeli
        // yükleme öne gelince yapılır.
        recoveryTab?.let {
            it.reloadOnForeground = true
            cancelRecovery()
        }
        val audio = !isFinishing && MediaPlaybackTracker.isAudioPlaying(this)
        if (!isFinishing) {
            // Oluşturucu arka planda ölürse sayfa buradan geri gelir.
            tabs.current?.let { tabs.saveGoodState(it) }
        }
        if (audio) {
            startMediaService()
        } else if (!isFinishing && !isChangingConfigurations) {
            // Ses yoksa arka plandaki sayfanın çalışmasına gerek yok.
            tabs.pauseForBackground()
        }
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        pdfPane?.setPaused(false)
        recoveryHandler.removeCallbacks(backgroundPause)
        // Uygulama ön plana dönünce keepalive gereksiz — bildirim susar.
        MediaKeepAliveService.stop(this)
        if (::tabs.isInitialized) {
            tabs.resumeFromBackground()
            resumeCrashedTab()
        }
    }

    /**
     * Oluşturucusu arka plandayken ölen geçerli sekme şimdi yüklenir.
     *
     * Karar bayrağa değil duruma dayanır: seçili sekmenin canlı WebView'i
     * yoksa ve yüklenmeyi bekleyen bir sayfası varsa ([TabManager.isDormant])
     * yükleme planlanır. Tek istisna döngü koruması: sekme ön planda kısa
     * süre önce ikinci kez öldüyse ve bayrak yoksa "yenile'ye dokun"
     * durumunda kalır.
     */
    private fun resumeCrashedTab() {
        val tab = tabs.current ?: return
        if (!tabs.isDormant(tab)) {
            // Zaten canlı (ör. kullanıcı yeniledi) ya da boş başlangıç sekmesi.
            tab.reloadOnForeground = false
            return
        }
        if (recoveryTab === tab) return
        val sinceGone = android.os.SystemClock.elapsedRealtime() - tab.rendererGoneAt
        if (!tab.reloadOnForeground && sinceGone < RENDERER_RETRY_WINDOW_MS) return
        // İlk kare çizilsin, bellek de toparlanmışsa hemen yüklensin.
        scheduleRecovery(tab, RENDERER_RESUME_DELAY_MS)
        toast(rendererGoneText(tab, reloading = true))
        // Boş sayfadaki durum yazısı "yükleniyor"a döner.
        refreshChrome()
    }

    /**
     * recreate() (gece modu, adres çubuğu konumu) ve sistemin arka plandaki
     * süreci bellek yüzünden öldürmesi için sekme listesi pakete yazılır.
     *
     * Gizli sekmeler yalnızca bu pakette taşınır: paket sistem sürecinin
     * belleğinde durur, diske yazılmaz ve görev kapatılınca atılır. Gizli
     * oturumun çerez/depolaması yine de korunmaz (onDestroy → closeAll
     * profili temizler); sekme adresi yeni, boş bir gizli profilde açılır.
     *
     * Liste Binder sınırına (≈1 MB, pakette metin iki bayt/karakter) göre
     * çok büyükse pakete yalnızca "diskten yükle" işareti konur; o zaman
     * gizli sekmeler geri gelmez.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::tabs.isInitialized) return
        pdfPane?.savePosition()
        tabs.saveSession()
        val json = tabs.sessionJson(includeIncognito = true)
        if (json != null && json.length <= MAX_STATE_SESSION_CHARS) {
            outState.putString(STATE_TABS, json)
        } else {
            outState.putBoolean(STATE_TABS_ON_DISK, true)
        }
    }

    /** [onSaveInstanceState]'in yazdığı sekmeleri açar; paket boşsa false. */
    private fun restoreInstanceTabs(state: Bundle): Boolean {
        val json = state.getString(STATE_TABS)
        if (json != null) return tabs.restoreSession(json)
        if (state.getBoolean(STATE_TABS_ON_DISK, false)) return tabs.restoreSession()
        return false
    }

    override fun onDestroy() {
        authDialog?.dismiss()
        sslSheet?.dismiss()
        appSheet?.dismiss()
        stopWaitingPdf()
        networkReturn?.stop()
        pdfPane?.release()
        // Yeniden kurulan etkinlik inmiş kopyaları kullanır; çıkışta silinirler.
        tabs.tabs.forEach { if (isFinishing) it.pdf?.discard() else it.pdf?.cancelFetch() }
        binding.root.removeCallbacks(backLongPress)
        // Oluşturucu kurtarma ve kaydırma gecikmeleri etkinliği tutmasın.
        recoveryTab = null
        recoveryHandler.removeCallbacksAndMessages(null)
        MediaPlaybackTracker.clearListener(mediaStateListener)
        AppVisibility.removeListener(appVisibilityListener)
        adblock.removeListener(engineListener)
        db.removeBookmarksListener(bookmarksListener)
        if (prefs.clearOnExit && isFinishing) BrowsingData.clear(this)
        // Kullanıcı tarayıcıdan çıktı ve geri yükleme kapalı: diskteki son
        // oturum artık okunmayacak, adresler orada kalmasın.
        if (isFinishing && !isChangingConfigurations && !prefs.restoreTabs) {
            prefs.savedSession = ""
        }
        tabs.closeAll()
        super.onDestroy()
    }

    private fun setupSystemBars() {
        val isNight = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !isNight
        controller.isAppearanceLightNavigationBars = !isNight

        // The page area sits below the status bar / camera cutout; the bottom
        // omnibox bar sits above the navigation bar and the keyboard.
        // Tam ekran (video) sırasında sistem çubuklarının gizlenmesi insetleri
        // sıfırlar; o an layout'u değiştirirsek WebView yeniden düzenlenir ve
        // sayfa en üste atlar — bu yüzden tam ekranda padding dondurulur.
        val bottomSidePadding = resources.getDimensionPixelSize(R.dimen.bottom_bar_side_padding)
        // Pencere zemini (overdraw için) kaldırıldığından ve Android 15+
        // çubuk renklerini artık uygulamadığından, çubukların arkası burada
        // boyanır: yalnızca kenar şeritleri, eski `statusBarColor` /
        // `navigationBarColor` renkleriyle. Alt çubuklu düzende gezinme
        // şeridini ve yan boşlukları alt kabın kendi zemini kaplar.
        val surface = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurface)
        val barColor = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurfaceContainer)
        // onResume her dönüşte burayı yeniden çağırır; insetler değişmediyse
        // sistem onları yeniden göndermez. Yeni (boş) bir şerit konursa durum
        // çubuğunun arkası siyah kalıyor ve koyu simgeler görünmez oluyordu
        // (Ayarlar'dan geri dönüş): mevcut şerit korunur, insetler istenir.
        val bands = binding.browserRoot.background as? SystemBars.BandDrawable
            ?: SystemBars.BandDrawable(topColor = surface, sideColor = surface, bottomColor = barColor)
                .also { binding.browserRoot.background = it }
        if (!urlBarOnTop) binding.bottomContainer.setBackgroundColor(barColor)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            if (customView == null) {
                val safe = SystemBars.safeInsets(insets)
                val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
                val top = safe.top
                val bottom = max(safe.bottom, ime.bottom)
                // Yatayda kamera deliği ya da 3 düğmeli gezinme çubuğu yanda
                // durur: sayfa ve çubuklar onların altına girmesin.
                val left = safe.left
                val right = safe.right
                if (urlBarOnTop) {
                    // Üst çubuklu düzen (klasik): adres çubuğu durum çubuğunun
                    // altına oturur; alt navigasyon/klavye boşluğu tüm kökten
                    // uygulanır ki webContainer klavye açılınca daralsın.
                    binding.browserRoot.setPadding(left, top, right, bottom)
                    bands.setBands(left, top, right, bottom)
                    binding.bottomContainer.updatePadding(left = 0, right = 0, bottom = 0)
                } else {
                    // Alt çubuklu düzen (varsayılan telefon): sayfa alanı durum
                    // çubuğunun altında başlar; alt çubuk navigasyon çubuğu,
                    // klavye ve kesim boşluğunu üstlenir.
                    binding.browserRoot.setPadding(left, top, right, 0)
                    bands.setBands(left, top, right, 0)
                    binding.bottomContainer.updatePadding(
                        left = bottomSidePadding,
                        right = bottomSidePadding,
                        bottom = bottom
                    )
                }
            }
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Uygulamadan her çıkışta gelir, bellek baskısı değildir. Eşiklerin
        // sayısal sırası yüzünden "bellek az" sayılınca Ana ekrana gidip
        // dönmek bütün arka plan sekmelerini uyutuyor, sekme değiştirince
        // sayfa yeniden yükleniyor ve yarım form siliniyordu. Yalnızca
        // motorun boş sayfaları geri verilir.
        if (level == TRIM_MEMORY_UI_HIDDEN) {
            adblock.releaseFreeMemory()
            return
        }
        // Sistem bellek istediğinde arka plan sekmeleri hemen uyutulur;
        // kritik baskıda uyuyanların geçmiş paketleri de atılır.
        val critical = level >= TRIM_MEMORY_COMPLETE || level == TRIM_MEMORY_RUNNING_CRITICAL
        if (level >= TRIM_MEMORY_RUNNING_LOW) tabs.trimMemory(critical)
        // Favicon önbelleği (1–4 MB) diskten yeniden doldurulabilir.
        if (level >= TRIM_MEMORY_RUNNING_LOW) FaviconStore.trimMemory()
        // Son çare: arka plandayız ve sistem bir sonraki adımda süreci
        // öldürecek. Oluşturucu bağı bırakılır ki önce o ölsün, sekmeler ve
        // oturum kalsın; sayfa öne gelince yeniden yüklenir. Bunun dışında
        // bağ Via/2.7 gibi hep korunur (bkz. applyRendererPriority).
        // Sistem COMPLETE'i ön plandaki sürece göndermez, ama son etkinliğin
        // onStop'undan önce gönderebilir: bayrak yine açılır, bağ uygulama
        // görünmez olunca bırakılır (applyRendererPriority ve görünürlük
        // dinleyicisi).
        if (level >= TRIM_MEMORY_COMPLETE && !WebViewFactory.rendererLastResort) {
            WebViewFactory.rendererLastResort = true
            tabs.updateRendererPriority()
        }
        // Sekme geçişi yer tutucuları (en fazla 2 × ~0,6 MB) orta/yüksek
        // baskıda bırakılır; yoksa geçiş eski davranışla (boş kap) olur.
        if (level >= TRIM_MEMORY_MODERATE || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            tabs.dropSnapshots()
        }
        // Süreç öldürülmenin eşiğindeyse istek kararı önbelleği de bırakılır;
        // içerik sonraki sayfada zaten yeniden dolar.
        if (level >= TRIM_MEMORY_COMPLETE || level == TRIM_MEMORY_RUNNING_CRITICAL) {
            adblock.decisions.clear()
        }
        if (level >= TRIM_MEMORY_RUNNING_LOW) adblock.releaseFreeMemory()
    }

    // ---------------------------------------------------------------------- arayüz

    private var isProgrammaticTextChange = false

    private fun setupUrlBar() {
        suggestions = SuggestionAdapter(onClick = ::openSuggestion, onFill = { text ->
            binding.urlBar.setText(text)
            binding.urlBar.setSelection(binding.urlBar.length())
        })
        binding.suggestions.layoutManager = LinearLayoutManager(this)
        binding.suggestions.adapter = suggestions

        binding.urlBar.setOnEditorActionListener { v, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                event?.keyCode == KeyEvent.KEYCODE_ENTER
            ) {
                load(UrlUtils.normalizeOrSearch(v.text.toString(), prefs.searchEngine))
                hideKeyboard()
                hideSuggestions()
                true
            } else false
        }

        // Kilit simgesine dokunmak site bilgilerini açar; adres çubuğu odak almaz.
        binding.urlBar.setOnTouchListener { v, e ->
            val icon = securityIconShown
            if (icon == null || binding.urlBar.hasFocus()) return@setOnTouchListener false
            val zone = v.paddingStart + binding.urlBar.compoundDrawablePadding + (30 * resources.displayMetrics.density).toInt()
            val inZone = if (v.layoutDirection == View.LAYOUT_DIRECTION_RTL) e.x > v.width - zone else e.x < zone
            if (!inZone) return@setOnTouchListener false
            if (e.action == android.view.MotionEvent.ACTION_UP) showSiteInfo()
            true
        }
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            binding.urlBar.customInsertionActionModeCallback = pasteAndGo
            binding.urlBar.customSelectionActionModeCallback = pasteAndGo
        }
        binding.urlBar.setOnFocusChangeListener { _, hasFocus ->
            updateSecurityIndicator(tabs.current, tabs.current?.showsHome != false)
            if (hasFocus) {
                isProgrammaticTextChange = true
                val focusedTab = tabs.current
                // Başlangıç ekranında eski sekmenin URL'si asla doldurulmaz;
                // odak yarışı kapanan sekmeyi okusa bile metin boş kalır.
                // Henüz onPageStarted ateşlemedi ama yeni sekme yönlendirme
                // için açıldıysa `displayUrl()` bekleyen adresi verir —
                // odak alındığında eski sekmenin URL'si düşmesin.
                binding.urlBar.setText(
                    if (focusedTab != null && !focusedTab.showsHome) focusedTab.shownUrl else ""
                )
                binding.urlBar.selectAll()
                isProgrammaticTextChange = false
                showClipSuggestion()
            } else {
                hideSuggestions()
                refreshChrome()
            }
        }

        binding.urlBar.doAfterTextChanged { text ->
            if (!binding.urlBar.hasFocus() || isProgrammaticTextChange) return@doAfterTextChanged
            val query = text?.toString().orEmpty()
            val currentUrl = tabs.current?.let { it.pdf?.url ?: it.pageUrl }.orEmpty()
            binding.urlBar.removeCallbacks(suggestRunnable)
            if (clipRowShown) hideSuggestions()
            if (query.length < 2 || query == currentUrl) {
                hideSuggestions()
            } else {
                // Her tuş vuruşunda veritabanı + ağ sorgusu yerine kısa bir
                // duraksama beklenir; hızlı yazarken ara sorgular hiç doğmaz.
                ++suggestToken
                binding.urlBar.postDelayed(suggestRunnable, SUGGEST_DEBOUNCE_MS)
            }
        }

        binding.reloadButton.setOnClickListener {
            tabs.current?.pdf?.let { pdf ->
                // İndirilmiş dosya cihazdan baştan açılır, sitedeki yeniden alınır.
                dropPdfPane()
                if (pdf.temporary) pdf.discard()
                refreshChromeNow()
                return@setOnClickListener
            }
            val web = tabs.current?.webView
            if (web == null) {
                // Oluşturucusu ölmüş ve otomatik yeniden yüklenmemiş sekme.
                tabs.current?.let { tabs.select(it) }
                refreshChromeNow()
                return@setOnClickListener
            }
            // Yüklenirken düğme durdur işlevi görür; asılı kalan yüklemeler
            // böylece iptal edilebilir.
            if (isLoading) {
                web.stopLoading()
                isLoading = false
                refreshChromeNow()
            } else {
                tabs.current?.let {
                    it.autoRetriedUrl = null
                    tabs.reload(it)
                }
            }
        }
    }

    /** Adres çubuğunun uzun basma menüsüne "Yapıştır ve git" ekler. */
    private val pasteAndGo = object : android.view.ActionMode.Callback {
        private val clipboard
            get() = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager

        override fun onCreateActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean {
            // Yalnızca tür okunur; içerik okunsaydı Android 12+ her seferinde uyarırdı.
            if (clipboard?.primaryClipDescription?.hasMimeType("text/*") == true) {
                menu.add(0, R.id.paste_and_go, 1, R.string.paste_and_go)
            }
            return true
        }

        override fun onPrepareActionMode(mode: android.view.ActionMode, menu: android.view.Menu) = false

        override fun onActionItemClicked(mode: android.view.ActionMode, item: android.view.MenuItem): Boolean {
            if (item.itemId != R.id.paste_and_go) return false
            val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString()?.trim().orEmpty()
            mode.finish()
            // Kopyalatılan betik açık sayfada çalıştırılmasın (self-XSS).
            if (text.isNotEmpty() && !text.startsWith("javascript:", ignoreCase = true)) {
                load(UrlUtils.normalizeOrSearch(text, prefs.searchEngine))
            }
            return true
        }

        override fun onDestroyActionMode(mode: android.view.ActionMode) = Unit
    }

    private fun requestSuggestions() {
        if (!binding.urlBar.hasFocus() || isFinishing) return
        val query = binding.urlBar.text?.toString().orEmpty()
        if (query.length < 2) return
        val token = ++suggestToken
        // Gizli sekmede tuş vuruşları arama motoruna gönderilmez.
        val showOnline = prefs.searchSuggestions && tabs.current?.incognito != true
        db.suggestWithOnlineAsync(query, showOnline, prefs.searchEngine) { local, online ->
            if (token != suggestToken || !binding.urlBar.hasFocus()) return@suggestWithOnlineAsync
            showSuggestions(buildSuggestions(query, local, online))
        }
    }

    /** Sıra: açık sekmeler, yer imleri ve geçmiş, çevrimiçi öneriler. */
    private fun buildSuggestions(
        query: String,
        local: List<BrowserDb.Match>,
        online: List<BrowserDb.Entry>
    ): List<Suggestion> {
        val current = tabs.current
        val incognito = current?.incognito == true
        // Gizli ve normal sekmeler birbirine hiç gösterilmez.
        val open = tabs.tabs.asSequence()
            .filter { it !== current && it.incognito == incognito && !it.showsHome }
            .filter { it.shownTitle.contains(query, true) || it.shownUrl.contains(query, true) }
            .take(MAX_TAB_SUGGESTIONS)
            .toList()
        val out = ArrayList<Suggestion>(MAX_SUGGESTIONS)
        open.mapTo(out) {
            Suggestion(
                Suggestion.Type.TAB, UrlUtils.titleOrHost(it.shownTitle, it.shownUrl),
                subtitle = getString(R.string.switch_to_tab, UrlUtils.forDisplay(it.shownUrl)), tab = it
            )
        }
        val openUrls = open.mapTo(HashSet()) { it.shownUrl }
        val rows = local.filter { it.entry.url !in openUrls }
        rows.mapTo(out) {
            val url = it.entry.url
            Suggestion(
                if (it.bookmark) Suggestion.Type.BOOKMARK else Suggestion.Type.HISTORY,
                UrlUtils.titleOrHost(it.entry.title, url), url, UrlUtils.forDisplay(url), fill = url
            )
        }
        for (entry in online) {
            if (out.size >= MAX_SUGGESTIONS) break
            if (rows.any { it.entry.title.equals(entry.title, ignoreCase = true) }) continue
            out.add(Suggestion(Suggestion.Type.SEARCH, entry.title, entry.url, fill = entry.title))
        }
        return out
    }

    private fun showSuggestions(items: List<Suggestion>) {
        suggestions.submit(items)
        binding.suggestions.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        bookmarksBar?.covered = items.isNotEmpty()
    }

    private fun openSuggestion(item: Suggestion) {
        when (item.type) {
            Suggestion.Type.TAB -> {
                val tab = item.tab?.takeIf { it in tabs.tabs } ?: return
                hideKeyboard()
                hideSuggestions()
                tabs.select(tab)
                refreshChromeNow()
            }
            Suggestion.Type.CLIP_LINK, Suggestion.Type.CLIP_TEXT -> openClipboard()
            else -> load(item.url)
        }
    }

    /**
     * Odakta panodaki bağlantı ya da metin için tek satır. Yalnızca türe
     * bakılır: içerik okunsaydı Android 12+ her odakta uyarı gösterirdi.
     */
    private fun showClipSuggestion() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
        val description = try {
            clipboard.primaryClipDescription
        } catch (_: RuntimeException) {
            null
        } ?: return
        if (!description.hasMimeType("text/*")) return
        // Parola yöneticilerinin "hassas" işaretlediği içerik önerilmez.
        if (android.os.Build.VERSION.SDK_INT >= 24 &&
            description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true
        ) return
        val link = description.hasMimeType("text/uri-list") ||
            android.os.Build.VERSION.SDK_INT >= 31 &&
            description.classificationStatus == android.content.ClipDescription.CLASSIFICATION_COMPLETE &&
            description.getConfidenceScore(android.view.textclassifier.TextClassifier.TYPE_URL) > 0.5f
        showSuggestions(
            listOf(
                if (link) Suggestion(Suggestion.Type.CLIP_LINK, getString(R.string.link_you_copied))
                else Suggestion(Suggestion.Type.CLIP_TEXT, getString(R.string.text_you_copied))
            )
        )
        clipRowShown = true
    }

    private fun openClipboard() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        // `coerceToText` content: adresini açıp okurdu; yalnız düz metin ya da adres alınır.
        val item = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        val text = (item?.text ?: item?.uri)?.toString()?.trim().orEmpty()
        // Araya boşluk/denetim karakteri sokulmuş şema da yakalanır.
        val bare = text.filterNot { it.isWhitespace() || it.isISOControl() }
        if (text.isEmpty() || BLOCKED_CLIP_SCHEMES.any { bare.startsWith(it, ignoreCase = true) }) {
            hideSuggestions()
            toast(getString(R.string.clipboard_not_opened))
            return
        }
        load(UrlUtils.normalizeOrSearch(text, prefs.searchEngine))
    }

    /** Geri/ileri düğmeleri çubukta mı (tablet genişliği), yoksa menüde mi (telefon)? */
    private val navButtonsInBar: Boolean
        get() = resources.configuration.smallestScreenWidthDp >= Prefs.TABLET_SW_THRESHOLD_DP

    private fun setupNavBar() {
        if (navButtonsInBar) {
            binding.navBack.visibility = View.VISIBLE
            binding.navForward.visibility = View.VISIBLE
            binding.navBack.setOnClickListener { goBack() }
            binding.navForward.setOnClickListener { goForward() }
            binding.navBack.setOnLongClickListener { showTabHistory(forward = false) }
            binding.navForward.setOnLongClickListener { showTabHistory(forward = true) }
        }
        binding.navHome.setOnClickListener { load(Prefs.HOME_URL) }
        binding.navTabs.setOnClickListener { showTabs() }
        binding.navTabs.setOnLongClickListener { showTabsMenu(it); true }
        binding.navMenu.setOnClickListener { showMenu() }
    }

    /**
     * Tablette (kısa kenar >= 600dp, adres çubuğu üstte) Samsung Internet
     * gibi adres çubuğunun üstünde sekme şeridi gösterilir; düğmeler
     * [arrangeTabletBar] ile yeniden dizilir.
     */
    private fun setupTabStrip() {
        if (!urlBarOnTop ||
            resources.configuration.smallestScreenWidthDp < Prefs.TABLET_SW_THRESHOLD_DP
        ) return
        val top = ActivityMainTopBinding.bind(binding.root)
        top.tabStrip.visibility = View.VISIBLE
        // Gölge çubuk yerine şerit + çubuk bloğunun altına düşer; yoksa
        // çubuğun üst gölgesi seçili sekmeyle çubuk arasına çizgi çeker.
        val density = resources.displayMetrics.density
        binding.bottomBar.elevation = 0f
        binding.bottomContainer.outlineProvider = android.view.ViewOutlineProvider.BOUNDS
        binding.bottomContainer.elevation = 4 * density

        tabStrip = TabStrip(
            strip = top.tabStrip,
            list = top.tabStripList,
            newButton = top.tabStripNew,
            onSelect = { tab ->
                hideKeyboard()
                hideSuggestions()
                tabs.select(tab)
                refreshChromeNow()
            },
            onClose = { tab ->
                tabs.close(tab)
                refreshChromeNow()
            }
        )
        top.tabStripNew.setOnClickListener { openNewTab(incognito = false) }
        top.tabStripNew.setOnLongClickListener {
            openNewTab(incognito = true)
            toast(getString(R.string.incognito_tab))
            true
        }
        arrangeTabletBar(top)
        setupBookmarksBar(top)
    }

    /** Adres çubuğunun altındaki yer imleri; ilk okumayı `onResume` başlatır. */
    private fun setupBookmarksBar(top: ActivityMainTopBinding) {
        bookmarksBar = BookmarksBar(top.bookmarksBar, db, prefs, object : BookmarksBar.Actions {
            override val inPrivateTab get() = tabs.current?.incognito == true
            override fun open(entry: BrowserDb.Entry) = load(entry.url)
            override fun openInNewTab(entry: BrowserDb.Entry) =
                openBackground(entry.url, entry.title, tabs.current)
            override fun openInPrivateTab(entry: BrowserDb.Entry) =
                openForeground(entry.url, incognito = true, parent = tabs.current)
            override fun delete(entry: BrowserDb.Entry) {
                db.removeBookmark(entry.url)
                toast(getString(R.string.bookmark_removed))
            }
            override fun showAll() = openList(ListActivity.MODE_BOOKMARKS)
            override fun onHidden() = com.google.android.material.snackbar.Snackbar.make(
                binding.root, R.string.bookmarks_bar_hidden,
                com.google.android.material.snackbar.Snackbar.LENGTH_LONG
            ).show()
        })
        db.addBookmarksListener(bookmarksListener)
    }

    /**
     * Tablet düzeni, eski AOSP tarayıcısındaki gibi:
     *   şerit:  [sekmeler] [+] ............ [⋮]
     *   çubuk:  ← → ↻ ⌂ [adres] [yer imi] [yer imleri]
     * Sekmeler düğmesi gizlenir (sekmeler şeritte görünür; gizli sekme
     * + düğmesine uzun basarak ya da menüden açılır).
     */
    private fun arrangeTabletBar(top: ActivityMainTopBinding) {
        val density = resources.displayMetrics.density
        // ⋮ şeridin sağ ucuna; aradaki boşluk esner.
        (binding.navMenu.parent as android.view.ViewGroup).removeView(binding.navMenu)
        top.tabStrip.addView(View(this), android.widget.LinearLayout.LayoutParams(0, 1, 1f))
        top.tabStrip.addView(
            binding.navMenu,
            android.widget.LinearLayout.LayoutParams((40 * density).toInt(), (40 * density).toInt()).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
        )
        binding.navMenu.setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
        tabStrip?.trailing = binding.navMenu
        // Yenile geri/ilerinin hemen yanına.
        val bar = binding.bottomBar
        bar.removeView(binding.reloadButton)
        bar.addView(binding.reloadButton, bar.indexOfChild(binding.navForward) + 1)
        // Sekmeler düğmesi yerine yer imi düğmeleri.
        top.navTabsFrame.visibility = View.GONE
        top.navBookmark.visibility = View.VISIBLE
        top.navBookmarks.visibility = View.VISIBLE
        top.navBookmark.setOnClickListener { toggleBookmark() }
        top.navBookmarks.setOnClickListener { openList(ListActivity.MODE_BOOKMARKS) }
        barBookmark = top.navBookmark
    }

    /** Geçerli sayfayı yer imlerine ekler ya da çıkarır. */
    private fun toggleBookmark() {
        val tab = tabs.current ?: return
        val url = tab.pageUrl
        if (url.isEmpty() || tab.isHome || tab.pdf != null) return
        // Ekleme/silme veritabanında arka planda yapılır; düğme hemen okursa
        // eski durumu görür. Bu yüzden yeni durum doğrudan uygulanır.
        val marked = !db.isBookmarked(url)
        if (marked) {
            db.addBookmark(url, tab.title)
            toast(getString(R.string.bookmark_added))
        } else {
            db.removeBookmark(url)
            toast(getString(R.string.bookmark_removed))
        }
        barBookmarkUrl = url
        applyBarBookmark(marked, enabled = true)
    }

    /** Tablet çubuğundaki yer imi düğmesi; veritabanına yalnız adres değişince bakar. */
    private fun updateBarBookmark(tab: Tab?, home: Boolean) {
        if (barBookmark == null) return
        val url = if (home) "" else tab?.pageUrl.orEmpty()
        if (url == barBookmarkUrl) return
        barBookmarkUrl = url
        applyBarBookmark(url.isNotEmpty() && db.isBookmarked(url), enabled = url.isNotEmpty())
    }

    private fun applyBarBookmark(marked: Boolean, enabled: Boolean) {
        val button = barBookmark ?: return
        button.setImageResource(if (marked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark)
        button.imageTintList = android.content.res.ColorStateList.valueOf(
            com.google.android.material.color.MaterialColors.getColor(
                button,
                if (marked) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurface
            )
        )
        button.contentDescription = getString(if (marked) R.string.remove_bookmark else R.string.add_bookmark)
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.38f
    }

    private fun openNewTab(incognito: Boolean) {
        hideKeyboard()
        hideSuggestions()
        tabs.newTab(Prefs.HOME_URL, incognito)
        refreshChromeNow()
    }

    private fun setupHome() {
        binding.homeView.onShortcutClick = { url -> load(url) }
        binding.homeView.onShortcutLongClick = { entry, pinned -> showShortcutOptions(entry, pinned) }
        binding.homeView.onAddShortcut = { showShortcutEditor(null) }
        binding.homeView.onQrClick = { scanQr() }
        binding.homeView.onSearchBoxClick = {
            binding.urlBar.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(binding.urlBar, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun setupBackHandling() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> onHideCustomView()
                    findBarOpen -> closeFindBar()
                    binding.suggestions.visibility == View.VISIBLE -> {
                        hideSuggestions()
                        binding.urlBar.clearFocus()
                    }
                    tabs.current?.pdf != null -> goBack()
                    // Asılı kalan bir yükleme varsa "geri" önce yüklemeyi
                    // durdurur; ikinci "geri" gezinir.
                    isLoading -> {
                        tabs.current?.webView?.stopLoading()
                        isLoading = false
                        refreshChromeNow()
                    }
                    // Oluşturucusu ölmüş (ya da uyutulmuş) sekmenin WebView'i
                    // yok, `canGoBack` okunamıyor: "geri" eskiden sekmeyi
                    // kapatıyor ya da uygulamadan çıkıyordu. Sayfa hemen
                    // yüklenir; geçmiş geri geldikten sonra "geri" normal çalışır.
                    tabs.current?.let { tabs.isDormant(it) } == true ->
                        loadDormantTab(tabs.current ?: return)
                    tabs.current?.sslError != null || tabs.current?.webView?.canGoBack() == true -> goBack()
                    else -> leaveTabRoot()
                }
            }
        })
    }

    /** Geçmişin başında "geri": sekmenin nereden açıldığına göre davranır. */
    private fun leaveTabRoot() {
        val tab = tabs.current ?: return finish()
        when {
            // Bağlantıyı açan uygulamaya dönülür; öbür sekmeler açık kalır.
            tab.fromExternal && tabs.size > 1 -> {
                tabs.close(tab)
                refreshChromeNow()
                moveTaskToBack(true)
            }
            tab.parent != null -> {
                tabs.close(tab)
                refreshChromeNow()
            }
            !tab.isHome && tab.startedAtHome -> showHome(tab)
            tabs.size > 1 -> {
                tabs.close(tab)
                refreshChromeNow()
            }
            else -> finish()
        }
    }

    private fun showHome(tab: Tab) {
        hideKeyboard()
        hideSuggestions()
        isLoading = false
        tabs.resetToHome(tab)
        refreshChromeNow()
    }

    private fun goBack() {
        val tab = tabs.current ?: return
        tab.pdf?.let { return if (it.ownsTab) leaveTabRoot() else closePdf(tab) }
        val web = tab.webView ?: return
        when {
            tab.sslError != null -> leaveSslError(tab)
            web.canGoBack() -> navigateHistory(-1)
            tab.parent != null -> {
                tabs.close(tab)
                refreshChromeNow()
            }
            !tab.isHome -> showHome(tab)
        }
    }

    /** PDF kapanır, altındaki sayfa (ya da başlangıç ekranı) bıraktığı gibi görünür. */
    private fun closePdf(tab: Tab) {
        hideKeyboard()
        hideSuggestions()
        tab.pdf = null
        refreshChromeNow()
    }

    private fun goForward() {
        if (tabs.current?.pdf == null && tabs.current?.webView?.canGoForward() == true) navigateHistory(1)
    }

    /**
     * Başlangıç ekranı geçmişte "about:blank" olarak durur. Oraya geri/ileri
     * gidince `isHome` kendiliğinden güncellenmez; yoksa boş beyaz sayfa
     * kalırdı. Hedef kayıt önceden okunup işaretlenir.
     */
    private fun navigateHistory(delta: Int) {
        val tab = tabs.current ?: return
        val web = tab.webView ?: return
        hideKeyboard()
        hideSuggestions()
        val list = web.copyBackForwardList()
        val target = list.getItemAtIndex(list.currentIndex + delta) ?: return
        tab.loadError?.stale = true
        if (target.url == "about:blank") {
            tab.isHome = true
            tab.pageUrl = ""
        }
        web.goBackOrForward(delta)
        refreshChrome()
    }

    /**
     * Geri/ileri düğmesine uzun basınca sekmenin geçmişi: en yakın sayfa üstte.
     * @return gösterilecek kayıt varsa true
     */
    private fun showTabHistory(forward: Boolean): Boolean {
        val tab = tabs.current ?: return false
        // PDF'te gezinme geçmişi yoktur; "geri" altındaki sayfaya döner.
        if (tab.pdf != null) return false
        val web = tab.webView ?: return false
        val list = web.copyBackForwardList()
        val now = list.currentIndex
        val indexes = (if (forward) now + 1 until list.size else now - 1 downTo 0).take(MAX_TAB_HISTORY)
        if (indexes.isEmpty()) return false
        hideKeyboard()
        hideSuggestions()
        val items = indexes.mapNotNull { i ->
            val entry = list.getItemAtIndex(i) ?: return@mapNotNull null
            val home = entry.url == "about:blank"
            MenuSheet.Item(
                i - now,
                if (home) R.drawable.ic_home else R.drawable.ic_globe,
                if (home) getString(R.string.home) else UrlUtils.titleOrHost(entry.title, entry.url)
            )
        } + MenuSheet.Item(ID_FULL_HISTORY, R.drawable.ic_history, getString(R.string.show_full_history))
        MenuSheet(this).show(items) { delta ->
            if (delta == ID_FULL_HISTORY) {
                openList(ListActivity.MODE_HISTORY)
                return@show
            }
            // Sayfa bu arada gezindiyse uzaklıklar artık başka kaydı gösterir.
            if (tabs.current === tab && tab.webView === web &&
                web.copyBackForwardList().currentIndex == now
            ) navigateHistory(delta)
        }
        return true
    }

    /**
     * Sistem "geri" düğmesine uzun basma (üç düğmeli gezinme). `onKeyLongPress`
     * bazı sürümlerde gelmediği için süre burada ölçülür. Hareketle gezinmede
     * tuş olayı yoktur; orada menüdeki geri düğmesine uzun basılır.
     */
    private var backLongPressed = false
    private val backLongPress = Runnable {
        if (!isFinishing && customView == null && !findBarOpen) {
            backLongPressed = showTabHistory(forward = false)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0) {
            backLongPressed = false
            binding.root.removeCallbacks(backLongPress)
            binding.root.postDelayed(
                backLongPress, android.view.ViewConfiguration.getLongPressTimeout().toLong()
            )
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            binding.root.removeCallbacks(backLongPress)
            if (backLongPressed) {
                backLongPressed = false
                return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private var appliedCanBack: Boolean? = null
    private var appliedCanForward: Boolean? = null

    /** Çubuktaki geri/ileri düğmelerini soluklaştırır; yalnızca durum değişince dokunur. */
    private fun updateNavButtons(tab: Tab?, home: Boolean) {
        if (!navButtonsInBar) return
        val web = tab?.webView
        // Geri: geçmiş varsa geçmişe; yoksa ve sayfadaysa başlangıç ekranına.
        val pdf = tab?.pdf != null
        val canBack = pdf || web != null && (web.canGoBack() || !home)
        val canForward = !pdf && web?.canGoForward() == true
        if (appliedCanBack != canBack) {
            appliedCanBack = canBack
            binding.navBack.isEnabled = canBack
            binding.navBack.alpha = if (canBack) 1f else 0.38f
        }
        if (appliedCanForward != canForward) {
            appliedCanForward = canForward
            binding.navForward.isEnabled = canForward
            binding.navForward.alpha = if (canForward) 1f else 0.38f
        }
    }

    private fun hideSuggestions() {
        suggestToken++
        clipRowShown = false
        binding.urlBar.removeCallbacks(suggestRunnable)
        if (binding.suggestions.visibility != View.GONE) {
            binding.suggestions.visibility = View.GONE
            // Satırlar kapanan sekmeleri bellekte tutmasın.
            suggestions.submit(emptyList())
        }
        bookmarksBar?.covered = false
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.urlBar.windowToken, 0)
        releaseUrlBarFocus()
    }

    /**
     * Adres çubuğundaki odağı bırakır. Yalnız `clearFocus()` yetmiyor: çubuk
     * penceredeki tek odaklanabilir görünüm olabildiği için sistem odağı anında
     * ona geri veriyor ve imleç yanıp sönmeye devam ediyordu. Odak, sayfa
     * alanına (odaklanabilir yapılmış `webContainer`) taşınıyor.
     */
    private fun releaseUrlBarFocus() {
        if (!binding.urlBar.hasFocus()) return
        binding.urlBar.clearFocus()
        binding.webContainer.requestFocus()
    }

    fun load(url: String) {
        if (url.isBlank()) return
        hideSuggestions()
        hideKeyboard()
        tabs.loadInCurrent(url)
        refreshChromeNow()
    }

    /**
     * Arayüz tazelemesini bir kareye toplar.
     */
    private fun refreshChrome() {
        if (chromePending) return
        chromePending = true
        binding.root.post {
            chromePending = false
            if (!isFinishing) refreshChromeNow()
        }
    }

    /** Adres satırı, gezinme düğmeleri ve başlangıç ekranını eşitler. */
    private fun refreshChromeNow() {
        val tab = tabs.current
        val home = tab?.showsHome == true
        val pdf = tab?.pdf
        updateSearchHint()

        // Sekme değişti mi? URL çubuğunun içeriği o an odaklı olsa bile
        // yeni sekmenin adresine zorla senkronlanır.
        val tabId = tab?.id ?: -1L
        val tabChanged = tabId != urlBarTabId
        urlBarTabId = tabId

        // Sekme değiştiyse adres çubuğu düzenleme kipinde kalmaz: imleç ve
        // klavye kapanır, metin yeni sekmenin adresine döner.
        if (tabChanged) {
            hideSuggestions()
            releaseUrlBarFocus()
            if (findBarOpen) closeFindBar()
        }

        if (home) {
            if (binding.homeView.visibility != View.VISIBLE) {
                binding.homeView.visibility = View.VISIBLE
                // Sekme kapanınca odak urlBar'a kaçmasın; adres çubuğu boş
                // ve odaksız kalır.
                binding.homeView.requestFocus()
            }
            if (!homeShown) {
                homeShown = true
                binding.homeView.refresh(db)
            }
            binding.homeView.setStatus(engineStatusLine())
            val shouldClear = !binding.urlBar.hasFocus() || tabChanged
            if (shouldClear && binding.urlBar.text.isNotEmpty()) {
                isProgrammaticTextChange = true
                binding.urlBar.setText("")
                isProgrammaticTextChange = false
            }
        } else {
            homeShown = false
            if (binding.homeView.visibility != View.GONE) {
                binding.homeView.visibility = View.GONE
            }
            if (!binding.urlBar.hasFocus() || tabChanged) {
                // Web adresi olmayan (blob:) PDF'te dosya adı gösterilir.
                val displayUrl = UrlUtils.forDisplay(tab?.shownUrl).ifEmpty { pdf?.name.orEmpty() }
                if (binding.urlBar.text.toString() != displayUrl) {
                    isProgrammaticTextChange = true
                    binding.urlBar.setText(displayUrl)
                    isProgrammaticTextChange = false
                }
            }
        }

        val countStr = tabs.size.toString()
        if (binding.tabCount.text != countStr) {
            binding.tabCount.text = countStr
        }

        tabStrip?.update(tabs.tabs, tab)

        if (barBookmark != null) {
            // Tablette yenile geri/ilerinin yanında: kaybolursa çubuk kayar,
            // bu yüzden ana sayfada yalnız soluklaşır.
            binding.reloadButton.isEnabled = !home
            binding.reloadButton.alpha = if (home) 0.38f else 1f
        } else {
            val reloadVis = if (home) View.GONE else View.VISIBLE
            if (binding.reloadButton.visibility != reloadVis) {
                binding.reloadButton.visibility = reloadVis
            }
        }
        updateReloadIcon()
        updateNavButtons(tab, home)
        updateBarBookmark(tab, home || pdf != null)
        updateSecurityIndicator(tab, home)
        updateDormantPage(tab, home || pdf != null)
        updateLoadError(tab, home || pdf != null)
        updatePdfPane(tab)
    }

    /** Hata ekranı; ilk hatada kurulur. */
    private var loadErrorView: ViewLoadErrorBinding? = null

    private var networkReturn: NetworkReturn? = null

    /** Geçerli sekmede ekranda duran hata; başlangıç ekranı ya da PDF örtüyorsa yok. */
    private fun shownLoadError(tab: Tab?): LoadError? =
        tab?.takeIf { it.isLive && !it.showsHome && it.pdf == null }?.loadError

    private fun updateLoadError(tab: Tab?, covered: Boolean) {
        val error = if (covered) null else shownLoadError(tab)
        updateNetworkWatch()
        if (error == null) {
            val view = loadErrorView?.root ?: return
            if (view.visibility == View.GONE) return
            // Odak boşa düşerse sistem onu adres çubuğuna verebiliyor.
            if (view.hasFocus()) tab?.webView?.let {
                it.visibility = View.VISIBLE
                it.requestFocus()
            }
            view.visibility = View.GONE
            return
        }
        val view = loadErrorView ?: ViewLoadErrorBinding.inflate(layoutInflater, binding.webContainer, false).also {
            loadErrorView = it
            binding.webContainer.addView(it.root)
            it.loadErrorRetry.setOnClickListener {
                val current = tabs.current ?: return@setOnClickListener
                current.autoRetriedUrl = null
                tabs.reload(current)
            }
        }
        val (title, message) = when (error.kind) {
            LoadError.Kind.OFFLINE -> R.string.load_error_offline to R.string.load_error_offline_message
            LoadError.Kind.NOT_FOUND -> R.string.load_error_not_found to R.string.load_error_not_found_message
            LoadError.Kind.CONNECTION -> R.string.load_error_connection to R.string.load_error_connection_message
            LoadError.Kind.GENERIC -> R.string.load_error_generic to R.string.load_error_generic_message
        }
        view.loadErrorTitle.setText(title)
        view.loadErrorMessage.setText(message)
        view.loadErrorCode.text = error.code
        view.root.visibility = View.VISIBLE
        // Uyanan sekmenin WebView'i ve yer tutucusu sonradan eklenmiş olabilir.
        val container = binding.webContainer
        if (container.getChildAt(container.childCount - 1) !== view.root) view.root.bringToFront()
        // WebView gizlenmeden önce odak buraya alınır.
        if (!binding.urlBar.hasFocus() && !view.root.hasFocus()) view.root.requestFocus()
    }

    /** Ağ yalnızca "bağlantı yok" ekranı görünürken ve etkinlik açıkken izlenir. */
    private fun updateNetworkWatch() {
        val tab = tabs.current
        val error = shownLoadError(tab)
        val wanted = foreground && error != null && error.kind == LoadError.Kind.OFFLINE &&
            !MainFrameUrl.same(tab?.autoRetriedUrl, error.url)
        if (!wanted) {
            networkReturn?.stop()
            return
        }
        val watcher = networkReturn ?: NetworkReturn(this) { reloadAfterNetworkReturn() }.also { networkReturn = it }
        watcher.start()
    }

    private fun reloadAfterNetworkReturn() {
        val tab = tabs.current ?: return
        val error = shownLoadError(tab) ?: return
        if (!foreground) return
        tab.autoRetriedUrl = error.url
        networkReturn?.stop()
        tabs.reload(tab)
    }

    private var pdfPane: com.orbit.browser.pdf.PdfPane? = null

    /**
     * Geçerli sekmenin PDF'ini sayfa alanında gösterir; adres çubuğu ve
     * sekmeler yerinde kalır. Öndeki sekmede PDF yoksa görünüm ve çizim
     * süreci kapanır, konum sekmede saklı kalır.
     */
    private fun updatePdfPane(tab: Tab?) {
        val page = tab?.pdf
        // Alttaki sayfa PDF açıkken çizilmez ve erişilebilirlikte okunmaz.
        val webVisibility = if (page == null && shownLoadError(tab) == null) View.VISIBLE else View.INVISIBLE
        tab?.webView?.let { if (it.visibility != webVisibility) it.visibility = webVisibility }
        val shown = pdfPane
        if (shown?.page !== page) dropPdfPane()
        if (page == null) return
        // Oturumdan geri gelen PDF'in kopyası silinmişse yeniden alınır.
        if (page.temporary && page.request == null) {
            val web = tab.webView as? OrbitWebView
            page.request = com.orbit.browser.pdf.PdfFetch.Request(
                web?.settings?.userAgentString
                    ?: runCatching { android.webkit.WebSettings.getDefaultUserAgent(this) }.getOrNull(),
                web?.cookies ?: if (tab.incognito) null else CookieManager.getInstance(),
                web?.committedUrl
            )
        }
        val pane = pdfPane ?: com.orbit.browser.pdf.PdfPane(this, page) { downloadPdf(page) }.also {
            pdfPane = it
            binding.webContainer.addView(
                it, android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
            if (!foreground) it.setPaused(true)
            if (!binding.urlBar.hasFocus()) it.requestFocus()
        }
        // Uyanan sayfanın yer tutucu görüntüsü sonradan üste eklenmiş olabilir.
        val container = binding.webContainer
        if (container.getChildAt(container.childCount - 1) !== pane) pane.bringToFront()
    }

    private fun dropPdfPane() {
        val pane = pdfPane ?: return
        pdfPane = null
        pane.release()
        binding.webContainer.removeView(pane)
    }

    /** Yükleme sırasında düğme "durdur" (X), boştayken "yenile" ikonu gösterir. */
    private fun updateReloadIcon() {
        val loading = isLoading && tabs.current?.pdf == null
        // `setImageResource` her çağrıda çizilebiliri yeniden çözer ve
        // görünümü geçersiz kılar; ilerleme geri çağrısı sayfa başına
        // onlarca kez geldiği için yalnızca durum değişince uygulanır.
        if (appliedReloadLoading == loading) return
        appliedReloadLoading = loading
        binding.reloadButton.setImageResource(
            if (loading) R.drawable.ic_close else R.drawable.ic_refresh
        )
    }

    private fun updateSearchHint() {
        val engineUrl = prefs.searchEngine
        if (engineUrl != hintEngineUrl) {
            hintEngineUrl = engineUrl
            hintText = getString(R.string.search_or_type_url, prefs.getSearchEngineName())
        }
        val hint = hintText
        if (binding.urlBar.hint != hint) {
            binding.urlBar.hint = hint
        }
        binding.homeView.setSearchHint(hint)
    }

    private fun engineStatusLine(): String = when (adblock.state) {
        AdblockService.State.READY ->
            getString(R.string.blocked_total, adblock.blockedTotal.toString())
        AdblockService.State.LOADING -> getString(R.string.engine_loading)
        AdblockService.State.FAILED -> getString(R.string.engine_failed)
        AdblockService.State.IDLE -> ""
    }

    // ------------------------------------------------------------------ kalkan

    /** Sekmenin ikonu; yoksa diskteki kayıtlı ikon. */
    private fun siteFavicon(tab: Tab, host: String): Bitmap? =
        tab.webView?.favicon ?: try {
            val f = com.orbit.browser.browser.FaviconStore.path(this, host)
            if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.path) else null
        } catch (_: Throwable) {
            null
        }

    private fun showShieldDialog() {
        val tab = tabs.current ?: return
        val host = UrlUtils.host(tab.displayUrl())
        val displayHost = host.ifEmpty { getString(R.string.app_name) }
        val isAllowlisted = if (host.isNotEmpty()) prefs.isAllowlisted(host) else false

        ShieldSheet(
            context = this,
            host = displayHost,
            blockedOnPage = tab.blockedOnPage,
            blockedTotal = adblock.blockedTotal,
            isProtectionActive = !isAllowlisted,
            onShowRequests = { RequestLogSheet(this, displayHost, tab.requests).show() },
            onToggleProtection = { active ->
                if (host.isNotEmpty()) {
                    prefs.setAllowlisted(host, !active)
                    tab.allowlisted = !active
                    refreshChrome()
                    tab.webView?.reload()
                }
            },
            blockingLevel = prefs.blockingLevel,
            onLevelChanged = { level ->
                prefs.blockingLevel = level
                if (!tab.isHome) tab.webView?.reload()
            },
            favicon = if (host.isEmpty()) null else siteFavicon(tab, host)
        ).show()
    }

    // -------------------------------------------------------------------- menü

    private fun showMenu() {
        val tab = tabs.current
        val url = tab?.pageUrl.orEmpty()
        val web = tab?.webView
        val pdf = tab?.pdf
        val hasPage = url.isNotEmpty() && tab?.isHome != true && pdf == null
        val bookmarked = hasPage && db.isBookmarked(url)

        val shieldHost = UrlUtils.host(tab?.displayUrl())
        val shieldAllowlisted = shieldHost.isNotEmpty() && prefs.isAllowlisted(shieldHost)
        val shieldBlocking = prefs.adBlockEnabled && !shieldAllowlisted

        val items = listOf(
            MenuSheet.Item(
                ID_SHIELD,
                if (shieldBlocking) R.drawable.ic_shield else R.drawable.ic_shield_off,
                getString(R.string.shield_title)
            ),
            MenuSheet.Item(ID_NEW_TAB, R.drawable.ic_add, getString(R.string.new_tab)),
            MenuSheet.Item(
                ID_NEW_INCOGNITO, R.drawable.ic_incognito,
                getString(R.string.new_incognito_tab)
            ),
            MenuSheet.Item(
                ID_BOOKMARK,
                if (bookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark,
                getString(if (bookmarked) R.string.remove_bookmark else R.string.add_bookmark),
                enabled = hasPage,
                active = bookmarked
            ),
            MenuSheet.Item(ID_BOOKMARKS, R.drawable.ic_bookmark, getString(R.string.bookmarks)),
            MenuSheet.Item(ID_HISTORY, R.drawable.ic_history, getString(R.string.history)),
            MenuSheet.Item(ID_DOWNLOADS, R.drawable.ic_download, getString(R.string.downloads_title)),
            MenuSheet.Item(ID_QR, R.drawable.ic_qr, getString(R.string.qr_scan)),
            MenuSheet.Item(
                ID_ZOOM, R.drawable.ic_zoom_in, getString(R.string.zoom),
                enabled = hasPage && web != null,
                zoom = MenuSheet.Zoom(
                    if (tab != null && hasPage) pageZoomOf(tab) else Prefs.PAGE_ZOOM_DEFAULT
                ) { delta -> if (tab != null && hasPage) stepPageZoom(tab, delta) else Prefs.PAGE_ZOOM_DEFAULT }
            ),
            MenuSheet.Item(
                ID_FIND, R.drawable.ic_find, getString(R.string.find_in_page),
                enabled = hasPage
            ),
            MenuSheet.Item(ID_TRANSLATE, R.drawable.ic_translate, getString(R.string.translate_page),
                enabled = hasPage
            ),
            MenuSheet.Item(
                ID_ADD_HOME, R.drawable.ic_add, getString(R.string.add_to_home),
                enabled = hasPage
            ),
            MenuSheet.Item(
                ID_DESKTOP, R.drawable.ic_desktop, getString(R.string.desktop_site),
                enabled = web != null && hasPage,
                active = tab?.desktopMode == true
            ),
            MenuSheet.Item(
                ID_SHARE, R.drawable.ic_share, getString(R.string.share),
                enabled = hasPage || pdf != null
            ),
            MenuSheet.Item(ID_PDF_OTHER, R.drawable.ic_open_app, getString(R.string.pdf_open_other)),
            MenuSheet.Item(
                ID_PRINT, R.drawable.ic_print, getString(R.string.print_page),
                enabled = hasPage && web != null || pdf != null
            ),
            MenuSheet.Item(
                ID_VIEW_SOURCE, R.drawable.ic_code, getString(R.string.view_source),
                enabled = hasPage && UrlUtils.isHttp(url)
            ),
            MenuSheet.Item(
                ID_DEVTOOLS, R.drawable.ic_devtools, getString(R.string.devtools),
                enabled = hasPage && web != null
            ),
            MenuSheet.Item(ID_SETTINGS, R.drawable.ic_settings, getString(R.string.settings)),
            MenuSheet.Item(ID_EXIT, R.drawable.ic_exit, getString(R.string.exit))
        )

        val onPick: (Int) -> Unit = { id ->
            when (id) {
                ID_SHIELD -> showShieldDialog()
                ID_NEW_TAB -> { hideKeyboard(); hideSuggestions(); tabs.newTab(Prefs.HOME_URL); refreshChromeNow() }
                ID_NEW_INCOGNITO -> {
                    hideKeyboard()
                    hideSuggestions()
                    tabs.newTab(Prefs.HOME_URL, incognito = true)
                    refreshChromeNow()
                    // Ayrı profil yoksa (eski WebView) çerezler hâlâ ortaktır.
                    toast(
                        if (IncognitoProfiles.supported) getString(R.string.incognito_tab)
                        else getString(R.string.incognito_tab) + "\n" + getString(R.string.incognito_cookies_note)
                    )
                }
                ID_BOOKMARK -> {
                    if (bookmarked) {
                        db.removeBookmark(url)
                        toast(getString(R.string.bookmark_removed))
                    } else {
                        db.addBookmark(url, tab?.title)
                        toast(getString(R.string.bookmark_added))
                    }
                }
                ID_BOOKMARKS -> openList(ListActivity.MODE_BOOKMARKS)
                ID_HISTORY -> openList(ListActivity.MODE_HISTORY)
                ID_DOWNLOADS -> startActivity(Intent(this, DownloadsActivity::class.java))
                ID_QR -> scanQr()
                ID_FIND -> showFindBar()
                ID_TRANSLATE -> showTranslateSheet()
                ID_ADD_HOME -> addToHomeScreen()
                ID_DESKTOP -> tab?.let {
                    it.desktopMode = !it.desktopMode
                    it.webView?.let { w -> WebViewFactory.setDesktopMode(w, it.desktopMode) }
                    toast(getString(if (it.desktopMode) R.string.desktop_on else R.string.desktop_off))
                }
                ID_SHARE -> if (pdf != null) pdfPane?.share() else shareUrl(url, tab?.title)
                ID_PDF_OTHER -> pdfPane?.openElsewhere()
                ID_PRINT -> if (pdf != null) pdfPane?.print() else web?.let { printPage(it, tab?.title, url) }
                ID_VIEW_SOURCE -> startActivity(
                    Intent(this, SourceActivity::class.java)
                        .putExtra(SourceActivity.EXTRA_URL, url)
                        .putExtra(SourceActivity.EXTRA_UA, web?.settings?.userAgentString)
                        .putExtra(SourceActivity.EXTRA_INCOGNITO, tab?.incognito == true)
                )
                ID_DEVTOOLS -> web?.let { openDevTools(it) }
                ID_SETTINGS -> startActivity(Intent(this, SettingsActivity::class.java))
                ID_EXIT -> finish()
            }
        }
        // Adres çubuğu üstteyse menü ⋮ düğmesinin altında açılır.
        val menu = MenuSheet(this)
        // Telefonda geri/ileri çubukta yok: menünün üstünde ikon satırı
        // (geri, ileri, yer imi, yenile). Yer imi satırı listeden oraya taşınır.
        val nav = if (navButtonsInBar) null else MenuSheet.Nav(
            canGoBack = pdf != null || web != null && (web.canGoBack() || tab?.isHome != true),
            canGoForward = pdf == null && web?.canGoForward() == true,
            onBack = { goBack() },
            onForward = { goForward() },
            onBackLong = { showTabHistory(forward = false) },
            onForwardLong = { showTabHistory(forward = true) },
            canBookmark = hasPage,
            bookmarked = bookmarked,
            onBookmark = { onPick(ID_BOOKMARK) },
            canReload = hasPage || pdf != null,
            onReload = { binding.reloadButton.performClick() }
        )
        // Yer imi satırı telefonda menünün ikon satırında, tablette çubukta.
        val shown = items.filter {
            when {
                it.id == ID_BOOKMARK && (nav != null || barBookmark != null) -> false
                // PDF'te web sayfasına özel işlemler gösterilmez.
                pdf != null -> it.id !in WEB_ONLY_ITEMS
                else -> it.id != ID_PDF_OTHER
            }
        }
        if (urlBarOnTop) menu.showAsDropdown(binding.navMenu, shown, nav, onPick) else menu.show(shown, nav, onPick = onPick)
    }

    /** Sekmedeki sitenin geçerli sayfa yakınlaştırması. */
    private fun pageZoomOf(tab: Tab): Int {
        val host = UrlUtils.host(tab.displayUrl())
        return (if (tab.incognito) IncognitoProfiles.zoom[host] else null)
            ?: prefs.pageZoomFor(host)
    }

    /**
     * Menüdeki − / + / %: bir basamak ilerler (0 ise %100'e döner), açık
     * sayfaya yenilemeden uygular ve site için hatırlar. Gizli sekmede değer
     * yalnızca bellekte tutulur.
     */
    private fun stepPageZoom(tab: Tab, delta: Int): Int {
        val host = UrlUtils.host(tab.displayUrl())
        val current = pageZoomOf(tab)
        val levels = Prefs.PAGE_ZOOM_LEVELS
        val next = when {
            delta == 0 -> Prefs.PAGE_ZOOM_DEFAULT
            delta > 0 -> levels.firstOrNull { it > current } ?: levels.last()
            else -> levels.lastOrNull { it < current } ?: levels.first()
        }
        if (host.isNotEmpty()) {
            if (tab.incognito) {
                IncognitoProfiles.zoom[host] = next
            } else {
                prefs.setPageZoom(host, next)
                // Aynı sitenin diğer sekmeleri de sonraki sayfada bu değeri alsın.
                tabs.tabs.forEach { t -> t.webView?.let { WebViewFactory.applyPageZoom(it, prefs) } }
            }
        }
        tab.webView?.let { WebViewFactory.setPageZoomLive(it, next) }
        return next
    }

    private fun showTranslateSheet() {
        val tab = tabs.current ?: return
        val url = tab.displayUrl()
        if (url.isEmpty() || tab.isHome) return

        val translator = PageTranslator.of(tab.webView)
        TranslateSheet(
            context = this,
            currentUrl = url,
            translated = translator?.isActive == true,
            onTranslate = { source, target ->
                if (translator != null) {
                    translator.start(this, source, target)
                } else {
                    toast(getString(R.string.translate_unavailable))
                }
            },
            onOpenInGoogle = { translateUrl -> load(translateUrl) },
            onRestore = { translator?.restore() }
        ).show()
    }

    /**
     * Masaüstü kısayolu: kimlik = host, ikon = favicon (yoksa uygulama ikonu).
     * Aynı host için tekrar eklenirse mevcut kısayol güncellenir.
     */
    private fun addToHomeScreen() {
        val tab = tabs.current ?: return
        val pageUrl = tab.pageUrl
        val host = UrlUtils.host(pageUrl)
        if (host.isEmpty() || !UrlUtils.isHttp(pageUrl)) return

        // Yedek ikon @drawable/ic_orbit_logo — mipmap/ic_launcher adaptive-icon
        // olduğu için Samsung TouchWiz (Android 6) launcher'ında pinlerken
        // hata veriyor.
        val icon = FaviconStore.load(this, host)
            ?.let { IconCompat.createWithBitmap(it) }
            ?: IconCompat.createWithResource(this, R.drawable.ic_orbit_logo)

        val label = tab.title.ifBlank { host }
        val shortcut = ShortcutInfoCompat.Builder(this, host)
            .setShortLabel(label)
            .setIcon(icon)
            .setIntent(
                Intent(this, WebappActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(android.net.Uri.parse(pageUrl))
                    .putExtra(WebappActivity.EXTRA_URL, pageUrl)
            )
            .build()

        // Всегда системный диалог подтверждения: так «Add» гарантированно
        // даёт иконку, а состояние кеша не может разойтись со столом
        // (например, после ручного удаления ярлыка). Повторное «Add»
        // снова спрашивает — подтвердил дважды = две иконки.
        val ok = ShortcutManagerCompat.requestPinShortcut(this, shortcut, null)
        toast(if (ok) getString(R.string.shortcut_added) else getString(R.string.shortcut_failed))
    }

    private fun openList(mode: String) {
        pickUrl.launch(
            Intent(this, ListActivity::class.java).putExtra(ListActivity.EXTRA_MODE, mode)
        )
    }

    /**
     * Geçerli sayfayı sistem yazdırma diyalogu üzerinden yazdırır ya da
     * PDF'e kaydeder. WebView'in kendi çıkardığı `PrintDocumentAdapter`
     * sayfa düzenini korur — herhangi bir HTML dönüşümüne gerek yok.
     * `PRINT_SERVICE` sağlanmayan cihazlarda (kimi ROM'lar) hata mesajı
     * gösterilir.
     */
    private fun printPage(web: android.webkit.WebView, title: String?, url: String) {
        val manager = getSystemService(PRINT_SERVICE) as? android.print.PrintManager
        if (manager == null) {
            toast(getString(R.string.print_failed))
            return
        }
        val docName = getString(
            R.string.print_job_title,
            getString(R.string.app_name),
            title?.takeIf { it.isNotBlank() } ?: UrlUtils.forDisplay(url)
        )
        try {
            val adapter = web.createPrintDocumentAdapter(docName)
            manager.print(
                docName,
                adapter,
                android.print.PrintAttributes.Builder().build()
            )
        } catch (t: Throwable) {
            toast(t.message ?: getString(R.string.print_failed))
        }
    }

    private fun shareUrl(url: String, title: String?) {
        LinkActions.share(this, url, title)
    }

    // ------------------------------------------------------------ bağlantı menüsü

    override fun onPageLongPress(tab: Tab, web: OrbitWebView): Boolean {
        if (tab !== tabs.current || tab.isHome) return false
        val hit = web.hitTestResult
        val extra = hit.extra
        when (hit.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE,
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
            WebView.HitTestResult.IMAGE_TYPE -> {
                // Gömülü (`data:`) görselin tek başına sunulacak işlemi yok.
                if (hit.type == WebView.HitTestResult.IMAGE_TYPE && !UrlUtils.isHttp(extra)) return false
                LinkTarget.request(web) { target ->
                    if (isFinishing || tab !== tabs.current || tab.webView !== web) return@request
                    val link = target.url
                        ?: extra.takeIf { hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE }
                    val image = target.image
                        ?: extra.takeIf { hit.type != WebView.HitTestResult.SRC_ANCHOR_TYPE }
                    showLinkMenu(tab, web, link, target.text, image?.takeIf { UrlUtils.isHttp(it) })
                }
            }
            WebView.HitTestResult.PHONE_TYPE -> showContactMenu("tel:", extra ?: return false)
            WebView.HitTestResult.EMAIL_TYPE -> showContactMenu("mailto:", extra ?: return false)
            // Metin ve giriş alanları: sistemin seçimi çalışsın.
            else -> return false
        }
        return true
    }

    private fun showLinkMenu(tab: Tab, web: OrbitWebView, link: String?, text: String?, image: String?) {
        val items = ArrayList<MenuSheet.Item>()
        fun add(id: Int, icon: Int, label: Int) {
            items.add(MenuSheet.Item(id, icon, getString(label)))
        }
        if (UrlUtils.isHttp(link)) {
            // Gizli sekmedeki bağlantı normal sekmeye sızmasın: yalnızca gizli açılır.
            if (!tab.incognito) add(LINK_NEW_TAB, R.drawable.ic_add, R.string.link_open_new_tab)
            add(LINK_PRIVATE, R.drawable.ic_incognito, R.string.link_open_private_tab)
        }
        // `javascript:` adresi kullanıcıya bir şey ifade etmez.
        if (link != null && !link.startsWith("javascript:", ignoreCase = true)) {
            add(LINK_COPY, R.drawable.ic_copy, R.string.link_copy)
            if (!text.isNullOrBlank()) add(LINK_COPY_TEXT, R.drawable.ic_copy, R.string.link_copy_text)
            if (UrlUtils.isHttp(link)) {
                add(LINK_DOWNLOAD, R.drawable.ic_download, R.string.link_download)
                add(LINK_SHARE, R.drawable.ic_share, R.string.link_share)
            }
        }
        if (image != null) {
            add(IMAGE_NEW_TAB, R.drawable.ic_image, R.string.image_open_new_tab)
            add(IMAGE_DOWNLOAD, R.drawable.ic_download, R.string.image_download)
            add(IMAGE_COPY, R.drawable.ic_copy, R.string.image_copy_address)
        }
        if (items.isEmpty()) return
        hideKeyboard()
        hideSuggestions()
        val address = if (items[0].id < IMAGE_NEW_TAB) link.orEmpty() else image.orEmpty()
        MenuSheet(this).show(items, header = linkHeader(text, address)) { id ->
            when (id) {
                LINK_NEW_TAB -> openBackground(link!!, text, tab)
                // Gizli sekmeden gizli sekme arka planda; normalden geçişte öne gelir.
                LINK_PRIVATE ->
                    if (tab.incognito) openBackground(link!!, text, tab)
                    else openForeground(link!!, incognito = true, parent = tab)
                LINK_COPY -> LinkActions.copy(this, link!!)
                LINK_COPY_TEXT -> LinkActions.copy(this, text!!)
                LINK_DOWNLOAD -> downloadFromPage(link!!, web)
                LINK_SHARE -> LinkActions.share(this, link!!, text)
                IMAGE_NEW_TAB -> openBackground(image!!, null, tab)
                IMAGE_DOWNLOAD -> downloadFromPage(image!!, web)
                IMAGE_COPY -> LinkActions.copy(this, image!!)
            }
        }
    }

    /** Telefon ve e-posta bağlantıları (`tel:`, `mailto:`). */
    private fun showContactMenu(scheme: String, value: String) {
        val items = listOf(
            MenuSheet.Item(LINK_NEW_TAB, R.drawable.ic_forward, getString(R.string.qr_open)),
            MenuSheet.Item(LINK_COPY, R.drawable.ic_copy, getString(R.string.qr_copy))
        )
        MenuSheet(this).show(items, header = linkHeader(null, value)) { id ->
            if (id == LINK_COPY) LinkActions.copy(this, value)
            else openExternally(Uri.parse(scheme + Uri.encode(value, "@+?=&%,")))
        }
    }

    /** Menünün üstünde bağlantının metni ve tam adresi: nereye gidildiği görülsün. */
    private fun linkHeader(text: String?, address: String): View {
        val density = resources.displayMetrics.density
        val side = (20 * density).toInt()
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(side, (4 * density).toInt(), side, (10 * density).toInt())
        }
        fun line(value: String, size: Float, color: Int, lines: Int) = box.addView(
            android.widget.TextView(this).apply {
                this.text = value
                textSize = size
                maxLines = lines
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(MaterialColors.getColor(binding.root, color))
            }
        )
        if (!text.isNullOrBlank()) {
            line(text, 15f, com.google.android.material.R.attr.colorOnSurface, 1)
        }
        // Dev adresler (izleme parametreleri) ölçümü yavaşlatmasın.
        line(address.take(500), 13f, com.google.android.material.R.attr.colorOnSurfaceVariant, 2)
        return box
    }

    private fun downloadFromPage(url: String, web: OrbitWebView) =
        startDownload(url, web.settings.userAgentString, null, null, -1, web)

    private fun openForeground(url: String, incognito: Boolean, parent: Tab? = null) {
        hideKeyboard()
        hideSuggestions()
        tabs.newTab(url, incognito, parent = parent)
        refreshChromeNow()
        if (incognito && !IncognitoProfiles.supported) toast(getString(R.string.incognito_cookies_note))
    }

    /** Sekme arkada açılır; kullanıcı okuduğu sayfada kalır, isterse hemen geçer. */
    private fun openBackground(url: String, title: String?, parent: Tab?) {
        val opened = tabs.newTab(url, parent?.incognito == true, select = false, parent = parent)
        opened.title = title.orEmpty()
        refreshChromeNow()
        val bar = com.google.android.material.snackbar.Snackbar.make(
            binding.root, R.string.tab_opened, com.google.android.material.snackbar.Snackbar.LENGTH_LONG
        )
        if (!urlBarOnTop) bar.anchorView = binding.bottomContainer
        bar.setAction(R.string.tab_switch) {
            if (opened in tabs.tabs) {
                tabs.select(opened)
                refreshChromeNow()
            }
        }
        bar.show()
    }

    /** Sekmeler düğmesine uzun basma: sık kullanılan sekme işlemleri. */
    private fun showTabsMenu(anchor: View) {
        androidx.appcompat.widget.PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, R.string.new_tab)
            menu.add(0, 2, 1, R.string.new_incognito_tab)
            menu.add(0, 3, 2, R.string.close_tab)
            menu.add(0, 4, 3, R.string.reopen_closed_tab).isEnabled = tabs.canReopenClosed
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> openNewTab(incognito = false)
                    2 -> openNewTab(incognito = true)
                    3 -> { tabs.current?.let { tabs.close(it) }; refreshChromeNow() }
                    4 -> reopenClosedTab()
                }
                true
            }
        }.show()
    }

    private fun reopenClosedTab() {
        hideKeyboard()
        hideSuggestions()
        if (tabs.reopenClosed()) refreshChromeNow()
    }

    // ------------------------------------------------------------ oturum açma / form

    private var authDialog: AlertDialog? = null

    /** Yönlendirici arayüzü gibi HTTP parolası isteyen sayfalar. */
    override fun onHttpAuthRequest(tab: Tab, handler: android.webkit.HttpAuthHandler, host: String) {
        if (isFinishing || tab !== tabs.current || authDialog != null) {
            handler.cancel()
            return
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val user = android.widget.EditText(this).apply {
            setHint(R.string.auth_user)
            setSingleLine()
        }
        val password = android.widget.EditText(this).apply {
            setHint(R.string.auth_password)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val form = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(user)
            addView(password)
        }
        var answered = false
        authDialog = AlertDialog.Builder(this)
            .setTitle(R.string.auth_title)
            .setMessage(getString(R.string.auth_message, host))
            .setView(form)
            .setPositiveButton(R.string.auth_sign_in) { _, _ ->
                answered = true
                handler.proceed(user.text.toString(), password.text.toString())
            }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener {
                authDialog = null
                if (!answered) handler.cancel()
            }
            .show()
    }

    override fun onFormResubmission(tab: Tab, dontResend: android.os.Message, resend: android.os.Message) {
        if (isFinishing || tab !== tabs.current) {
            dontResend.sendToTarget()
            return
        }
        var answered = false
        AlertDialog.Builder(this)
            .setTitle(R.string.resubmit_title)
            .setMessage(R.string.resubmit_message)
            .setPositiveButton(R.string.resubmit_send) { _, _ ->
                answered = true
                resend.sendToTarget()
            }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { if (!answered) dontResend.sendToTarget() }
            .show()
    }

    // ---------------------------------------------------- başlangıç kısayolları

    /**
     * Kısayola uzun basınca çıkan seçenekler. Elle eklenen bir kısayol
     * düzenlenip silinebilir; geçmişten türeyen kısayol yalnızca ızgaradan
     * gizlenir — geçmiş kaydına dokunulmaz.
     */
    private fun showShortcutOptions(entry: BrowserDb.Entry, pinned: Boolean) {
        val label = entry.title.ifBlank { UrlUtils.forDisplay(entry.url) }
        val tab = tabs.current
        val options = ArrayList<Int>()
        if (tab?.incognito != true) options.add(R.string.link_open_new_tab)
        options.add(R.string.link_open_private_tab)
        if (pinned) options.add(R.string.shortcut_edit)
        options.add(R.string.shortcut_remove)
        AlertDialog.Builder(this)
            .setTitle(label)
            .setItems(options.map { getString(it) }.toTypedArray()) { _, which ->
                when (options[which]) {
                    R.string.link_open_new_tab -> openBackground(entry.url, entry.title, tab)
                    R.string.link_open_private_tab ->
                        openForeground(entry.url, incognito = true, parent = tab)
                    R.string.shortcut_edit -> showShortcutEditor(entry)
                    else -> if (pinned) {
                        prefs.pinnedShortcuts = prefs.pinnedShortcuts.filterNot { it.url == entry.url }
                        binding.homeView.refresh(db)
                    } else {
                        confirmHideShortcut(entry, label)
                    }
                }
            }
            .show()
    }

    private fun confirmHideShortcut(entry: BrowserDb.Entry, label: String) {
        AlertDialog.Builder(this)
            .setTitle(label)
            .setMessage(R.string.shortcut_remove_confirm)
            .setPositiveButton(R.string.shortcut_remove) { _, _ -> hideShortcut(entry) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Geçmişten türeyen kısayolu gizler: site bir daha ızgarada belirmez. */
    private fun hideShortcut(entry: BrowserDb.Entry) {
        val host = UrlUtils.host(entry.url)
        if (host.isEmpty()) return
        prefs.hiddenShortcutHosts = prefs.hiddenShortcutHosts + host
        binding.homeView.refresh(db)
    }

    /**
     * Kısayol ekleme/düzenleme penceresi. [existing] verilirse aynı kayıt
     * yerinde güncellenir, yoksa listenin sonuna eklenir.
     */
    private fun showShortcutEditor(existing: BrowserDb.Entry?) {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val nameInput = android.widget.EditText(this).apply {
            hint = getString(R.string.shortcut_name_hint)
            setSingleLine()
            setText(existing?.title.orEmpty())
        }
        val urlInput = android.widget.EditText(this).apply {
            hint = getString(R.string.shortcut_url_hint)
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            setText(existing?.url.orEmpty())
        }
        val form = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(nameInput)
            addView(urlInput)
        }
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) R.string.shortcut_add_title else R.string.shortcut_edit)
            .setView(form)
            .setPositiveButton(R.string.save) { _, _ ->
                saveShortcut(existing, nameInput.text.toString(), urlInput.text.toString())
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun saveShortcut(existing: BrowserDb.Entry?, name: String, address: String) {
        val raw = address.trim()
        if (raw.isEmpty()) return
        // Şema yazılmadıysa https (yerel cihazlarda http) varsayılır; ardından adresin gerçekten bir
        // ana bilgisayarı olduğu doğrulanır.
        val url = if (raw.contains("://")) raw else com.orbit.browser.util.LocalHosts.defaultScheme(raw) + raw
        if (UrlUtils.host(url).isEmpty()) {
            toast(getString(R.string.shortcut_url_invalid))
            return
        }
        val title = name.trim().ifEmpty { UrlUtils.forDisplay(url).substringBefore('/') }
        val item = BrowserDb.Entry(url, title)
        val list = prefs.pinnedShortcuts.toMutableList()
        val index = if (existing == null) -1 else list.indexOfFirst { it.url == existing.url }
        if (index >= 0) {
            list[index] = item
        } else {
            // Aynı adres iki kutucuk olarak durmasın.
            list.removeAll { it.url == url }
            list.add(item)
        }
        prefs.pinnedShortcuts = list
        binding.homeView.refresh(db)
    }

    // ------------------------------------------------------------------ geliştirici araçları

    /**
     * WebView'ın Chrome DevTools arayüzü cihazda açılamıyor (yalnızca
     * bilgisayardan chrome://inspect). Onun yerine uygulamaya gömülü Eruda
     * (assets/eruda, MIT) sayfaya enjekte edilir: konsol, öğeler, ağ, kaynaklar.
     * Betik CDN'den değil APK'dan okunur; ~500 KB olduğu için bellekte tutulmaz,
     * her açılışta okunur. Sayfada zaten varsa yalnızca paneli açar.
     *
     * Sayfa AMD/CommonJS yükleyicisi kullanıyorsa (`define`, `module`) Eruda'nın
     * UMD sarmalayıcısı kendini oraya kaydedip `window.eruda`yı boş bırakırdı;
     * bu adlar sarmalayıcının içinde gölgelenir.
     */
    private fun openDevTools(web: WebView) {
        web.evaluateJavascript("!!(window.eruda&&window.eruda._isInit)") { loaded ->
            if (loaded == "true") {
                web.evaluateJavascript("eruda.show()", null)
                return@evaluateJavascript
            }
            Thread({
                val src = runCatching {
                    assets.open(ERUDA_ASSET).bufferedReader().use { it.readText() }
                }.getOrNull()
                runOnUiThread {
                    if (src == null || isFinishing) return@runOnUiThread
                    val script = "(function(define,module,exports){" + src +
                        "\n;if(!window.eruda)return false;eruda.init();eruda.show();" +
                        erudaFontFallback(src) + "return true;})()"
                    web.evaluateJavascript(script) { ok ->
                        if (ok != "true") toast(getString(R.string.devtools_failed))
                    }
                }
            }, "eruda-load").start()
        }
    }

    /**
     * Eruda'nın ikon fontları CSS'te `data:` adresiyle tanımlı. Katı CSP'li
     * sitelerde (GitHub gibi) `font-src` bunu engelliyor ve ikonlar kutucuk
     * olarak görünüyor. Aynı fontlar `FontFace`e bayt olarak verilir: adres
     * çekilmediği için CSP'ye takılmaz. Engel yoksa zararsız bir tekrar olur.
     */
    private fun erudaFontFallback(src: String): String {
        val fonts = ERUDA_FONT_RE.findAll(src)
            .associate { it.groupValues[1] to it.groupValues[2] }
        if (fonts.isEmpty()) return ""
        val list = fonts.entries.joinToString(",") { (family, b64) -> "[\"$family\",\"$b64\"]" }
        return "try{[$list].forEach(function(f){var s=atob(f[1]),a=new Uint8Array(s.length);" +
            "for(var i=0;i<s.length;i++)a[i]=s.charCodeAt(i);var ff=new FontFace(f[0],a.buffer);" +
            "document.fonts.add(ff);ff.load().catch(function(){})})}catch(e){}"
    }

    // ------------------------------------------------------------------ sayfada bul

    /**
     * Sayfada bul çubuğu. Eskiden bir diyalogdu: arama yapılınca diyalog
     * kapanıyor, eşleşmeler vurgulu kalıyor ama aralarında gezinmek ya da
     * kaç tane olduğunu görmek mümkün olmuyordu. Çubuk Chrome'daki gibi açık
     * kalır; ▲ ▼ ile gezinilir, "N/M" sayacı gösterilir, kapanınca vurgular
     * temizlenir. Sekme değişir ya da sayfa yeniden yüklenirse kendiliğinden
     * kapanır (eşleşmeler o sayfaya aitti).
     */
    private var findWeb: WebView? = null
    private var findBarReady = false

    private fun setupFindBar() {
        if (findBarReady) return
        findBarReady = true
        val bar = binding.findBar
        bar.findInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val web = findWeb ?: return
                val query = s?.toString().orEmpty()
                if (query.isEmpty()) {
                    web.clearMatches()
                    bar.findCount.text = ""
                } else {
                    web.findAllAsync(query)
                }
            }
        })
        bar.findInput.setOnEditorActionListener { _, _, _ ->
            // "Ara" tuşu sonraki eşleşmeye geçer; klavye sayfayı görmek için kapanır.
            findWeb?.findNext(true)
            hideFindKeyboard()
            true
        }
        bar.findPrev.setOnClickListener { findStep(false) }
        bar.findNext.setOnClickListener { findStep(true) }
        bar.findClose.setOnClickListener { closeFindBar() }
    }

    private fun findStep(forward: Boolean) {
        if (binding.findBar.findInput.text.isNullOrEmpty()) return
        findWeb?.findNext(forward)
        hideFindKeyboard()
    }

    private fun showFindBar() {
        val web = tabs.current?.takeIf { !it.isHome && it.pdf == null }?.webView ?: return
        setupFindBar()
        if (findWeb !== web) {
            findWeb?.let { it.setFindListener(null); it.clearMatches() }
            findWeb = web
        }
        val bar = binding.findBar
        web.setFindListener { active, total, _ ->
            if (findWeb !== web) return@setFindListener
            bar.findCount.text = if (bar.findInput.text.isNullOrEmpty()) "" else
                getString(R.string.find_count, if (total == 0) 0 else active + 1, total)
        }
        hideSuggestions()
        releaseUrlBarFocus()
        bar.root.visibility = View.VISIBLE
        val input = bar.findInput
        input.requestFocus()
        input.selectAll()
        // Çubukta eski metin kaldıysa (aynı sekmede yeniden açıldı) arama yinelenir.
        if (!input.text.isNullOrEmpty()) web.findAllAsync(input.text.toString())
        input.post {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private val findBarOpen: Boolean
        get() = findBarReady && binding.findBar.root.visibility == View.VISIBLE

    private fun closeFindBar() {
        if (!findBarReady) return
        findWeb?.let { it.setFindListener(null); it.clearMatches() }
        findWeb = null
        val bar = binding.findBar
        hideFindKeyboard()
        bar.findInput.clearFocus()
        bar.findInput.setText("")
        bar.findCount.text = ""
        bar.root.visibility = View.GONE
        binding.webContainer.requestFocus()
    }

    private fun hideFindKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.findBar.findInput.windowToken, 0)
    }

    // ------------------------------------------------------------------ sekmeler

    private fun showTabs() {
        TabsSheet(
            context = this,
            tabs = { tabs.tabs },
            current = { tabs.current },
            onSelect = { tab ->
                hideKeyboard()
                hideSuggestions()
                tabs.select(tab)
                refreshChromeNow()
            },
            onClose = { tab ->
                // Sekme kapandığında adres çubuğu anında (bir sonraki kareyi
                // beklemeden) yeni geçerli sekmeye eşitlenir; eski URL
                // kalmaz. TabManager.close önce geçerli sekmeyi değiştirip
                // sonra WebView'i yok eder — odak yarışı kalmaz.
                tabs.close(tab)
                refreshChromeNow()
            },
            onNew = { incognito ->
                hideKeyboard()
                hideSuggestions()
                tabs.newTab(Prefs.HOME_URL, incognito)
                refreshChromeNow()
            },
            onCloseAll = {
                hideKeyboard()
                hideSuggestions()
                tabs.closeAllToHome()
                refreshChromeNow()
            },
            canReopen = { tabs.canReopenClosed },
            onReopen = { reopenClosedTab() }
        ).show()
    }

    // ------------------------------------------------- WebViewClient geri çağrıları

    override fun onPageUrlChanged(tab: Tab, url: String) {
        // Şerit arka plandaki sekmelerin adresini de gösterir.
        if (tab !== tabs.current && tabStrip == null) return
        runOnUiThread { refreshChrome() }
    }

    override fun onPageStarted(tab: Tab) {
        // Eşleşmeler eski sayfaya aitti: yeni gezinmede bul çubuğu kapanır.
        if (findBarOpen && tab.webView === findWeb) closeFindBar()
        if (tab !== tabs.current) return
        isLoading = true
        refreshChrome()
    }

    override fun onPageFinished(tab: Tab) {
        val loaded = tab.sslError == null && tab.loadError == null
        if (loaded) tab.autoRetriedUrl = null
        if (prefs.saveHistory && !tab.incognito && loaded && UrlUtils.isHttp(tab.pageUrl)) {
            db.recordVisit(tab.pageUrl, tab.title)
        }
        // Oluşturucu ölürse sayfa bu durumdan (geçmiş + konum) geri gelir.
        tabs.saveGoodState(tab)
        // Durum paketinin kaydırması Blink'te yükleme bitince uygulanır,
        // tarayıcı tarafına sonraki karede ulaşır: yer tutucu biraz sonra
        // kalkar. Yedek kaydırma planlandıysa onun sonucu beklenir.
        if (!restoreScrollAfterCrash(tab)) tabs.releaseSnapshot(tab, SNAPSHOT_SETTLE_MS)
        if (tab !== tabs.current) return
        isLoading = false
        refreshChrome()
    }

    /**
     * Ölümden sonraki yeniden yüklemede durum paketi kaydırmayı geri
     * getirmediyse (paket yoktu ya da site yeniden düzenledi) ölüm anındaki
     * konuma gidilir. Sayfa bu arada kullanıcı tarafından kaydırıldıysa
     * dokunulmaz.
     *
     * Sekme geçişindeki yer tutucu konum hedefe ulaşınca (ya da son
     * denemede, ya da kullanıcı kaydırdıysa) kalkar.
     *
     * @return yedek kaydırma denemeleri planlandıysa true
     */
    private fun restoreScrollAfterCrash(tab: Tab): Boolean {
        val y = tab.restoreScrollY
        if (y <= 0) return false
        val target = tab.restoreScrollUrl
        tab.restoreScrollY = 0
        tab.restoreScrollUrl = null
        val web = tab.webView ?: return false
        if (target != tab.pageUrl) return false
        var applied = -1
        val last = SCROLL_RESTORE_DELAYS_MS.last()
        for (delay in SCROLL_RESTORE_DELAYS_MS) {
            recoveryHandler.postAtTime({
                if (tab.webView !== web) return@postAtTime
                val now = web.scrollY
                var done = true
                if (now < y && (now == 0 || now == applied)) {
                    web.scrollTo(0, y)
                    applied = web.scrollY
                    // Sayfa henüz o kadar uzun değilse sonraki deneme bekler.
                    done = applied >= y
                }
                if (done || delay == last) tabs.releaseSnapshot(tab, SNAPSHOT_SETTLE_MS)
            }, tab, android.os.SystemClock.uptimeMillis() + delay)
        }
        return true
    }

    override fun onLoadError(tab: Tab) {
        if (tab !== tabs.current) return
        isLoading = false
        refreshChrome()
    }

    override fun onBlockedCountChanged(tab: Tab) {
        // Arka plan iş parçacığından gelir; sayaç kalkan penceresinde okunur.
    }

    override fun onExternalIntent(tab: Tab, uri: Uri): Boolean =
        if (uri.scheme.equals("intent", ignoreCase = true)) openIntentUri(tab, uri) else openExternally(uri)

    /**
     * `intent://…#Intent;…;end` bağlantısı (harita, mağaza, mesajlaşma
     * düğmeleri). Uygulama yoksa sitenin verdiği yedek adres açılır.
     */
    private fun openIntentUri(tab: Tab, uri: Uri): Boolean {
        val intent = try {
            Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
        } catch (_: java.net.URISyntaxException) {
            toast(getString(R.string.no_app_for_link))
            return true
        }
        // Sayfa yalnızca tarayıcıdan açılmaya izin veren etkinlikleri
        // başlatabilsin; belirli bir bileşeni hedefleyemesin, izin veremesin.
        val fallback = intent.getStringExtra("browser_fallback_url")
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.component = null
        intent.selector = null
        intent.clipData = null
        intent.removeExtra("browser_fallback_url")
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        val data = intent.dataString
        // Mağaza sayfası "sitede kal"ın karşılığı değildir.
        val page = data.takeIf(UrlUtils::isHttp)
            ?: fallback.takeIf { UrlUtils.isHttp(it) && UrlUtils.host(it) != "play.google.com" }
        val apps = if (intent.`package` == packageName) emptyList() else appLinks.appsFor(intent)
        if (apps.isNotEmpty()) {
            offerApps(tab, apps, intent, page) {
                if (page != null && page != tab.pageUrl) tab.webView?.loadUrl(page, tabs.extraHeaders())
            }
            return true
        }
        // Orbit'in kendisine dönen istek döngü olurdu; o da yedeğe düşer.
        val opened = intent.`package` != packageName && try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!opened) {
            if (UrlUtils.isHttp(fallback)) tab.webView?.loadUrl(fallback!!, tabs.extraHeaders())
            else toast(getString(R.string.no_app_for_link))
        }
        return true
    }

    private val appLinks by lazy { AppLinks(this) }
    private var appSheet: android.app.Dialog? = null

    override fun onWebLink(tab: Tab, uri: Uri, from: String, proceed: () -> Unit): Boolean {
        if (prefs.appLinkMode == Prefs.APP_LINKS_NEVER || tab !== tabs.current) return false
        val web = tab.webView
        val apps = appLinks.appsFor(uri, from)
        if (apps.isEmpty()) return false
        val url = uri.toString()
        // Sorulmayacaksa gezinme hiç kesilmez.
        if (appLinks.remembered(AppLinks.siteKey(url))?.stay == true) return false
        offerApps(tab, apps, AppLinks.webIntent(uri), url) {
            if (web == null || tab.webView === web) proceed()
        }
        return true
    }

    /**
     * Ayara ya da hatırlanan seçime göre uygulamayı açar, yoksa sorar.
     * [page]: bağlantının sitedeki karşılığı; yoksa (yalnızca uygulamada
     * açılabilen `intent:`) seçim hatırlanmaz ve "sitede kal" ayarı sorar.
     * Gizli sekmede her zaman sorulur: uygulama kullanıcıyı tanıyabilir.
     */
    private fun offerApps(
        tab: Tab,
        apps: List<AppLinks.App>,
        intent: Intent,
        page: String?,
        stay: () -> Unit
    ) {
        if (isFinishing || appSheet?.isShowing == true) return
        val key = AppLinks.siteKey(page)
        val saved = if (page == null) null else appLinks.remembered(key)
        if (page != null && (prefs.appLinkMode == Prefs.APP_LINKS_NEVER || saved?.stay == true)) {
            stay()
            return
        }
        val open = { app: AppLinks.App ->
            if (AppLinks.launch(this, intent, app.pkg)) {
                // Yönlendirme sırasında kesilen gezinmeden açık sayfaya dönülür.
                tab.webView?.stopLoading()
                (tab.webView as? com.orbit.browser.browser.OrbitWebView)?.committedUrl?.let { tab.pageUrl = it }
                isLoading = false
                refreshChrome()
            } else {
                stay()
            }
        }
        if (!tab.incognito) {
            val auto = apps.firstOrNull { it.pkg == saved?.pkg }
                ?: apps.singleOrNull()?.takeIf { prefs.appLinkMode == Prefs.APP_LINKS_ALWAYS }
            if (auto != null) {
                open(auto)
                return
            }
        }
        hideKeyboard()
        appSheet = OpenInAppSheet(
            context = this,
            apps = apps,
            url = UrlUtils.forDisplay(page),
            rememberHost = if (tab.incognito) "" else key,
            incognito = tab.incognito,
            onApp = { app, remember ->
                if (remember) appLinks.remember(key, AppLinks.Choice(app.pkg))
                open(app)
            },
            onStay = { remember ->
                if (remember) appLinks.remember(key, AppLinks.Choice(null))
                stay()
            }
        ).show()
    }

    override fun onMainFrameSslError(tab: Tab, url: String, error: android.net.http.SslError) {
        if (tab !== tabs.current) return
        isLoading = false
        refreshChrome()
        showSslError(tab, error)
    }

    private var sslSheet: android.app.Dialog? = null

    private fun showSslError(tab: Tab, error: android.net.http.SslError) {
        if (isFinishing) return
        // Hep aynı adrese yönlendiren sayfa üst üste panel açmasın.
        sslSheet?.dismiss()
        // Eskiden kısa bir bildirim; artık nedeni (süresi dolmuş, başka site
        // için verilmiş, güvenilmeyen kök...) ve sertifikanın kendisi gösterilir.
        sslSheet = SiteInfoSheet(
            context = this,
            host = UrlUtils.host(error.url),
            state = SiteInfoSheet.Security.CERT_ERROR,
            certificate = null,
            error = error,
            onShield = null,
            certActions = SiteInfoSheet.CertActions(
                onBack = { if (tab === tabs.current && tab.sslError != null) leaveSslError(tab) },
                onProceed = {
                    tabs.proceedPastSslError(tab, error)
                    refreshChromeNow()
                }
            )
        ).show()
    }

    /** Açılamayan sayfadan önceki sayfaya; yoksa sekmenin geldiği yere döner. */
    private fun leaveSslError(tab: Tab) {
        when {
            tabs.leaveSslError(tab) -> refreshChromeNow()
            tab.fromExternal || tab.parent != null -> leaveTabRoot()
            else -> showHome(tab)
        }
    }

    /**
     * Sertifika istisnasını kaldırır. Sayfa yenilenmez, sekme başlangıç
     * ekranına döner: WebView açık bağlantı üzerinden yine gösterebilirdi.
     */
    private fun revokeSslException(tab: Tab, url: String) {
        com.orbit.browser.browser.SslExceptions.revoke(tab.incognito, url)
        tab.webView?.clearSslPreferences()
        showHome(tab)
        toast(getString(R.string.ssl_revoked))
    }

    /** Adres çubuğundaki güvenlik simgesi; `null` ise gösterilmiyor. */
    private var securityIconShown: SiteInfoSheet.Security? = null

    private fun securityState(tab: Tab?, home: Boolean): SiteInfoSheet.Security? {
        // Gösterilen dosya cihazda; altındaki sayfanın kilidi ona ait değil.
        if (tab == null || home || tab.pdf != null) return null
        if (tab.sslError != null) return SiteInfoSheet.Security.CERT_ERROR
        // Açılamayan adres için kilit gösterilmez.
        if (tab.loadError != null) return null
        val url = tab.displayUrl()
        return when {
            com.orbit.browser.browser.SslExceptions.isUntrusted(url, tab.webView) ->
                SiteInfoSheet.Security.CERT_EXCEPTION
            url.startsWith("https://", ignoreCase = true) -> SiteInfoSheet.Security.SECURE
            url.startsWith("http://", ignoreCase = true) -> SiteInfoSheet.Security.NOT_SECURE
            else -> null
        }
    }

    /** Odaksız adres çubuğunun başında kilit / uyarı simgesi. */
    private fun updateSecurityIndicator(tab: Tab?, home: Boolean) {
        val state = if (binding.urlBar.hasFocus()) null else securityState(tab, home)
        if (state == securityIconShown) return
        securityIconShown = state
        val bar = binding.urlBar
        if (state == null) {
            bar.setCompoundDrawablesRelative(null, null, null, null)
            bar.contentDescription = null
            return
        }
        val size = (18 * resources.displayMetrics.density).toInt()
        val icon = androidx.core.content.ContextCompat.getDrawable(this, SiteInfoSheet.iconFor(state))!!.mutate()
        icon.setTint(
            if (state == SiteInfoSheet.Security.SECURE)
                com.google.android.material.color.MaterialColors.getColor(bar, com.google.android.material.R.attr.colorOnSurfaceVariant)
            else SiteInfoSheet.colorFor(state)
        )
        icon.setBounds(0, 0, size, size)
        bar.compoundDrawablePadding = (8 * resources.displayMetrics.density).toInt()
        bar.setCompoundDrawablesRelative(icon, null, null, null)
    }

    private fun showSiteInfo() {
        val tab = tabs.current ?: return
        val state = securityState(tab, tab.isHome) ?: return
        tab.sslError?.let { return showSslError(tab, it) }
        val url = tab.displayUrl()
        val host = UrlUtils.host(url)
        val exception = if (state == SiteInfoSheet.Security.CERT_EXCEPTION) {
            com.orbit.browser.browser.SslExceptions.errorFor(tab.incognito, url)
        } else null
        SiteInfoSheet(
            context = this,
            host = host,
            state = state,
            certificate = tab.webView?.certificate,
            error = exception,
            onShield = { showShieldDialog() },
            permissions = permissionPrompter.store,
            incognito = tab.incognito,
            siteData = siteDataActions(tab, host),
            onRevoke = exception?.let { { revokeSslException(tab, url) } }
        ).show()
    }

    /** Kilit menüsündeki "Çerezler ve site verileri" bölümünün işlemleri. */
    private fun siteDataActions(tab: Tab, host: String): SiteInfoSheet.SiteDataActions? {
        if (host.isEmpty() || tab.isHome) return null
        val web = tab.webView
        val cookies = com.orbit.browser.data.SiteData.cookiesFor(web)
        val site = UrlUtils.site(host)
        return SiteInfoSheet.SiteDataActions(
            cookieCount = com.orbit.browser.data.SiteData.cookieCount(host, cookies),
            onClear = {
                if (!com.orbit.browser.data.SiteData.fullSiteClear) {
                    web?.evaluateJavascript(com.orbit.browser.data.SiteData.CLEAR_PAGE_STORAGE_JS, null)
                }
                com.orbit.browser.data.SiteData.clear(
                    host, cookies, com.orbit.browser.data.SiteData.storageFor(web)
                ) {
                    toast(getString(R.string.site_data_cleared, site))
                    tab.webView?.reload()
                }
            },
            onView = { update -> CookieListSheet(this, host, cookies, update).show() }
        )
    }

    /**
     * Oluşturucu ölümünden sonraki gecikmeli yükleme ve kaydırma geri
     * getirme işleri. Her iş sekmeyi belirteç (token) olarak taşır: sekme
     * kapanınca ([TabManager.onTabClosed]) ya da etkinlik yok edilince iptal.
     */
    private val recoveryHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Yüklenmek üzere bekleyen (ölümü ön planda olmuş) sekme. */
    private var recoveryTab: Tab? = null

    /**
     * Oluşturucu öldü (1 GB cihazlarda çoğunlukla sistem bellek için öldürür).
     *
     * Ölçümde ağır sayfada oluşturucu öldürüldükten 0,3 sn sonra ana süreç
     * de öldürülüyordu; arka planda ise Orbit 0,9 sn sonra yeni oluşturucu
     * başlatıp sayfayı yüklüyor, birkaç saniye sonra tüm uygulama gidiyordu.
     * Bu yüzden:
     * - arka planda yeni oluşturucu başlatılmaz; sayfa öne gelince yüklenir
     *   ([resumeCrashedTab]);
     * - ön planda hemen değil, kısa bir beklemeden ve sistem belleği
     *   toparlanınca yüklenir ([scheduleRecovery]);
     * - aynı sekme [RENDERER_RETRY_WINDOW_MS] içinde yine ölürse otomatik
     *   yükleme yapılmaz, konum da geri getirilmez; yenile düğmesi baştan
     *   yükler.
     */
    override fun onRendererGone(tab: Tab, view: android.webkit.WebView) {
        // Tüm WebView'ler aynı oluşturucuyu paylaşır; her biri için ayrı geri
        // çağrı gelir. Geçerli olmayanlar seçilince yeniden yüklenir.
        if (!tab.isLive) {
            refreshChrome()
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        val repeated = tab.rendererGoneAt != 0L && now - tab.rendererGoneAt < RENDERER_RETRY_WINDOW_MS
        tab.rendererGoneAt = now
        val wasCurrent = tabs.onRendererGone(tab, keepPosition = !repeated)
        if (!wasCurrent) {
            refreshChrome()
            return
        }
        isLoading = false
        when {
            repeated -> {
                // İkinci kez kısa sürede öldü: sayfa boş kalır, yenile düğmesi
                // yeniden dener.
                tab.reloadOnForeground = false
                if (recoveryTab === tab) cancelRecovery()
                toast(rendererGoneText(tab, reloading = false))
            }
            !foreground -> {
                // Arka planda yeni oluşturucu, ana süreci de öldürtüyordu.
                tab.reloadOnForeground = true
            }
            else -> {
                scheduleRecovery(tab, RENDERER_RELOAD_DELAY_MS)
                toast(rendererGoneText(tab, reloading = true))
            }
        }
        refreshChromeNow()
    }

    /**
     * Ölen geçerli sekmeyi [delayMs] sonra yükler; o an sistem belleği
     * azsa en çok [RENDERER_MEMORY_WAIT_MS] boyunca toparlanmasını bekler.
     * Sekme bu arada değişir, canlanır (yenile) ya da kapanırsa vazgeçilir.
     */
    private fun scheduleRecovery(tab: Tab, delayMs: Long) {
        cancelRecovery()
        recoveryTab = tab
        tab.reloadOnForeground = false
        val deadline = android.os.SystemClock.uptimeMillis() + delayMs + RENDERER_MEMORY_WAIT_MS
        val tick = object : Runnable {
            override fun run() {
                if (recoveryTab !== tab || isFinishing) return
                if (tab !== tabs.current || !tabs.isDormant(tab)) {
                    recoveryTab = null
                    return
                }
                val now = android.os.SystemClock.uptimeMillis()
                if (now < deadline && !memoryRecovered()) {
                    recoveryHandler.postAtTime(this, tab, now + RENDERER_MEMORY_POLL_MS)
                    return
                }
                recoveryTab = null
                // Döngü penceresi yeniden yüklemeden sayılır: yüklenen sayfa
                // kısa sürede yine ölürse ikinci otomatik deneme olmaz.
                tab.rendererGoneAt = android.os.SystemClock.elapsedRealtime()
                tabs.select(tab)
                refreshChromeNow()
            }
        }
        recoveryHandler.postAtTime(tick, tab, android.os.SystemClock.uptimeMillis() + delayMs)
    }

    private fun cancelRecovery() {
        val tab = recoveryTab ?: return
        recoveryTab = null
        recoveryHandler.removeCallbacksAndMessages(tab)
    }

    /**
     * Kullanıcı WebView'i olmayan geçerli sekmeyi istedi ("geri" ya da boş
     * sayfadaki durum yazısı): bekleyen gecikmeli yükleme beklenmez ve döngü
     * korumasının "otomatik yükleme yok" durumu da aşılır — bu bir kullanıcı
     * eylemi, döngü değil. Yine de:
     * - sistem belleği toparlanmamışsa yükleme [scheduleRecovery] ile
     *   belleği bekler (zaten bekliyorsa yeniden kurulmaz), arka arkaya
     *   basışlar yeni oluşturucuları üst üste başlatmaz;
     * - yükleme anı [Tab.rendererGoneAt]'e yazılır: sayfa kısa sürede yine
     *   ölürse otomatik yükleme yapılmaz, yeni bir yükleme yine kullanıcıyı bekler.
     * Sekme canlanınca sonraki "geri" basışları normal yoldan (önce yüklemeyi
     * durdurma, sonra geçmiş) gider; yani hızlı basışlar yeniden yüklemez.
     */
    private fun loadDormantTab(tab: Tab) {
        if (tab !== tabs.current || !tabs.isDormant(tab)) return
        if (!memoryRecovered()) {
            if (recoveryTab !== tab) scheduleRecovery(tab, 0L)
            refreshChromeNow()
            return
        }
        cancelRecovery()
        tab.reloadOnForeground = false
        tab.rendererGoneAt = android.os.SystemClock.elapsedRealtime()
        tabs.select(tab)
        refreshChromeNow()
    }

    /** Pencere arka planı yok; WebView'siz sekmede kap kendisi boyanır ([updateDormantPage]). */
    private var dormantPageShown = false

    /** WebView'siz (çökmüş) sekmede gösterilen durum yazısı; ilk gerekişte kurulur. */
    private var dormantStatus: android.widget.TextView? = null

    /**
     * Pencere arka planı overdraw'ı önlemek için kaldırıldı ve `webContainer`
     * da boyanmıyor: WebView'i olmayan (oluşturucusu ölmüş) sekmede ekranda
     * ölü sayfanın son karesi donuk kalıyordu. Bu durumda kap temanın yüzey
     * rengiyle boyanır ve ortada sekmenin durumu yazar (yükleniyor ya da
     * yenilemek için dokunun); yazıya dokunmak sayfayı yükler. WebView ya da
     * başlangıç ekranı görünürken kap yine boyanmaz ve yazı gizlidir: normal
     * gösterimde ek çizim yok.
     */
    private fun updateDormantPage(tab: Tab?, home: Boolean) {
        val dormant = tab != null && !home && tabs.isDormant(tab)
        val container = binding.webContainer
        if (dormant != dormantPageShown) {
            dormantPageShown = dormant
            container.background = if (dormant) {
                android.graphics.drawable.ColorDrawable(
                    com.google.android.material.color.MaterialColors.getColor(
                        container, com.google.android.material.R.attr.colorSurface
                    )
                )
            } else {
                null
            }
        }
        if (!dormant || tab == null) {
            dormantStatus?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
            return
        }
        val status = dormantStatus ?: android.widget.TextView(this).also { view ->
            val pad = (24 * resources.displayMetrics.density).toInt()
            view.setPadding(pad, pad, pad, pad)
            view.gravity = android.view.Gravity.CENTER
            view.setTextColor(
                com.google.android.material.color.MaterialColors.getColor(
                    container, com.google.android.material.R.attr.colorOnSurfaceVariant
                )
            )
            view.setOnClickListener { tabs.current?.let { loadDormantTab(it) } }
            container.addView(
                view,
                android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER
                )
            )
            dormantStatus = view
        }
        val text = rendererGoneText(tab, reloading = recoveryTab === tab)
        if (status.text.toString() != text) status.text = text
        if (status.visibility != View.VISIBLE) status.visibility = View.VISIBLE
    }

    /**
     * Oluşturucu ölümü metni: gerçek çöküşte ([Tab.rendererCrashed]) "çöktü",
     * aksi hâlde (sistem bellek için öldürdü) "bellek yetersizliği".
     */
    private fun rendererGoneText(tab: Tab, reloading: Boolean): String = getString(
        when {
            tab.rendererCrashed && reloading -> R.string.page_renderer_crashed_reloaded
            tab.rendererCrashed -> R.string.page_renderer_crashed
            reloading -> R.string.page_crashed_reloaded
            else -> R.string.page_crashed
        }
    )

    /**
     * Yeni bir oluşturucu için yer var mı? Sistem "düşük bellek" demiyor ve
     * boş bellek, cihaz sınıfına göre bir sayfayı kaldıracak kadar.
     */
    private fun memoryRecovered(): Boolean {
        val am = getSystemService(ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return true
        val info = android.app.ActivityManager.MemoryInfo()
        try {
            am.getMemoryInfo(info)
        } catch (_: Throwable) {
            return true
        }
        val small = am.isLowRamDevice || info.totalMem in 1..SMALL_DEVICE_TOTAL_MEM
        val need = if (small) RENDERER_MIN_AVAIL_SMALL else RENDERER_MIN_AVAIL
        return !info.lowMemory && info.availMem >= need
    }

    private fun openExternally(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return true
        val allowed = setOf(
            "tel", "mailto", "sms", "mms", "geo", "market",
            "whatsapp", "tg", "t.me", "viber", "vk", "vksms", "ok",
            "skype", "zoommtg", "maps"
        )
        if (scheme !in allowed) {
            toast(getString(R.string.no_app_for_link))
            return true
        }
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            toast(getString(R.string.no_app_for_link))
            true
        }
    }

    // ------------------------------------------------- WebChromeClient geri çağrıları

    override fun onProgress(tab: Tab, progress: Int) {
        // Sekme geçişindeki yer tutucu görüntü sayfa çizilince kalkar.
        tabs.onTabProgress(tab, progress)
        if (tab !== tabs.current || tab.isHome) return
        val loading = progress in 1..99
        if (loading == isLoading) return
        isLoading = loading
        updateReloadIcon()
    }

    override fun onTitle(tab: Tab, title: String) {
        if (tab === tabs.current || tabStrip != null) refreshChrome()
    }

    override fun onIcon(tab: Tab, icon: Bitmap?) {
        if (icon == null) return
        val host = UrlUtils.host(tab.pageUrl)
        if (host.isNotEmpty()) FaviconStore.save(this, host, icon)
        tabStrip?.onIcon(tab, icon)
        if (!tab.incognito) bookmarksBar?.onIcon(host, icon)
    }

    override fun onNewWindow(url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        val src = tabs.current?.pageUrl.orEmpty()
        val page = if (UrlUtils.isHttp(src)) src else "https://local.invalid/"
        if (prefs.adBlockEnabled && adblock.engine.blocks(url, page, "popup")) {
            Toast.makeText(this, R.string.popup_blocked, Toast.LENGTH_SHORT).show()
            return true
        }
        val parent = tabs.current
        val open = {
            // Aynı gerekçe onNewIntent'teki gibi: odak yeni sekmeye geçmeden önce
            // temizlenmezse eski sekmenin URL'si çubukta kalıyor.
            hideKeyboard()
            hideSuggestions()
            tabs.newTab(url, parent?.incognito == true, select = true, parent = parent)
            refreshChromeNow()
        }
        val uri = Uri.parse(url)
        val asked = parent != null && UrlUtils.isHttp(src) &&
            !AppLinks.sameSite(src, uri) && onWebLink(parent, uri, src) { open() }
        if (!asked) open()
        return true
    }

    override fun onCreateNewTab(): Tab? {
        // Сразу с готовым WebView: transport из window.open должен получить
        // живой view, иначе открывается пустой таб с главной.
        val newTab = tabs.newWebTab()
        if (newTab != null) refreshChromeNow()
        return newTab
    }

    override fun onNewTabReady(tab: Tab) {
        // `sendToTarget` açılır pencereyi açana bağlayan mesajı ana kuyruğa
        // koydu. Seçim o mesajdan sonra çalışsın diye o da kuyruğa girer:
        // önce seçilseydi canlı sekme sınırı açanı hemen uyutur, açılır
        // pencere de içeriğini alamadan boş kalırdı.
        binding.webContainer.post {
            if (isFinishing || tab !in tabs.tabs) return@post
            hideKeyboard()
            hideSuggestions()
            tabs.select(tab)
            refreshChromeNow()
        }
    }

    override fun onCloseTab(tab: Tab) {
        // Kendi geri çağrısının içindeki WebView'i yok etmemek için bir tur sonra.
        binding.webContainer.post {
            if (isFinishing || tab !in tabs.tabs) return@post
            tabs.close(tab)
            refreshChromeNow()
        }
    }

    override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            callback.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = callback
        // WebView ana düzende bağlı kalır; tam ekran kabı opaktır ve üzerini
        // örter. Kaydırma konumu, sayfa olası bir yeniden düzenlenmeye karşı
        // sürekli izlenen lastScrollY'den alınır.
        fullscreenScrollY = tabs.current?.webView?.lastScrollY
            ?: tabs.current?.webView?.scrollY ?: 0
        binding.fullscreenContainer.addView(view)
        binding.fullscreenContainer.visibility = View.VISIBLE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
    }

    override fun onHideCustomView() {
        val view = customView ?: return
        binding.fullscreenContainer.removeView(view)
        binding.fullscreenContainer.visibility = View.GONE
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        showSystemBars()
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        // Sayfa olası geç yeniden düzenlenmelere karşı konumu birkaç kez geri
        // koyar; araya kullanıcı kaydırması girmesin diye yalnızca konum
        // hâlâ beklenenden farklıysa uygulanır.
        val savedY = fullscreenScrollY
        val web = tabs.current?.webView
        if (savedY > 0 && web != null) {
            for (delay in longArrayOf(60, 250, 500)) {
                binding.webContainer.postDelayed({
                    if (web.scrollY != savedY && fullscreenScrollY == savedY) {
                        web.scrollTo(0, savedY)
                    }
                }, delay)
            }
        }
    }

    override fun onFileChooser(
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams
    ): Boolean {
        fileCallback?.onReceiveValue(null)
        fileCallback = callback
        return try {
            val intent = params.createIntent()
            if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            filePicker.launch(intent)
            true
        } catch (_: ActivityNotFoundException) {
            fileCallback = null
            false
        }
    }

    // ------------------------------------------------------------------- indirme

    private fun startDownload(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        size: Long,
        source: com.orbit.browser.browser.OrbitWebView,
        referer: String? = source.url
    ) {
        if (LocalDownloads.handles(url)) {
            startLocalDownload(url, contentDisposition, mimeType, source)
            return
        }
        // Android 6–9: Orbit'in yöneticisi İndirilenler'e yazmak için izin ister;
        // verilmezse indirme sistem yöneticisine düşer.
        if (prefs.builtinDownloader && !com.orbit.browser.download.DownloadTarget.canWrite(this) &&
            android.os.Build.VERSION.SDK_INT in 23..28 &&
            android.os.Environment.getExternalStorageState() == android.os.Environment.MEDIA_MOUNTED
        ) {
            pendingDownload = { startDownload(url, userAgent, contentDisposition, mimeType, size, source, referer) }
            storagePermission.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        try {
            // Çerez indirmeyi başlatan sekmenin kendi profilinden alınır.
            DownloadHelper.enqueue(
                this, url, userAgent, contentDisposition, mimeType, size,
                cookies = source.cookies,
                referer = referer
            )?.let { item -> openWhenDone(item, tabs.tabs.firstOrNull { it.webView === source }) }
            toast(getString(R.string.download_started))
        } catch (t: Throwable) {
            toast(t.message ?: "İndirme başarısız")
        }
        // Chrome gibi: indirme için açılmış boş sekme kapanır, adres çubuğu
        // önceki sayfaya döner. WebView kendi geri çağrısında yok edilmesin
        // diye bir tur sonra.
        val tab = tabs.tabs.firstOrNull { it.webView === source } ?: return
        binding.webContainer.post {
            if (isFinishing) return@post
            tabs.onDownloadStarted(tab)
            refreshChromeNow()
        }
    }

    /** `blob:` / `data:` indirmesi (bkz. [LocalDownloads]). */
    private fun startLocalDownload(url: String, contentDisposition: String?, mimeType: String?, source: OrbitWebView) {
        val tab = tabs.tabs.firstOrNull { it.webView === source }
        // İndirme için açılmış boş sekmede blob yok; onu açan sayfada okunur.
        val reader = if (source.committedUrl != null) source else tab?.opener?.webView ?: source
        val job = LocalDownloads.prepare(this, reader, url, contentDisposition, mimeType) ?: return
        val begin = {
            if (!com.orbit.browser.download.DownloadTarget.canWrite(this)) {
                job.fail(R.string.download_storage_denied)
            } else job.start()?.let { item ->
                openWhenDone(item, tab)
                toast(getString(R.string.download_started))
            }
            Unit
        }
        if (!com.orbit.browser.download.DownloadTarget.canWrite(this) &&
            android.os.Build.VERSION.SDK_INT in 23..28 &&
            android.os.Environment.getExternalStorageState() == android.os.Environment.MEDIA_MOUNTED
        ) {
            pendingDownload = begin
            storagePermission.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else begin()
        // Blob'un okunduğu sayfasız sekme kapatılmaz; okuma yarıda kalırdı.
        if (tab == null || reader === source && source.committedUrl == null && url.startsWith("blob:")) return
        binding.webContainer.post {
            if (isFinishing) return@post
            tabs.onDownloadStarted(tab)
            refreshChromeNow()
        }
    }

    /** PDF indirilmez, sekmede gösterilir; kullanıcı isterse oradan indirir. */
    private fun viewPdf(
        url: String, userAgent: String?, contentDisposition: String?, mimeType: String?, source: OrbitWebView
    ) {
        val tab = tabs.tabs.firstOrNull { it.webView === source } ?: return
        val request = com.orbit.browser.pdf.PdfFetch.Request(
            userAgent, source.cookies, source.committedUrl ?: committedUrl(tab.parent)
        )
        val name = DownloadHelper.fileName(url, contentDisposition, mimeType)
        // WebView kendi geri çağrısındayken başka belge yüklemesin.
        binding.webContainer.post {
            if (isFinishing) return@post
            tabs.showPdf(tab) { owns -> com.orbit.browser.pdf.PdfPage.fromWeb(url, name, owns, request) }
            if (tab === tabs.current) isLoading = false
            refreshChromeNow()
        }
    }

    private var savingPdf = false

    /** Görüntüleyicideki indirme düğmesi. */
    private fun downloadPdf(page: com.orbit.browser.pdf.PdfPage) {
        val file = page.file
        if (savingPdf || page.saved || file == null) return
        if (!com.orbit.browser.download.DownloadTarget.canWrite(this)) {
            if (android.os.Build.VERSION.SDK_INT !in 23..28 ||
                android.os.Environment.getExternalStorageState() != android.os.Environment.MEDIA_MOUNTED
            ) return toast(getString(R.string.download_failed))
            pendingDownload = {
                if (com.orbit.browser.download.DownloadTarget.canWrite(this)) downloadPdf(page)
                else toast(getString(R.string.download_failed))
            }
            storagePermission.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        savingPdf = true
        com.orbit.browser.download.Downloads.savePdf(applicationContext, file, page.name, page.url) { ok ->
            savingPdf = false
            if (ok) page.saved = true
            if (isDestroyed) return@savePdf
            pdfPane?.updateButtons()
            toast(getString(if (ok) R.string.pdf_saved else R.string.download_failed))
        }
    }

    private var pdfListener: (() -> Unit)? = null

    /**
     * Dokunulan PDF iner inmez açılır. Uzun süren indirmede kullanıcının işi
     * bölünmez; o zaman bildirimden ya da İndirilenler'den açılır.
     */
    private fun openWhenDone(item: com.orbit.browser.download.DownloadItem, from: Tab?) {
        stopWaitingPdf()
        if (!prefs.openPdf) return
        // Yalnızca indirme için açılmış sekme az sonra kapanır.
        val external = from?.fromExternal == true
        val pageUrl = committedUrl(from)
        val listener = {
            val inTime = System.currentTimeMillis() - item.createdAt < PDF_AUTO_OPEN_MS
            if (!item.isActive || !inTime) {
                stopWaitingPdf()
                if (inTime && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    showDownloadedPdf(item, from, external, pageUrl)
                }
            }
        }
        pdfListener = listener
        com.orbit.browser.download.DownloadStore.addListener(listener)
    }

    /**
     * PDF, bağlantının bulunduğu sekmede açılır; o sekme yalnızca indirme için
     * açılıp kapandıysa yeni sekmede. Sekmede bu arada başka sayfaya
     * geçildiyse açılmaz (bildirimden açılabilir).
     */
    private fun showDownloadedPdf(
        item: com.orbit.browser.download.DownloadItem, from: Tab?, external: Boolean, pageUrl: String?
    ) {
        val alive = from != null && from in tabs.tabs
        val page = com.orbit.browser.download.Downloads.pdfPage(this, item, ownsTab = !alive || external && from?.isHome == true)
            ?: return
        if (from != null && alive) {
            if (committedUrl(from) != pageUrl) return
            from.pdf = page
        } else {
            tabs.newPdfTab(page, from?.incognito == true, parent = if (external) null else tabs.current)
                .fromExternal = external
        }
        // Yazmakta olan kullanıcının adres çubuğu bozulmaz.
        refreshChromeNow()
    }

    /** Sekmede gerçekten açık olan sayfa; indirmeye dönüşen adres sayılmaz. */
    private fun committedUrl(tab: Tab?): String? =
        (tab?.webView as? com.orbit.browser.browser.OrbitWebView)?.committedUrl

    private fun stopWaitingPdf() {
        pdfListener?.let { com.orbit.browser.download.DownloadStore.removeListener(it) }
        pdfListener = null
    }

    override fun onFileNavigation(tab: Tab, view: android.webkit.WebView, url: String, referer: String?) {
        val web = view as? com.orbit.browser.browser.OrbitWebView ?: return
        startDownload(url, null, null, null, -1, web, referer)
    }

    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun showSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val ACTION_OPEN_PDF = "com.orbit.browser.OPEN_PDF"
        private const val EXTRA_DOWNLOAD_ID = "download"

        /** İndirilen PDF'i Orbit'te bir sekmede açar. */
        fun pdfIntent(context: android.content.Context, downloadId: Long): Intent =
            Intent(context, MainActivity::class.java).setAction(ACTION_OPEN_PDF)
                .putExtra(EXTRA_DOWNLOAD_ID, downloadId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        private const val PDF_AUTO_OPEN_MS = 15_000L
        /** İlk kare çizildikten sonra WebView sağlayıcısının önden yüklenmesi. */
        const val WARM_UP_DELAY_MS = 400L

        /** recreate()/süreç ölümü için pakete konan sekme listesi (JSON). */
        const val STATE_TABS = "orbit:tabs"
        /** Liste pakete sığmadı; diskteki son oturumdan yüklenecek. */
        const val STATE_TABS_ON_DISK = "orbit:tabs_on_disk"
        /** ≈200 KB'lık paket; Binder'ın 1 MB sınırının epey altında. */
        const val MAX_STATE_SESSION_CHARS = 100_000

        /** Bu süre içinde aynı sekmenin oluşturucusu yine ölürse otomatik yeniden yükleme yapılmaz. */
        const val RENDERER_RETRY_WINDOW_MS = 10_000L

        /** Ön planda ölümden sonra yeniden yüklemeden önceki bekleme. */
        const val RENDERER_RELOAD_DELAY_MS = 1_500L
        /** Arka planda ölen sekme öne gelince: önce ilk kare çizilsin. */
        const val RENDERER_RESUME_DELAY_MS = 200L
        /** Bekleme sonrası belleğin toparlanması için en uzun yoklama süresi. */
        const val RENDERER_MEMORY_WAIT_MS = 4_000L
        const val RENDERER_MEMORY_POLL_MS = 250L
        /** ≤1,5 GB RAM ya da düşük RAM bayraklı cihaz: "küçük" eşik kullanılır. */
        const val SMALL_DEVICE_TOTAL_MEM = 1536L * 1024 * 1024
        const val RENDERER_MIN_AVAIL_SMALL = 120L * 1024 * 1024
        const val RENDERER_MIN_AVAIL = 250L * 1024 * 1024
        /** Ölümden sonra yüklenen sayfada yedek kaydırma denemeleri. */
        val SCROLL_RESTORE_DELAYS_MS = longArrayOf(300L, 1_000L)
        /**
         * Konum geri geldikten sonra yer tutucunun kalkmasına kadar: kaydırılmış
         * kare çizilsin (zayıf cihazda birkaç kare). Üst sınır yine 3 sn.
         */
        const val SNAPSHOT_SETTLE_MS = 250L

        /** Adres çubuğu önerileri için yazma duraksaması. */
        const val SUGGEST_DEBOUNCE_MS = 150L

        private const val MAX_SUGGESTIONS = 8
        private const val MAX_TAB_SUGGESTIONS = 2
        /** Panodan bu adresler açılmaz: açık sayfada betik ya da yerel veri. */
        private val BLOCKED_CLIP_SCHEMES = arrayOf("javascript:", "file:", "content:", "data:")

        /** Arka planda ses susunca sayfanın durdurulmasına kadar beklenen süre. */
        const val BACKGROUND_PAUSE_DELAY_MS = 20_000L

        const val ID_NEW_TAB = 1
        const val ID_NEW_INCOGNITO = 2
        const val ID_BOOKMARK = 3
        const val ID_BOOKMARKS = 4
        const val ID_HISTORY = 5
        const val ID_FIND = 6
        const val ID_DESKTOP = 7
        const val ID_SHARE = 8
        const val ID_SETTINGS = 9
        const val ID_EXIT = 10
        const val ID_TRANSLATE = 11
        const val ID_SHIELD = 12
        const val ID_ADD_HOME = 13
        const val ID_PRINT = 14
        const val ID_ZOOM = 15
        const val ID_DOWNLOADS = 16
        const val ID_QR = 17
        const val ID_VIEW_SOURCE = 18
        const val ID_DEVTOOLS = 19
        const val ID_PDF_OTHER = 20
        private val WEB_ONLY_ITEMS = setOf(
            ID_SHIELD, ID_BOOKMARK, ID_ZOOM, ID_FIND, ID_TRANSLATE, ID_ADD_HOME,
            ID_DESKTOP, ID_VIEW_SOURCE, ID_DEVTOOLS
        )

        // Bağlantı menüsü; IMAGE_* bağlantı işlemlerinden büyük olmalı.
        const val LINK_NEW_TAB = 1
        const val LINK_PRIVATE = 2
        const val LINK_COPY = 3
        const val LINK_COPY_TEXT = 4
        const val LINK_DOWNLOAD = 5
        const val LINK_SHARE = 6
        const val IMAGE_NEW_TAB = 7
        const val IMAGE_DOWNLOAD = 8
        const val IMAGE_COPY = 9

        /** Sekme geçmişinde gösterilen en çok kayıt. */
        const val MAX_TAB_HISTORY = 10
        /** Geçmiş uzaklıklarıyla çakışmayan kimlik. */
        const val ID_FULL_HISTORY = Int.MAX_VALUE
        private const val ERUDA_ASSET = "eruda/eruda.js"
        private val ERUDA_FONT_RE = Regex(
            """@font-face\{font-family:([a-z-]+);src:url\(\\?'data:application/x-font-woff;charset=utf-8;base64,([A-Za-z0-9+/=]+)"""
        )
    }

    // ------------------------------------------------------------ site izinleri

    override fun onSitePermissionRequest(tab: Tab, request: android.webkit.PermissionRequest) =
        permissionPrompter.onPermissionRequest(tab, request)

    override fun onSitePermissionRequestCanceled(request: android.webkit.PermissionRequest) =
        permissionPrompter.onPermissionRequestCanceled(request)

    override fun onGeolocationRequest(tab: Tab, origin: String, callback: android.webkit.GeolocationPermissions.Callback) =
        permissionPrompter.onGeolocation(tab, origin, callback)

    override fun onGeolocationHidePrompt() = permissionPrompter.onGeolocationHidePrompt()
}
