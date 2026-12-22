package com.orbit.browser.browser

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.orbit.browser.BuildConfig
import com.orbit.browser.adblock.AdblockService
import com.orbit.browser.adblock.RequestTypes
import com.orbit.browser.data.Prefs
import com.orbit.browser.media.MediaPlaybackTracker
import com.orbit.browser.util.UrlUtils
import org.json.JSONObject

/**
 * Engelleme kararlarının verildiği yer.
 *
 * [shouldInterceptRequest] arka plan iş parçacıklarından ve saniyede yüzlerce
 * kez çağrılır; bu yüzden burada tahsis ve kilit en aza indirildi.
 */
class OrbitWebViewClient(
    private val context: Context,
    private val tab: Tab,
    private val adblock: AdblockService,
    private val prefs: Prefs,
    private val callbacks: Callbacks
) : WebViewClient() {

    interface Callbacks {
        fun onPageUrlChanged(tab: Tab, url: String)
        fun onPageStarted(tab: Tab)
        fun onPageFinished(tab: Tab)
        fun onBlockedCountChanged(tab: Tab)
        fun onExternalIntent(tab: Tab, uri: Uri): Boolean

        /**
         * Kullanıcı [from] sayfasında, bir uygulamanın açabileceği bir web
         * bağlantısına dokunmuş olabilir. `true` gezinmeyi durdurur; sitede
         * kalmak seçilirse [proceed] bağlantıyı yükler.
         */
        fun onWebLink(tab: Tab, uri: Uri, from: String, proceed: () -> Unit): Boolean = false

        /** Sunucu kullanıcı adı/parola istiyor (HTTP 401); varsayılan: iptal. */
        fun onHttpAuthRequest(tab: Tab, handler: android.webkit.HttpAuthHandler, host: String) =
            handler.cancel()

        /** Yenilenen sayfa bir form gönderimiydi; varsayılan: yeniden gönderme. */
        fun onFormResubmission(tab: Tab, dontResend: android.os.Message, resend: android.os.Message) =
            dontResend.sendToTarget()

        /**
         * WebView'in oluşturucu süreci öldü (çoğunlukla düşük bellekte
         * sistem öldürdü). [view] artık kullanılamaz; yalnızca hiyerarşiden
         * çıkarılıp yok edilmeli.
         */
        fun onRendererGone(tab: Tab, view: WebView)

        /** Ana belgenin sertifikası doğrulanamadı; sayfa açılmadı. */
        fun onMainFrameSslError(tab: Tab, url: String, error: android.net.http.SslError) {}

        /** Ana belge açılamadı ([Tab.loadError] dolu). */
        fun onLoadError(tab: Tab) {}

        /**
         * Ana çerçeve bir dosya adresine gidiyor ve indirme olarak ele
         * alındı (gezinme iptal). Ana iş parçacığında çağrılır.
         */
        fun onFileNavigation(tab: Tab, view: WebView, url: String, referer: String?) {
            DownloadHelper.enqueue(
                view.context, url, null, null, null, -1,
                cookies = (view as? OrbitWebView)?.cookies,
                referer = referer
            )
        }
    }

    private val mainFrame = MainFrameUrl()

    /** Son kozmetik enjeksiyonun adresi ve hazırlanmış betiği (ana iş parçacığı). */
    private var cosmeticUrl: String? = null
    private var cosmeticJs: String? = null

    /**
     * Engellenen istek için iptal yanıtı.
     *
     * Görseller için 1x1 saydam GIF dönerek sayfa düzeninin kaymasını engeller.
     * Diğer istekler için bilerek `null` gövdeli yanıt döner: `null` akış isteği
     * düşürür ve sayfa `onerror` görür. (Via'daki mantığın aynısı.)
     */
    private fun blockedResponse(request: WebResourceRequest, url: String, type: String): WebResourceResponse {
        val isImage = type == "image" || isImageRequest(request, url)
        return if (isImage) BLOCKED_IMAGE else BLOCKED
    }

    private fun isImageRequest(request: WebResourceRequest, url: String): Boolean {
        // Küçük harfe çevrilmiş kopya çıkarılmaz; uzantı yerinde karşılaştırılır.
        val path = request.url.path.orEmpty()
        for (ext in IMAGE_EXTENSIONS) {
            if (path.endsWith(ext, ignoreCase = true)) return true
        }
        return request.requestHeaders["Accept"]?.contains("image/") == true
    }

    /** 204: Chromium gezinmeyi iptal eder, önceki sayfa yerinde kalır. */
    private fun noContent() = WebResourceResponse(
        "application/octet-stream",
        "utf-8",
        204,
        "No Content",
        null,
        java.io.ByteArrayInputStream(ByteArray(0))
    )

    /** Sayaçları işleyip iptal yanıtını döndürür. */
    private fun blockedFor(request: WebResourceRequest, url: String, type: String): WebResourceResponse {
        adblock.onBlocked()
        tab.countBlocked()
        tab.requests.record(request.url.host, url, type, true)
        callbacks.onBlockedCountChanged(tab)
        if (BuildConfig.DEBUG) Log.d(TAG, "engellendi $url")
        return blockedResponse(request, url, type)
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        // Teşhis: dış dilim (`WebView.APICallback...`) ile bu dilim arasındaki
        // fark, geri çağrının gövdesi çalışmadan önce geçen kuyruk beklemesidir.
        // Yalnızca hata ayıklama derlemesinde; release'te tek bir sabit okuma.
        val tracing = BuildConfig.DEBUG
        if (tracing) android.os.Trace.beginSection("OrbitSir")
        try {
        // Файловая навигация (.apk и пр.): сайты без Content-Disposition
        // (auroraoss.com отдаёт APK как octet-stream) не запускают системный
        // DownloadListener, а WebView отражал бы пустую страницу. Перехват
        // ЛЮБОЙ main-frame навигации на такой URL (клики, target=_blank,
        // редиректы) — скачивание через DownloadManager, навигация потреблена.
        if (request.isForMainFrame && isFileUrl(request.url)) {
            // Arka plan iş parçacığındayız: `view.url` okunamaz, Referer
            // WebView'in bu gezinme için hesapladığı başlıktan alınır.
            val referer = request.requestHeaders
                ?.entries?.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value
            val fileUrl = request.url.toString()
            view.post { callbacks.onFileNavigation(tab, view, fileUrl, referer) }
            // 204: Chromium gezinmeyi işlemez; sekme önceki sayfada kalır.
            // Eskiden 200 + boş gövde, adresi dosya olan boş bir sayfa
            // açıyordu; oturum geri yüklenince indirme yeniden başlıyordu.
            return noContent()
        }
        // `request.url` zaten çözümlenmiş bir `Uri`: metin ve ana bilgisayar
        // buradan bir kez okunur, aşağıdaki hiçbir adım adresi yeniden
        // ayrıştırmaz.
        val url = request.url.toString()
        val host = request.url.host
        if (request.isForMainFrame) {
            mainFrame.onRequest(url)
            tab.loadError?.stale = true
        }
        // WebView bu adresi sertifika hatasını bize sormadan açabilir ama bu
        // sekmede geçerli bir istisna yok: istek ağa çıkmadan kesilir.
        if (SslExceptions.hasSuspects) {
            SslExceptions.suspect(tab.incognito, url)?.let { error ->
                if (!request.isForMainFrame) return BLOCKED
                view.post { onMainFrameSslError(url, error) }
                return noContent()
            }
        }
        // Турбо: популярные CDN-библиотеки отдаются из локального кэша
        // (эффективное значение с учётом пер-сайт профиля). Özellik
        // kapalıyken tek bir `volatile` okumayla geçilir.
        if (prefs.libCacheAnywhere) {
            LibCache.match(context, prefs, url, host)?.let { return it }
        }
        // Kozmetik CSS isteğini yakala: Via'daki gibi <link> üzerinden
        // gelen CSS isteğine doğrudan stil yanıtı dönülür.
        if (url.endsWith(COSMETIC_CSS_PATH) && request.url.path == COSMETIC_CSS_PATH) {
            val pageUrl = tab.pageUrl
            val css = if (prefs.adBlockEnabled && prefs.cosmeticFiltering && pageUrl.isNotEmpty()) {
                adblock.engine.cosmetic(pageUrl)?.css.orEmpty()
            } else ""
            return WebResourceResponse(
                "text/css",
                "utf-8",
                200,
                "OK",
                CSS_HEADERS,
                css.toByteArray().inputStream()
            )
        }

        // Denetimler ucuzdan pahalıya sıralı: alan okumaları önce, motor en son.

        // Ana çerçeve hiçbir zaman engellenmez: gezinmeyi tamamen kırar.
        if (request.isForMainFrame) return null

        val pageUrl = tab.pageUrl
        if (tab.allowlisted || !prefs.adBlockEnabled || pageUrl.isEmpty() || !UrlUtils.isHttp(url)) {
            // Engelleme yok; yine de "Ağ istekleri" paneli için sayılır.
            if (UrlUtils.isHttp(url)) tab.requests.record(host, url, RequestTypes.of(request, url), false)
            return null
        }

        val type = RequestTypes.of(request, url)

        // Standart düzey: sitenin kendi alan adından gelen istekler engellenmez.
        if (prefs.blockingLevel == Prefs.BLOCK_STANDARD && host != null && isFirstParty(host, pageUrl)) {
            tab.requests.record(host, url, type, false)
            return null
        }

        // Hızlı yol: kuralların dörtte üçü tek bir ana bilgisayar adından
        // ibaret ve bunlar sıralı bir dizide ikili aramayla yanıtlanıyor —
        // JNI sınırı geçilmiyor, adres ayrıştırılmıyor, motorun global
        // kilidi alınmıyor. Tablo motor hazır olmadan önce kurulduğu için
        // soğuk açılışta da engelleme çalışır.
        if (host != null && adblock.hosts.blocks(host)) {
            return blockedFor(request, url, type)
        }

        // Aynı sayfa aynı adresi çoğu kez birden fazla ister; tekrarlar
        // motora hiç gitmez.
        val cache = adblock.decisions
        val method = request.method ?: "GET"
        val cached = cache.get(url, pageUrl, type, method)
        val blocked = if (cached != null) {
            cached
        } else {
            // `blocks` motor yoksa da güvenli biçimde false döner; ayrıca
            // `isValid` sorgusu yapmak kilidi istek başına ikinci kez almak
            // demekti.
            adblock.engine.blocks(url, pageUrl, type, method).also {
                cache.put(url, pageUrl, type, method, it)
            }
        }

        if (!blocked) {
            tab.requests.record(host, url, type, false)
            return null
        }
        return blockedFor(request, url, type)
        } finally {
            if (tracing) android.os.Trace.endSection()
        }
    }

    /**
     * Android 8+ WebView'in oluşturucusu ayrı süreçte çalışır (SM-G530FZ'de
     * de: `sandboxed_process`, ~110 MB). 1 GB'lık cihazda düşük bellek
     * katili onu sık sık öldürür. Bu metot ezilmeden `false` dönerse sistem
     * uygulamanın kendisini de sonlandırıyordu: sayfa öldüğünde tarayıcı
     * çöküyordu. Artık sekme yerinde kalır, WebView'i bırakılır.
     */
    @android.annotation.TargetApi(26)
    override fun onRenderProcessGone(
        view: WebView,
        detail: android.webkit.RenderProcessGoneDetail
    ): Boolean {
        Log.w(
            TAG,
            "oluşturucu öldü: çöktü=${detail.didCrash()}, " +
                "öncelik=${detail.rendererPriorityAtExit()}, ${tab.pageUrl}"
        )
        // Metin buna göre seçilir: çöküş mü, sistemin öldürmesi mi.
        tab.rendererCrashed = detail.didCrash()
        callbacks.onRendererGone(tab, view)
        return true
    }

    /**
     * Sertifika hatasında yükleme iptal edilir; yalnızca kullanıcının aynı
     * yer ve aynı sertifika için verdiği istisna ([SslExceptions]) geçer. Eskiden
     * kullanıcıya hiçbir şey söylenmiyor, sayfa sessizce boş kalıyordu. Android
     * 7'den eski cihazların sertifika deposu Let's Encrypt (ISRG Root X1) gibi
     * yeni kökleri tanımadığı için bu, o cihazlarda sık görülüyor. Yalnızca
     * açılmaya çalışılan sayfanın kendisi için bildirilir; alt kaynaklar sessiz.
     *
     * Karar beklenirken [android.webkit.SslErrorHandler] elde tutulmaz: istek
     * iptal edilir, kullanıcı devam ederse adres yeniden yüklenir.
     */
    override fun onReceivedSslError(
        view: WebView,
        handler: android.webkit.SslErrorHandler,
        error: android.net.http.SslError
    ) {
        if (SslExceptions.isAllowed(tab.incognito, error)) {
            handler.proceed()
            return
        }
        handler.cancel()
        val url = error.url.orEmpty()
        if (mainFrame.matches(url, tab.pageUrl)) onMainFrameSslError(url, error)
    }

    @android.annotation.TargetApi(23)
    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
        if (!request.isForMainFrame) return
        onMainFrameLoadError(request.url.toString(), error.errorCode, error.description?.toString().orEmpty())
    }

    /** Android 5'te yalnızca bu çağrılır ve yalnızca ana belge için. */
    @Deprecated("Deprecated in Java")
    override fun onReceivedError(view: WebView, errorCode: Int, description: String?, failingUrl: String?) {
        if (android.os.Build.VERSION.SDK_INT >= 23) return
        onMainFrameLoadError(failingUrl.orEmpty(), errorCode, description.orEmpty())
    }

    private fun onMainFrameLoadError(url: String, errorCode: Int, description: String) {
        // Durdurulan yükleme hata değildir; sertifika hatasının kendi akışı var.
        if (url.isEmpty() || url == BLANK || description.contains("ERR_ABORTED")) return
        if (MainFrameUrl.same(tab.sslError?.url, url)) return
        tab.loadError = LoadError.of(url, errorCode, description, NetworkReturn.isOnline(context))
        // Bildirim `onPageStarted`den önce gelebilir: adres çubuğu açılamayanı göstersin.
        tab.isHome = false
        tab.pageUrl = url
        tab.pendingUrl = null
        callbacks.onLoadError(tab)
    }

    private fun onMainFrameSslError(url: String, error: android.net.http.SslError) {
        tab.loadError = null
        tab.sslError = error
        tab.pageUrl = url
        tab.pendingUrl = null
        callbacks.onMainFrameSslError(tab, url, error)
    }

    override fun onReceivedHttpAuthRequest(
        view: WebView,
        handler: android.webkit.HttpAuthHandler,
        host: String,
        realm: String
    ) = callbacks.onHttpAuthRequest(tab, handler, host)

    override fun onFormResubmission(
        view: WebView,
        dontResend: android.os.Message,
        resend: android.os.Message
    ) = callbacks.onFormResubmission(tab, dontResend, resend)

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url
        val scheme = uri.scheme?.lowercase()
        // http/https dışındaki şemalar (tel:, mailto:, intent:, market:) sisteme devredilir.
        if (scheme != null && scheme != "http" && scheme != "https" && scheme != "about") {
            // `intent:` herhangi bir uygulamayı açabilir: reklam betiği kendi
            // kendine mağazaya atamasın diye dokunuş (ya da onun yönlendirmesi) aranır.
            if (scheme == "intent" && !request.hasGesture() &&
                !(android.os.Build.VERSION.SDK_INT >= 24 && request.isRedirect)
            ) return true
            return callbacks.onExternalIntent(tab, uri)
        }
        if (offerApp(view, request)) return true
        if (prefs.doNotTrack && withPrivacyHeaders(view, request)) return true
        if (request.isForMainFrame) mainFrame.onRequest(uri.toString())
        return false
    }

    /** Kullanıcının başlattığı son gezinmenin anı; 0 = gezinme betikten ya da adres çubuğundan. */
    private var gestureNavAt = 0L

    /**
     * Dokunulan (ya da onun yönlendirmesiyle varılan: `t.co`, kısa adresler)
     * bağlantı için uygulama önerilir. Aynı sitede gezinirken ve kullanıcının
     * az önce ayrıldığı siteye dönüşte (başka sitede oturum açma) sorulmaz.
     */
    private fun offerApp(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (android.os.Build.VERSION.SDK_INT < 24 || !request.isRedirect) {
            gestureNavAt = if (request.hasGesture()) now else 0L
        }
        if (gestureNavAt == 0L || now - gestureNavAt > GESTURE_REDIRECT_MS) return false
        val from = (view as? OrbitWebView)?.committedUrl ?: return false
        val uri = request.url
        if (!UrlUtils.isHttp(from) || AppLinks.sameSite(from, uri) || cameFrom(view, uri)) return false
        return callbacks.onWebLink(tab, uri, from) {
            gestureNavAt = 0L
            val headers = HashMap(if (prefs.doNotTrack) WebViewFactory.privacyHeaders(prefs) else emptyMap())
            referrer(android.net.Uri.parse(from), uri)?.let { headers["Referer"] = it }
            view.loadUrl(uri.toString(), headers)
        }
    }

    private fun cameFrom(view: WebView, uri: Uri): Boolean {
        val list = view.copyBackForwardList()
        val last = list.currentIndex - 1
        return (last downTo maxOf(0, last - RECENT_PAGES + 1)).any { AppLinks.sameSite(list.getItemAtIndex(it)?.url, uri) }
    }

    /** Android 7'den eskilerde WebView yalnızca bu biçimi çağırır; adres izlemek için. */
    @Deprecated("Deprecated in Java")
    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
        if (UrlUtils.isHttp(url)) mainFrame.onRequest(url)
        return false
    }

    /**
     * WebView'de sayfanın başlattığı gezinmeye başlık eklemenin yolu yok;
     * yalnızca `loadUrl(url, headers)` başlık taşır. Do Not Track açıkken
     * kullanıcının tıkladığı bağlantılar bu yüzden başlıklarla yeniden
     * yüklenir (DNT + Sec-GPC). Yönlendirmeler, kullanıcı hareketi olmayan
     * betik gezinmeleri (`location.replace` geçmişi bozmasın diye) ve aynı
     * belgedeki çapa (#) gezinmeleri WebView'e bırakılır. POST istekleri
     * buraya hiç gelmez.
     */
    private fun withPrivacyHeaders(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame || !request.hasGesture()) return false
        if (android.os.Build.VERSION.SDK_INT >= 24 && request.isRedirect) return false
        val uri = request.url
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return false
        val current = view.url?.let(android.net.Uri::parse)
        if (current != null && uri.fragment != null &&
            current.buildUpon().fragment(null).build() == uri.buildUpon().fragment(null).build()
        ) return false

        val headers = HashMap(WebViewFactory.privacyHeaders(prefs))
        referrer(current, uri)?.let { headers["Referer"] = it }
        view.loadUrl(uri.toString(), headers)
        return true
    }

    /**
     * Tarayıcının varsayılan `strict-origin-when-cross-origin` kuralı: aynı
     * köken tam adres, farklı köken yalnızca köken, HTTPS'ten HTTP'ye hiç.
     */
    private fun referrer(from: android.net.Uri?, to: android.net.Uri): String? {
        if (from == null) return null
        val fs = from.scheme?.lowercase()
        if (fs != "http" && fs != "https") return null
        if (fs == "https" && to.scheme?.lowercase() == "http") return null
        val sameOrigin = fs == to.scheme?.lowercase() && from.host == to.host && from.port == to.port
        return if (sameOrigin) {
            from.buildUpon().fragment(null).build().toString()
        } else {
            "$fs://${from.encodedAuthority}/"
        }
    }

    // Sayfanın sitesi istek başına yeniden ayrıştırılmasın diye saklanır.
    @Volatile private var siteFor: Pair<String, String>? = null

    private fun isFirstParty(host: String, pageUrl: String): Boolean {
        val cached = siteFor
        val pageSite = if (cached != null && cached.first === pageUrl) {
            cached.second
        } else {
            UrlUtils.site(UrlUtils.host(pageUrl)).also { siteFor = pageUrl to it }
        }
        return pageSite.isNotEmpty() && UrlUtils.site(host.lowercase()) == pageSite
    }

    /** Adı dosya gibi biten web sayfası: "Dosya:Kitap.zip" (wiki), GitHub/GitLab dosya görünümü. */
    private fun isFilePage(uri: android.net.Uri, name: String): Boolean =
        ':' in name || "blob" in uri.pathSegments && uri.getQueryParameter("raw") == null &&
            (uri.host.equals("github.com", true) || uri.host.orEmpty().startsWith("gitlab.", true))

    private fun isFileUrl(uri: android.net.Uri): Boolean {
        val seg = uri.lastPathSegment ?: return false
        val dot = seg.lastIndexOf('.')
        if (dot < 0) return false
        val ext = seg.substring(dot + 1).lowercase()
        // PDF gösterilecekse WebView isteği kendisi yapar: yanıt gerçekten
        // PDF ise DownloadListener'a düşer, ".pdf" ile biten bir web sayfasıysa açılır.
        if (ext == "pdf" && prefs.openPdf) return false
        return ext in FILE_EXTENSIONS && !isFilePage(uri, seg)
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        // "about:blank" başlangıç ekranının taşıyıcısıdır, gerçek gezinme değil.
        if (url != BLANK) tab.isHome = false
        // Taban rengi belgeye göre: başlangıç ekranında tema zemini, gerçek
        // sayfada beyaz (karartma açık değilse). Bkz. `applyBaseBackground`.
        WebViewFactory.applyBaseBackground(view, prefs, blank = url == BLANK)
        tab.pageUrl = url
        if (!MainFrameUrl.same(tab.sslError?.url, url)) tab.sslError = null
        // Hata sayfasının kendi başlangıcı hatayı silmesin: yalnız yeni gezinme.
        tab.loadError?.let { if (it.stale || !MainFrameUrl.same(it.url, url)) tab.loadError = null }
        // Bekleyen adres yalnızca `pageUrl` boşken adres çubuğuna
        // düşer; gerçek gezinme başladığına göre artık gereksiz.
        tab.pendingUrl = null
        tab.blockedOnPage = 0
        tab.requests.clear()
        // Yeni belge: eski belgenin ses veren çerçeveleri artık yok.
        MediaPlaybackTracker.reset(view)
        // Çeviri belgeye özel; yeni sayfa çevrilmemiş açılır.
        PageTranslator.of(view)?.onNewDocument()
        tab.allowlisted = prefs.isAllowlisted(UrlUtils.host(url))
        callbacks.onPageUrlChanged(tab, url)
        callbacks.onPageStarted(tab)
        injectCosmetic(view, url)
        // Belge başı betiği yoksa GPC özelliği en azından burada tanımlanır.
        if (!WebViewFactory.Features.documentStartScript && url != BLANK) {
            if (prefs.doNotTrack) view.evaluateJavascript(WebViewFactory.GPC_SCRIPT, null)
            if (prefs.blockWebRtc) view.evaluateJavascript(WebViewFactory.WEBRTC_BLOCK_SCRIPT, null)
            WebViewFactory.perfScriptFallback(prefs)?.let { view.evaluateJavascript(it, null) }
        }
    }

    override fun onPageFinished(view: WebView, url: String) {
        // Belge başı betiği desteklenmiyorsa site yakınlaştırması burada
        // uygulanır; destekleniyorsa betik zaten belge başında çalıştı.
        if (!WebViewFactory.Features.documentStartScript) {
            val zoom = prefs.pageZoomFor(UrlUtils.host(url))
            if (zoom != Prefs.PAGE_ZOOM_DEFAULT) WebViewFactory.setPageZoomLive(view, zoom)
        }
        // Gizli sekmenin yakınlaştırması diske yazılmadığı için belge başı
        // betiğinde yok; sayfa bitince uygulanır.
        if (tab.incognito) {
            IncognitoProfiles.zoom[UrlUtils.host(url)]?.let { WebViewFactory.setPageZoomLive(view, it) }
        }
        tab.pageUrl = url
        callbacks.onPageUrlChanged(tab, url)
        callbacks.onPageFinished(tab)
        // Belge başında enjeksiyon desteklenmiyorsa ikinci deneme burada olur.
        injectCosmetic(view, url)
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
        mainFrame.onCommit(url)
        // Bir belge açıldı: görünen sayfa artık açılamamış olan değil.
        tab.sslError = null
        // Tek sayfalık uygulamalarda adres yalnızca burada değişir.
        if (url != tab.pageUrl) {
            val samePath = pathOf(url) == pathOf(tab.pageUrl)
            tab.pageUrl = url
            tab.allowlisted = prefs.isAllowlisted(UrlUtils.host(url))
            callbacks.onPageUrlChanged(tab, url)
            // Yalnızca sorgu ya da çapa değiştiyse (kaydırdıkça adresi
            // güncelleyen siteler) seçiciler aynıdır; her seferinde motor
            // sorgusu ve bütün belgenin taranması gerekmez.
            if (!samePath) injectCosmetic(view, url)
        }
    }

    /**
     * Sayfaya özel gizleme CSS'i, prosedürel filtreler ve genel kozmetik
     * taramasının açılışı. Betiğin kendisi `WebViewFactory` tarafından
     * belge başında yüklenir.
     *
     * Aynı adres için üç kez çağrılabiliyor (belge başı, sayfa sonu, tek
     * sayfalık uygulamada adres değişimi). Motor sorgusu ve — asıl pahalı
     * kısım — yüz kilobaytı bulabilen CSS'in JSON'a kaçışlanması bu yüzden
     * adres başına bir kez yapılır, sonraki çağrılar hazır metni kullanır.
     * Betiğin kendisi zaten tekrar uygulamaya karşı korumalı.
     */
    private fun injectCosmetic(view: WebView, url: String) {
        if (!prefs.adBlockEnabled || !prefs.cosmeticFiltering) return
        if (!UrlUtils.isHttp(url) || tab.allowlisted) return

        val cached = if (url == cosmeticUrl) cosmeticJs else null
        val js = cached ?: buildCosmeticJs(url)?.also {
            cosmeticUrl = url
            cosmeticJs = it
        } ?: return

        view.evaluateJavascript(js, null)
    }

    private fun pathOf(url: String): String = url.substringBefore('#').substringBefore('?')

    private fun buildCosmeticJs(url: String): String? {
        val result = adblock.engine.cosmetic(url) ?: return null
        val generic = prefs.genericCosmetic && !result.genericHide
        val hasCss = result.css.isNotEmpty()
        val hasProcedural = result.proceduralJson.length > 2

        if (!hasCss && !hasProcedural && !generic) return null

        val uri = Uri.parse(url)
        val host = uri.host.orEmpty()
        val scheme = uri.scheme ?: "https"

        return buildString {
            append("(function(){var o=window.__orbit;if(!o)return;")
            if (hasCss && host.isNotEmpty()) {
                // Via'nın numarası: 26 KB CSS dizgisini JS olarak V8'e yollamak yerine
                // bir <link> öğesi enjekte edip shouldInterceptRequest'in /orbit_inject_blocker.css
                // isteğini yakalamasını sağlıyoruz. Native Blink CSS parser çalışır.
                append("if(!document.getElementById('__orbit_css')){")
                append("var l=document.createElement('link');l.id='__orbit_css';l.rel='stylesheet';")
                append("l.href='").append(scheme).append("://").append(host).append("/orbit_inject_blocker.css';")
                append("(document.head||document.documentElement).appendChild(l);}")
            }
            if (hasProcedural) {
                append("o.procedural(").append(JSONObject.quote(result.proceduralJson)).append(");")
            }
            append("o.generic(").append(generic)
            if (generic && result.exceptions.isNotEmpty()) append(',').append(JSONObject.quote(result.exceptions))
            append(");")
            append("})();")
        }
    }

    private companion object {
        /** Dokunuştan sonra bu süre içindeki yönlendirmeler de kullanıcının sayılır. */
        private const val GESTURE_REDIRECT_MS = 10_000L
        private const val RECENT_PAGES = 5

        const val BLANK = "about:blank"
        const val TAG = "OrbitBlock"
        const val COSMETIC_CSS_PATH = "/orbit_inject_blocker.css"

        private val IMAGE_EXTENSIONS =
            arrayOf(".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico")

        private val CSS_HEADERS = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Cache-Control" to "no-store, no-cache"
        )

        /** Engellenen görsel yanıtlarının ortak başlıkları; istek başına harita kurulmaz. */
        private val IMAGE_HEADERS = mapOf("Access-Control-Allow-Origin" to "*")

        private val FILE_EXTENSIONS = setOf(
            "apk", "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst",
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods",
            "exe", "msi", "iso", "img", "bin", "deb", "rpm", "jar", "dmg",
            // mp4, mp3, webm… yok: WebView bunları oynatır, oynatamadığını
            // DownloadListener'a verir. mkv'yi güvenilir oynatmaz.
            "mkv"
        )

        /** Bütün engellemelerde paylaşılan iptal yanıtı; gövdesi yok. */
        val BLOCKED = WebResourceResponse("text/plain", "utf-8", null)

        /** Görsel engellemeleri için paylaşılan 1x1 saydam GIF yanıtı. */
        private val GIF_1X1 = byteArrayOf(
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00,
            0x80.toByte(), 0x00, 0x00, 0xff.toByte(), 0xff.toByte(), 0xff.toByte(),
            0x00, 0x00, 0x00, 0x21.toByte(), 0xf9.toByte(), 0x04, 0x01, 0x00,
            0x00, 0x00, 0x00, 0x2c, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00,
            0x01, 0x00, 0x00, 0x02, 0x02, 0x44, 0x01, 0x00, 0x3b
        )

        /** Akış tüketildiği için yanıt nesnesi her seferinde yeni; başlıklar ve gövde paylaşılır. */
        val BLOCKED_IMAGE: WebResourceResponse
            get() = WebResourceResponse(
                "image/gif",
                "utf-8",
                200,
                "OK",
                IMAGE_HEADERS,
                GIF_1X1.inputStream()
            )
    }
}
