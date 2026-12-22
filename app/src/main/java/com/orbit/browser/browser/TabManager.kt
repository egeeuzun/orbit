package com.orbit.browser.browser

import android.content.Context
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import com.orbit.browser.adblock.AdblockService
import com.orbit.browser.data.BrowsingData
import com.orbit.browser.data.Prefs

/**
 * Sekmeler ve — asıl önemlisi — canlı WebView sayısı.
 *
 * Her WebView kendi oluşturucu (renderer) belleğini tutar; 1 GB RAM'li bir
 * cihazda birkaç tanesi bile sistemi takas etmeye zorlar. Bu yüzden yalnızca
 * [Prefs.liveTabLimit] kadar sekme canlı kalır, geri kalanı durumu diske
 * değil belleğe serileştirilip yok edilir ve seçildiğinde canlandırılır.
 */
class TabManager(
    private val context: Context,
    private val container: FrameLayout,
    private val prefs: Prefs,
    private val adblock: AdblockService,
    private val clientCallbacks: OrbitWebViewClient.Callbacks,
    private val chromeHost: OrbitChromeClient.Host,
    private val onDownload: (url: String, userAgent: String?, contentDisposition: String?, mimeType: String?, size: Long, source: OrbitWebView) -> Unit
) {

    private val _tabs = ArrayList<Tab>()
    val tabs: List<Tab> get() = _tabs

    /** En son kullanılan canlı sekmeler; baştaki en yenidir. */
    private val liveOrder = ArrayList<Tab>()

    /** Uyuyan sekmeye dönerken gösterilen küçük ekran görüntüleri (yalnızca bellekte). */
    private val snapshots = TabSnapshots(container)

    private var nextId = 1L

    var current: Tab? = null
        private set

    val size: Int get() = _tabs.size

    /**
     * Kapatılan son sekmeler ("Kapatılan sekmeyi aç"); en yenisi sonda.
     * Yalnızca bellekte durur, gizli sekmeler hiç eklenmez.
     */
    private class ClosedTab(
        val url: String,
        val title: String,
        val desktop: Boolean,
        val startedAtHome: Boolean,
        val index: Int,
        val pdf: com.orbit.browser.pdf.PdfPage?,
        var state: Bundle?
    )

    private val closedTabs = ArrayList<ClosedTab>()
    private var closedGeneration = BrowsingData.generation

    val canReopenClosed: Boolean
        get() {
            // Tarama verileri temizlendiyse kapatılan sekmeler de unutulur.
            if (closedGeneration != BrowsingData.generation) {
                closedGeneration = BrowsingData.generation
                closedTabs.clear()
            }
            return closedTabs.isNotEmpty()
        }

    private fun rememberClosed(tab: Tab, index: Int) {
        val url = if (tab.isHome) Prefs.HOME_URL else tab.displayUrl()
        if (tab.incognito || tab.showsHome || url.isEmpty() || url == BLANK) return
        canReopenClosed
        val web = tab.webView
        val state = if (tab.isHome) null else if (web == null) tab.savedState else try {
            Bundle().takeIf { web.saveState(it) != null }
        } catch (_: Throwable) {
            null
        }
        closedTabs.add(ClosedTab(url, tab.title, tab.desktopMode, tab.startedAtHome, index, tab.pdf, state))
        if (closedTabs.size > MAX_CLOSED_TABS) closedTabs.removeAt(0)
        // Durum paketi yüzlerce KB olabilir: yalnızca en yenilerde tutulur.
        closedTabs.getOrNull(closedTabs.size - 1 - MAX_CLOSED_STATES)?.state = null
    }

    /** Son kapatılan sekmeyi geçmişiyle birlikte eski yerinde açar ve seçer. */
    fun reopenClosed(): Boolean {
        if (!canReopenClosed) return false
        val closed = closedTabs.removeAt(closedTabs.size - 1)
        val tab = Tab(nextId++, false)
        tab.pendingUrl = closed.url
        tab.title = closed.title
        tab.desktopMode = closed.desktop
        tab.startedAtHome = closed.startedAtHome
        tab.isHome = closed.url == Prefs.HOME_URL
        tab.pdf = closed.pdf
        tab.savedState = closed.state
        _tabs.add(closed.index.coerceIn(0, _tabs.size), tab)
        select(tab)
        return true
    }

    /** [parent]'ın hemen sağı; ondan daha önce açılmış sekmelerin arkası. */
    private fun indexAfter(parent: Tab?): Int {
        var i = _tabs.indexOf(parent)
        if (i < 0) return _tabs.size
        i++
        while (i < _tabs.size && _tabs[i].parent === parent) i++
        return i
    }

    /**
     * [parent] verilirse sekme onun yanına konur ve "geri" ile ona dönülür.
     * [select] false ise sayfa arka planda yüklenmez, sekme seçilince yüklenir
     * (canlı WebView sayısı 1 GB'lık cihazda sınırlı).
     */
    fun newTab(
        url: String?,
        incognito: Boolean = false,
        select: Boolean = true,
        parent: Tab? = null
    ): Tab {
        val tab = Tab(nextId++, incognito)
        tab.pendingUrl = url
        tab.isHome = url == null || url == Prefs.HOME_URL
        tab.startedAtHome = tab.isHome
        tab.parent = parent
        _tabs.add(indexAfter(parent), tab)
        if (select) select(tab)
        return tab
    }

    /**
     * Yalnızca [pdf]'i gösteren sekme. Altında boş başlangıç ekranı durur,
     * WebView kurulmaz.
     */
    fun newPdfTab(pdf: com.orbit.browser.pdf.PdfPage, incognito: Boolean, parent: Tab?): Tab {
        val tab = newTab(Prefs.HOME_URL, incognito, select = false, parent = parent)
        tab.startedAtHome = false
        tab.pdf = pdf
        select(tab)
        return tab
    }

    /**
     * `window.open` için hazır WebView'li sekme: transport'a canlı bir görünüm
     * verilmezse açılan pencere boş bir sekmeye düşer. WebView bu yüzden
     * hemen kurulur.
     *
     * Eskiden bu sekme [liveOrder]'a hiç girmiyordu: ne [Prefs.liveTabLimit]
     * ne de [trimMemory] ona ulaşabiliyordu. Her açılır pencere, sekme elle
     * kapatılana kadar kendi oluşturucusuyla arka planda canlı kalıyor ve
     * süreç belleği OOM'a kadar büyüyordu. Artık listenin en sonuna (ilk
     * uyutulacak yere) eklenir.
     *
     * Burada seçilmez ve sınır uygulanmaz: açan WebView, transport mesajı
     * işlenene kadar canlı kalmalı, yoksa açılır pencere içeriğini alamaz.
     * Seçimi o mesajdan sonra çağıran yapar.
     */
    fun newWebTab(): Tab? {
        val tab = Tab(nextId++, current?.incognito == true)
        try {
            // Hiçbir şey yüklenmez: Chromium daha önce gezinmiş bir WebView'i
            // açılır pencere olarak reddedip uygulamayı çökertiyor
            // ("New WebView for popup window must not have been previously
            // navigated"). İçeriği açan sayfa verecek.
            wake(tab, load = false)
        } catch (_: Throwable) {
            return null
        }
        tab.opener = current
        tab.parent = current
        _tabs.add(indexAfter(current), tab)
        liveOrder.add(tab)
        return tab
    }

    fun select(tab: Tab) {
        if (current === tab && (tab.isLive || idleHome(tab))) return
        current?.let {
            // Görüntü, WebView kaptan çıkmadan (hâlâ çizilebilirken) alınır.
            // Hedefin görüntüsü yer açılırken atılmasın, az sonra gösterilecek.
            if (it !== tab) snapshots.leave(it, next = tab)
            detachView(it)
        }
        current = tab

        // Başlangıç ekranı yerel bir görünüm. WebView'i burada kurmak, soğuk
        // açılışta WebView sağlayıcısının yüklenmesini (zayıf cihazda birkaç
        // yüz milisaniye, üstelik ana iş parçacığında) ilk kareden önce
        // yapmak demekti. Adres girilene kadar beklenir.
        //
        // WebView'i hâlâ canlı olan sekme (sayfadan başlangıç ekranına
        // dönülmüş) buradan çıkmaz: çıkınca görünüm kaba geri eklenmiyor ve
        // duraklatılmış kalıyor, ardından girilen adres görünmeden yükleniyordu.
        if (!tab.isLive && idleHome(tab)) {
            snapshots.drop(tab)
            touch(tab)
            return
        }

        // Uyuyan sekme: sınırı aşacak eski WebView'ler yenisi kurulmadan
        // *önce* uyutulur. Eskiden yeni WebView kurulup yüklemeye başlıyor,
        // eskisi ancak ardından [touch] içinde yok ediliyordu; limit=1'de bu
        // kısa süre iki oluşturucu demekti ve 1 GB cihazda süreç tam bu anda
        // öldürülüyordu. Uyutulacak sekmeler [touch]'takiyle aynıdır.
        val waking = !tab.isLive
        if (waking) makeRoomFor(tab)
        // Durum paketinden (uyutma ya da ölüm öncesi son iyi paket) ya da
        // ölüm sonrası yedek kaydırmayla konum geri gelecek: yer tutucu
        // sayfanın üstünü değil, konum geri gelince sayfayı göstersin.
        val restoring = waking && (tab.savedState != null || tab.restoreScrollY > 0)

        val web = wake(tab)
        container.addView(web, 0)
        // Yeni WebView ilk kareyi çizene kadar sekmenin son görüntüsü
        // üstünde durur; zaten canlı olan sekme hemen çizer, gerek yok.
        if (waking) snapshots.show(tab, restoring) else snapshots.drop(tab)
        web.onResume()
        web.resumeTimers()
        touch(tab)
    }

    /** Henüz gerçek bir adres yüklenmemiş başlangıç sekmesi. */
    private fun idleHome(tab: Tab): Boolean =
        tab.isHome && tab.savedState == null &&
            (tab.pendingUrl == null || tab.pendingUrl == Prefs.HOME_URL)

    fun close(tab: Tab) {
        val index = _tabs.indexOf(tab)
        if (index < 0) return
        rememberClosed(tab, index)
        // Kapatılan sekme yeniden açılırsa PDF adresinden yeniden alınır.
        tab.pdf?.discard()
        _tabs.remove(tab)
        liveOrder.remove(tab)
        snapshots.drop(tab)
        for (t in _tabs) {
            if (t.opener === tab) t.opener = null
            if (t.parent === tab) t.parent = tab.parent
        }

        // Önce geçerli sekmeyi değiştir, sonra WebView'i yok et: WebView
        // yok edildiğinde odak başka bir görünüme taşınır ve odak
        // dinleyicileri (adres çubuğu dahil) o anda eski sekmeyi okumasın.
        if (current === tab) {
            current = null
            // Başka bir sekmeden açıldıysa o sekmeye dönülür.
            val next = tab.opener?.takeIf { it in _tabs }
                ?: tab.parent?.takeIf { it in _tabs }
                ?: _tabs.getOrNull(index) ?: _tabs.lastOrNull()
            if (next != null) select(next) else newTab(prefs.homePage, false)
        }

        val lastIncognito = tab.incognito && _tabs.none { it.incognito }
        var cacheCleared = false
        tab.webView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            // Gizli profilin HTTP önbelleği profil başına tutulur ve
            // `LOAD_NO_CACHE`e rağmen yazılıyor; çerez/depolama gibi oturum
            // bitince silinsin. Profilin son WebView'i üzerinden temizlenir.
            if (lastIncognito) {
                it.clearCache(true)
                cacheCleared = true
            }
            WebViewFactory.destroy(it)
        }
        release(tab)
        tab.savedState = null
        tab.opener = null
        tab.parent = null
        onTabClosed?.invoke(tab)
        // Son gizli sekme de kapandı: gizli oturumun verisi silinir, sonraki
        // gizli sekme boş bir profille başlar. Sekme uyutulmuş ya da
        // oluşturucusu ölmüşse (WebView'i yok) önbellek orada silinir.
        if (lastIncognito) IncognitoProfiles.endSession(context, cacheCleared)
    }

    /**
     * Kullanıcının "Tüm sekmeleri kapat" komutu: yerine tek bir başlangıç
     * sekmesi açılır. Yeni sekme önce seçilir, sonra eskiler kapatılır —
     * böylece [close] aradaki sekmelerin hiçbirini seçip uyandırmaz (uyuyan
     * sekmeler boşuna yüklenmez) ve gizli oturum verisi her zamanki gibi silinir.
     */
    fun closeAllToHome() {
        val old = ArrayList(_tabs)
        newTab(prefs.homePage, false)
        for (t in old) close(t)
    }

    /**
     * Sekme geçmişin başından başlangıç ekranına döner. Geçmişe "about:blank"
     * eklemek yerine WebView bırakılır; yoksa bir sonraki "geri" az önceki
     * sayfaya dönüp döngüye girerdi.
     */
    fun resetToHome(tab: Tab) {
        snapshots.drop(tab)
        val web = tab.webView
        release(tab)
        tab.savedState = null
        tab.pendingUrl = null
        tab.pageUrl = ""
        tab.title = ""
        tab.progress = 100
        tab.sslError = null
        tab.isHome = true
        tab.pdf = null
        tab.fromHome = false
        tab.blockedOnPage = 0
        tab.requests.clear()
        tab.restoreScrollY = 0
        tab.restoreScrollUrl = null
        if (web != null) {
            (web.parent as? ViewGroup)?.removeView(web)
            WebViewFactory.destroy(web)
        }
    }

    fun closeAll() {
        snapshots.clear()
        closedTabs.clear()
        val hadIncognito = _tabs.any { it.incognito }
        for (t in ArrayList(_tabs)) {
            t.webView?.let { WebViewFactory.destroy(it) }
            release(t)
            t.savedState = null
        }
        _tabs.clear()
        liveOrder.clear()
        current = null
        // Uyutulmuş gizli sekmeler dahil oturumun önbelleği de silinir. Gizli
        // sekme ya da açık gizli profil yoksa dokunulmaz (WebView sağlayıcısı
        // kapanışta boşuna yüklenmesin).
        if (hadIncognito || IncognitoProfiles.hasSession) {
            IncognitoProfiles.endSession(context, cacheCleared = false)
        }
    }

    /** Sekmeyi görünümden ayırır ama listede tutar. */
    private fun detachView(tab: Tab) {
        val web = tab.webView ?: return
        // Sekmeden çıkılıyor: oluşturucu sonra ölürse buradan geri gelinir.
        saveGoodState(tab)
        web.onPause()
        web.pauseTimers()
        (web.parent as? ViewGroup)?.removeView(web)
    }

    private fun wake(tab: Tab, load: Boolean = true): WebView {
        tab.webView?.let { return it }

        // Köprü sekmeye özel: genel kozmetik CSS'i eşzamansız hesaplanıp
        // *doğru* WebView'e geri itiliyor.
        val bridge = CosmeticBridge(adblock) { prefs.adBlockEnabled && prefs.cosmeticFiltering }
        val web = WebViewFactory.create(context, prefs, bridge, tab.incognito)
        bridge.attach(web)
        tab.bridge = bridge
        web.webViewClient = OrbitWebViewClient(context, tab, adblock, prefs, clientCallbacks)
        web.webChromeClient = OrbitChromeClient(tab, chromeHost)
        web.setOnLongClickListener { chromeHost.onPageLongPress(tab, web) }
        web.setDownloadListener { url, ua, disposition, mime, size ->
            onDownload(url, ua, disposition, mime, size, web)
        }
        // Sekme uyandığında masaüstü tercihi korunmalı.
        if (tab.desktopMode) WebViewFactory.applyDesktopMode(web, true)
        tab.webView = web

        val state = tab.savedState
        val restored = state != null && web.restoreState(state) != null
        if (!restored && load) {
            val url = tab.pendingUrl ?: tab.pageUrl.takeIf { it.isNotEmpty() } ?: prefs.homePage
            // Başlangıç ekranı yerel bir görünüm; WebView boş belge tutar.
            web.loadUrl(if (url == Prefs.HOME_URL) BLANK else url, extraHeaders())
        }
        // Bekleyen adres burada temizlenmez: `loadUrl` eşzamansız çalışır,
        // `onPageStarted` yolda ve `pageUrl` hâlâ boş. Adres çubuğunu
        // ("yeni sekme açıldı ama üstte hâlâ eski URL görünüyor" hatası)
        // yönlendirme anında güncel tutmak için bekleyen URL, gerçek gezinme
        // başlayınca `OrbitWebViewClient.onPageStarted` içinde sıfırlanır;
        // durum geri yüklendiyse zaten anlamsız olduğu için hemen düşer.
        if (restored) tab.pendingUrl = null
        return web
    }

    /** Sekmeyi canlı listede en öne alır ve sınırı aşanları uyutur. */
    private fun touch(tab: Tab) {
        liveOrder.remove(tab)
        liveOrder.add(0, tab)
        val limit = prefs.liveTabLimit.coerceAtLeast(1)
        // Önde bir açılır pencere varsa açanı da canlı kalır: sınır en
        // fazla bir WebView aşılır.
        val opener = current?.opener
        while (liveOrder.size > limit) {
            // Korunan sekmeler uyutulamaz ama listeden de düşmemeli: düşerse
            // canlı WebView'leri bir daha ne sınıra ne [trimMemory]'ye takılır.
            val victim = liveOrder.lastOrNull { it !== current && it !== opener } ?: break
            liveOrder.remove(victim)
            hibernate(victim)
        }
    }

    /**
     * [tab] uyandırılmadan önce, canlı listeye girince sınırı aşacak
     * sekmeleri uyutur. Seçim [touch] ile birebir aynıdır (en eski canlı
     * sekme; geçerli sekme ve onu açan sekme korunur), yalnızca sıra
     * değişir: önce eski WebView yok edilir, sonra yenisi kurulur. Böylece
     * liveTabLimit=1'de iki WebView hiçbir an birlikte canlı olmaz; limit>1'de
     * de uyutulan sekmeler aynıdır. Başlangıç ekranındaki sekmeler (WebView'siz)
     * listede yer tuttuğu için [touch] gibi sayılır.
     */
    private fun makeRoomFor(tab: Tab) {
        val limit = prefs.liveTabLimit.coerceAtLeast(1)
        val opener = tab.opener
        var count = liveOrder.count { it !== tab } + 1
        while (count > limit) {
            val victim = liveOrder.lastOrNull { it !== tab && it !== opener } ?: break
            liveOrder.remove(victim)
            hibernate(victim)
            count--
        }
    }

    /** Sekmenin yükleme ilerlemesi (WebChromeClient); yer tutucuyu kaldırır. */
    fun onTabProgress(tab: Tab, progress: Int) {
        snapshots.onProgress(tab, progress)
    }

    /**
     * [tab]'ın kaydırma konumu geri geldi (ya da beklenmiyor): konumu
     * bekleyen yer tutucu [delayMs] sonra kalkar. Bkz. [TabSnapshots.release].
     */
    fun releaseSnapshot(tab: Tab, delayMs: Long) {
        snapshots.release(tab, delayMs)
    }

    /** Yer tutucu ekran görüntülerini bırakır (bellek baskısı). */
    fun dropSnapshots() {
        snapshots.clear()
    }

    /** Durumu belleğe alıp WebView'i yok eder; oluşturucu belleği geri gelir. */
    private fun hibernate(tab: Tab) {
        val web = tab.webView ?: return
        val bundle = Bundle()
        web.saveState(bundle)
        tab.savedState = bundle
        release(tab)
        WebViewFactory.destroy(web)
    }

    /**
     * Canlı sekmenin "son iyi" durum paketini yeniler ([Tab.lastGoodState]).
     * Kaydırmada değil yalnızca sayfa yüklenince, arka plana geçerken ve
     * sekmeden çıkılırken çağrılır; eski paket yenisiyle değişir, sekme
     * başına tek kopya kalır. Paket bellekte durur, diske yazılmaz.
     */
    fun saveGoodState(tab: Tab) {
        val web = tab.webView ?: return
        // Hata sayfası "iyi durum" değildir; önceki paket korunur.
        if (tab.loadError != null) return
        if (tab.isHome) {
            tab.lastGoodState = null
            return
        }
        try {
            val bundle = Bundle()
            tab.lastGoodState = if (web.saveState(bundle) != null) bundle else null
        } catch (_: Throwable) {
            tab.lastGoodState = null
        }
        // Canlı sekmede uyandırmadan kalan eski paket artık bayat (uyutulunca
        // yenisi alınır); ikinci kopya olarak bellekte durmasın.
        if (tab.lastGoodState != null) tab.savedState = null
    }

    /** Sekme kapatılınca çağrılır (bekleyen gecikmeli işler iptal edilsin diye). */
    var onTabClosed: ((Tab) -> Unit)? = null

    /** Sekmenin yüklenmeyi bekleyen (canlı WebView'i olmayan) bir sayfası var mı? */
    /**
     * Sekmede indirme başladı. Chrome gibi: adres çubuğu önceki sayfaya
     * döner; sekmede hiç sayfa yoksa (indirme için açılmış yeni sekme,
     * dış uygulamadan gelen bağlantı, geri yüklenen indirme adresi)
     * sekme kapanır ya da başlangıç ekranından geldiyse oraya döner.
     * Sekme değiştiyse true.
     */
    fun onDownloadStarted(tab: Tab): Boolean {
        if (tab !in _tabs) return false
        tab.pendingUrl = null
        if (hasPage(tab)) return false
        if (tab.fromHome || (_tabs.size == 1 && tab.opener == null)) {
            blankToHome(tab)
            return true
        }
        close(tab)
        return true
    }

    /** Sekmede bir sayfa açıldı mı (yalnızca indirmeye dönüşen adres sayılmaz). */
    private fun hasPage(tab: Tab): Boolean {
        val list = runCatching { tab.webView?.copyBackForwardList() }.getOrNull()
        return tab.pageUrl.isNotEmpty() && tab.pageUrl != BLANK ||
            list != null && (0 until list.size).any {
                val u = list.getItemAtIndex(it)?.url
                u != null && u != BLANK
            }
    }

    private fun blankToHome(tab: Tab) {
        tab.fromHome = false
        tab.isHome = true
        tab.pageUrl = ""
        tab.title = ""
        // Başlangıç ekranının taşıyıcısı boş belge.
        tab.webView?.loadUrl(BLANK)
    }

    /**
     * Sekmede gezinilen adres PDF çıktı: aynı sekmede gösterilir. Altta sayfa
     * varsa "geri" ona, adres başlangıç ekranından girildiyse oraya döner;
     * sekme bu bağlantı için açıldıysa kapanır.
     */
    fun showPdf(tab: Tab, create: (ownsTab: Boolean) -> com.orbit.browser.pdf.PdfPage) {
        if (tab !in _tabs) return
        tab.pendingUrl = null
        var owns = false
        if (!hasPage(tab)) {
            owns = !tab.fromHome && (tab.fromExternal || _tabs.size > 1)
            blankToHome(tab)
            if (owns) tab.startedAtHome = false
        }
        tab.pdf = create(owns)
    }

    fun isDormant(tab: Tab): Boolean = !tab.isLive && !idleHome(tab)

    /**
     * Canlı WebView'lerin oluşturucu önceliğini yeniden uygular (son çare
     * bayrağı, uygulama görünürlüğü ya da ses durumu değişti); bkz.
     * [WebViewFactory.applyRendererPriority]. [keepWhenHidden] verilmezse
     * ses durumu sistemden okunur.
     */
    fun updateRendererPriority(keepWhenHidden: Boolean? = null) {
        for (tab in _tabs) {
            tab.webView?.let {
                if (keepWhenHidden == null) WebViewFactory.applyRendererPriority(it, prefs)
                else WebViewFactory.applyRendererPriority(it, prefs, keepWhenHidden)
            }
        }
    }

    /** WebView'e bağlı her şeyi bırakır; sırada bekleyen sorgular boşa düşer. */
    private fun release(tab: Tab) {
        tab.bridge?.detach()
        tab.bridge = null
        tab.webView = null
        // Yeni WebView adresi yeniden dener; hata sürerse yeniden bildirilir.
        tab.loadError = null
        // Yarım kalan yükleme WebView'le birlikte bitti.
        tab.progress = 100
        // Uyutulan sekmenin durumu [Tab.savedState]'te; ölümde ise çağıran
        // paketi önceden alır. Her iki durumda ikinci kopya tutulmaz.
        tab.lastGoodState = null
    }

    /**
     * Sistem bellek baskısı bildirdiğinde geçerli sekme dışındaki her şey uyur.
     *
     * [critical] ise uyuyan sekmelerin geri/ileri geçmişi (WebView durum
     * paketi) de atılır; sekme yalnızca adresini korur ve seçildiğinde o
     * adresi yeniden yükler. Sekme sayısında üst sınır yok; her biri birkaç
     * yüz KB'lık paket tutabildiği için kritik baskıda bu Java yığını da
     * geri verilir.
     */
    fun trimMemory(critical: Boolean = false) {
        for (tab in ArrayList(liveOrder)) {
            if (tab !== current) {
                liveOrder.remove(tab)
                hibernate(tab)
            }
        }
        for (closed in closedTabs) closed.state = null
        if (critical) {
            for (tab in _tabs) {
                if (tab === current || tab.webView != null || tab.savedState == null) continue
                tab.savedState = null
                if (!tab.isHome && tab.pendingUrl == null) {
                    tab.pendingUrl = tab.pageUrl.takeIf { it.isNotEmpty() }
                }
            }
        }
    }

    /**
     * Sekmenin oluşturucusu öldü: WebView'i bırakılır, sekme listede kalır ve
     * adresini korur. Seçildiğinde (ya da geçerli sekmeyse hemen, çağıran
     * [select] ile) yeni bir WebView'de yeniden yüklenir.
     *
     * Ölü süreçten durum paketi alınamaz; bunun yerine son iyi paket
     * ([Tab.lastGoodState]) uyutma paketinin yerine konur ve [wake] onu
     * mevcut yoldan geri yükler: geçmiş ve kaydırma konumu korunur. Yedek
     * olarak ölüm anındaki kaydırma konumu [Tab.restoreScrollY]'de saklanır.
     *
     * [keepPosition] false ise (aynı sayfa kısa sürede yine öldü) paket ve
     * konum atılır, sayfa baştan yüklenir: ağır derin konum döngüyü beslemesin.
     *
     * @return sekme geçerli sekmeyse true
     */
    fun onRendererGone(tab: Tab, keepPosition: Boolean = true): Boolean {
        val web = tab.webView ?: return false
        val good = tab.lastGoodState
        val scrollY = web.lastScrollY
        val url = tab.pageUrl
        liveOrder.remove(tab)
        release(tab)
        WebViewFactory.destroyDead(web)
        if (keepPosition && !tab.isHome) {
            // Sayfa bitmeden öldüyse elde yalnızca uyandığı uyutma paketi olabilir.
            tab.savedState = good ?: tab.savedState
            tab.restoreScrollY = scrollY
            tab.restoreScrollUrl = url.takeIf { it.isNotEmpty() }
        } else {
            tab.savedState = null
            tab.restoreScrollY = 0
            tab.restoreScrollUrl = null
        }
        if (!tab.isHome && tab.pendingUrl == null) {
            tab.pendingUrl = url.takeIf { it.isNotEmpty() }
        }
        return tab === current
    }

    /**
     * Uygulama arka plana geçti ve ses çalmıyor: geçerli sayfa ve tüm
     * zamanlayıcılar duraklatılır. Böylece arka planda betik, animasyon ve
     * ağ yoklamaları CPU ile pil harcamaz. Ses çalarken çağrılmaz (bkz. [onPause]).
     */
    fun pauseForBackground() {
        val web = current?.webView ?: return
        web.onPause()
        web.pauseTimers()
        pausedInBackground = true
    }

    /**
     * Ön plana dönüldü. `pauseTimers` süreç genelidir: yalnızca bu sınıfın
     * duraklatmasını değil, web uygulaması penceresinin (`WebappActivity`)
     * kendi `onPause`'unda yaptığı duraklatmayı da geri alır. O pencereden
     * dönünce sekmenin zamanlayıcıları donuk kalıyordu.
     */
    fun resumeFromBackground() {
        val web = current?.webView
        if (pausedInBackground) web?.onResume()
        pausedInBackground = false
        web?.resumeTimers()
    }

    private var pausedInBackground = false

    fun extraHeaders(): Map<String, String> = WebViewFactory.privacyHeaders(prefs)

    fun loadInCurrent(url: String) {
        val tab = current ?: newTab(url)
        tab.fromExternal = false
        tab.pdf = null
        tab.fromHome = tab.isHome && url != Prefs.HOME_URL
        tab.isHome = url == Prefs.HOME_URL
        val target = if (tab.isHome) BLANK else url
        if (tab.isHome) tab.pageUrl = ""
        val web = tab.webView
        if (web != null) {
            web.loadUrl(target, extraHeaders())
        } else {
            tab.pendingUrl = url
            select(tab)
        }
    }

    /** Yenile: sertifika hatasıyla açılamayan sayfada altta kalan eskisi değil, o adres denenir. */
    fun reload(tab: Tab) {
        val web = tab.webView ?: return
        // Hata sayfası WebView'e işlenmemişse `reload` önceki sayfayı yenilerdi.
        val failed = tab.sslError?.url ?: tab.loadError?.let { error ->
            error.stale = true
            error.url.takeUnless { MainFrameUrl.same(it, web.url) }
        }
        tab.sslError = null
        if (failed != null) web.loadUrl(failed, extraHeaders()) else web.reload()
    }

    /**
     * Kullanıcı sertifika hatasına rağmen devam etmeyi seçti: istisna
     * hatırlanır ve açılamayan adres (iptalden sonra WebView önceki sayfada
     * olabilir) hatanın geldiği sekmede yeniden yüklenir. Sekme bu arada
     * kapandıysa hiçbir şey yapılmaz.
     */
    fun proceedPastSslError(tab: Tab, error: android.net.http.SslError) {
        if (tab !in _tabs || !SslExceptions.allow(tab.incognito, error)) return
        tab.sslError = null
        val web = tab.webView
        if (web != null) {
            web.loadUrl(error.url, extraHeaders())
        } else {
            tab.savedState = null
            tab.pendingUrl = error.url
            if (tab === current) select(tab)
        }
    }

    /**
     * Sertifika hatasından vazgeçildi: sekme, görünümde duran önceki sayfanın
     * adresine döner. Açık bir sayfa yoksa false.
     */
    fun leaveSslError(tab: Tab): Boolean {
        val web = tab.webView ?: return false
        val url = web.committedUrl ?: return false
        tab.sslError = null
        tab.pendingUrl = null
        tab.pageUrl = url
        tab.title = web.title.orEmpty()
        tab.allowlisted = prefs.isAllowlisted(com.orbit.browser.util.UrlUtils.host(url))
        return true
    }

    private companion object {
        const val BLANK = "about:blank"
        const val MAX_SESSION_URL_CHARS = 8192
        const val MAX_SESSION_TITLE_CHARS = 200
        const val MAX_CLOSED_TABS = 10
        const val MAX_CLOSED_STATES = 3
    }

    /**
     * Uygulama arka plana geçerken WebView bilerek duraklatılmıyor:
     * `WebView.onPause` + `pauseTimers` çağrıları Chromium'un ses hattını
     * susturuyordu. Ses (radyo, video sesi) arka planda çalışabilsin diye
     * yalnızca gerçek hibernate sırasında (bellek baskısı, sekme kapatma)
     * WebView durdurulur; sıradan arka plana geçişte Chromium kendi başına
     * yükü azaltır. Süreç foreground kalabilsin diye MainActivity ayrıca
     * `MediaKeepAliveService` başlatır — kullanıcı bildirimdeki "Durdur"
     * düğmesiyle her an durdurabilir.
     */
    fun onPause() {
        // Bilerek boş: sekme arka plana geçse bile WebView'ı susturmuyoruz.
    }

    fun onResume() {
        // WebView.onResume çağırmaya gerek yok — onPause hiç çağrılmadı.
    }

    fun updateTheme() {
        for (tab in _tabs) {
            tab.webView?.let {
                WebViewFactory.applyTheme(it, prefs)
                // Karartma ayarı ya da tema değişmiş olabilir; taban rengi de
                // yeniden hesaplanır (aksi hâlde eski renk sayfanın altında kalır).
                WebViewFactory.applyBaseBackground(it, prefs, blank = tab.isHome)
            }
        }
    }

    /**
     * Gizli olmayan sekmelerin adres + başlık listesini *her zaman* diske
     * ("son oturum") yazar. [Prefs.restoreTabs] artık yalnızca soğuk açılışta
     * bu kaydın okunup okunmayacağını belirler; kayıt ayrıca süreç ölümünde
     * (durum paketi sığmadıysa) yedek olarak kullanılır. Gizli sekmelerin
     * adresleri diske asla yazılmaz.
     */
    fun saveSession() {
        prefs.savedSession = sessionJson(includeIncognito = false) ?: ""
    }

    /**
     * Sekme listesinin JSON hâli: adres, başlık, gizli bayrağı ve geçerli
     * sekmenin sırası. WebView geçmişi (durum paketi) bilerek alınmaz; hem
     * büyük hem de `onSaveInstanceState` paketi 1 MB Binder sınırına takılır.
     * Kaydedilecek sekme yoksa null.
     */
    fun sessionJson(includeIncognito: Boolean): String? {
        val saved = _tabs.filter { includeIncognito || !it.incognito }
        if (saved.isEmpty()) return null
        return try {
            val array = org.json.JSONArray()
            var selectedIndex = 0
            for (tab in saved) {
                val url = if (tab.isHome) Prefs.HOME_URL else tab.displayUrl()
                // Dev `data:` adresleri paketi ve dosyayı şişirir; geri
                // yüklenmeleri de anlamsız. Böyle sekmeler atlanır.
                if (url.length > MAX_SESSION_URL_CHARS) continue
                if (tab === current) selectedIndex = array.length()
                val obj = org.json.JSONObject()
                obj.put("url", url.ifEmpty { Prefs.HOME_URL })
                obj.put("title", tab.title.take(MAX_SESSION_TITLE_CHARS))
                if (tab.incognito) obj.put("incognito", true)
                if (tab.desktopMode) obj.put("desktop", true)
                tab.pdf?.let { obj.put("pdf", it.toJson()) }
                array.put(obj)
            }
            if (array.length() == 0) return null
            val root = org.json.JSONObject()
            root.put("selectedIndex", selectedIndex)
            root.put("tabs", array)
            root.toString()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * [json] (varsayılan: diskteki son oturum) içindeki sekmeleri açar.
     * Yalnızca seçili sekme hemen canlanır; diğerleri [Tab.pendingUrl] ile
     * bekler ve seçildiklerinde yüklenir (1 GB cihazda hepsini aynı anda
     * WebView'e yüklemek oluşturucu belleğini tüketirdi).
     *
     * [Prefs.restoreTabs] burada denetlenmez; ne zaman geri yükleneceğine
     * çağıran (MainActivity) karar verir.
     *
     * [selectRestored] false ise hiçbir sekme seçilmez (canlanmaz): çağıran
     * hemen ardından yeni bir sekme açıp seçecekse eski seçili sekmenin
     * WebView'i boşuna kurulmasın.
     */
    fun restoreSession(json: String = prefs.savedSession, selectRestored: Boolean = true): Boolean {
        if (json.isEmpty()) return false

        return try {
            val root = org.json.JSONObject(json)
            val selectedIndex = root.optInt("selectedIndex", 0)
            val array = root.optJSONArray("tabs") ?: return false
            if (array.length() == 0) return false

            var selectedTab: Tab? = null
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val url = obj.optString("url", "").ifEmpty { Prefs.HOME_URL }
                val tab = newTab(url, incognito = obj.optBoolean("incognito", false), select = false)
                tab.title = obj.optString("title", "")
                tab.desktopMode = obj.optBoolean("desktop", false)
                tab.pdf = obj.optJSONObject("pdf")?.let { com.orbit.browser.pdf.PdfPage.fromJson(it) }
                if (tab.pdf?.ownsTab == true) tab.startedAtHome = false
                if (i == selectedIndex) selectedTab = tab
            }

            val target = selectedTab ?: _tabs.firstOrNull() ?: return false
            if (selectRestored) select(target)
            true
        } catch (_: Exception) {
            false
        }
    }
}
