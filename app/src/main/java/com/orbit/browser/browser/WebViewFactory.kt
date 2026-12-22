package com.orbit.browser.browser

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.orbit.browser.AppVisibility
import com.orbit.browser.BuildConfig
import com.orbit.browser.R
import com.orbit.browser.data.Prefs
import com.orbit.browser.media.MediaPlaybackTracker

/**
 * WebView kurulumu — ayarların çoğu 1 GB RAM'li bir cihazda akıcı kalmak
 * için seçildi.
 */
object WebViewFactory {

    /**
     * `WebViewFeature.isFeatureSupported` her çağrıda sağlayıcının özellik
     * listesini tarar. Sonuç süreç ömrü boyunca değişmediği için bir kez
     * hesaplanır; WebView kurulumu ve her gezinme (medya gözcüsü) bu
     * yoldan geçer.
     */
    object Features {
        val documentStartScript: Boolean by lazy {
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        }
        val webMessageListener: Boolean by lazy {
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        }
        val algorithmicDarkening: Boolean by lazy {
            WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)
        }
        val forceDark: Boolean by lazy {
            WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)
        }
        val safeBrowsing: Boolean by lazy {
            WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)
        }
    }

    /** Belge başı performans betiği ve onu üreten kaynak metin; değişmediyse yeniden eklenmez. */
    private class PerfScript(val source: String, val handler: ScriptHandler)

    /** Masaüstü görünümü için kullanılan güncel Chrome istemci kimliği. */
    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/152.0.0.0 Safari/537.36"

    private var cosmeticScript: String? = null

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    fun create(context: Context, prefs: Prefs, bridge: CosmeticBridge, incognito: Boolean): OrbitWebView {
        val web = OrbitWebView(context)
        // Profil, WebView'e başka hiçbir şey yapılmadan önce bağlanmalı.
        val incognitoCookies = if (incognito) IncognitoProfiles.attach(web) else null
        val isolated = incognitoCookies != null
        web.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        web.isScrollbarFadingEnabled = true
        // Görünüm `about:blank` ile doğuyor; taban rengi de ona göre.
        applyBaseBackground(web, prefs, blank = true)
        // Yazılım katmanı zayıf GPU'larda kaydırmayı yavaşlatır; donanım açık kalır.
        web.overScrollMode = WebView.OVER_SCROLL_IF_CONTENT_SCROLLS

        val s = web.settings
        s.javaScriptEnabled = prefs.javaScriptEnabled
        s.domStorageEnabled = true
        s.loadsImagesAutomatically = !prefs.blockImages
        s.blockNetworkImage = prefs.blockImages
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.setSupportZoom(true)
        s.setSupportMultipleWindows(true)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.mediaPlaybackRequiresUserGesture = true
        s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        // Konum istekleri site izinleriyle yönetilir (PermissionPrompter).
        s.setGeolocationEnabled(true)
        // Passkey (WebAuthn): tarayıcı kipinde her site için. Android 14+
        // Kimlik Bilgisi Yöneticisi'ne gider; kullanıcı kendi parola
        // yöneticisini (Google, Bitwarden, 1Password...) seçer. Manifest'teki
        // CREDENTIAL_MANAGER_SET_ORIGIN izni bunun için gerekli.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
            try {
                WebSettingsCompat.setWebAuthenticationSupport(
                    s, WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER
                )
            } catch (t: Throwable) {
                Log.w(TAG, "WebAuthn açılamadı: ${t.message}")
            }
        }
        s.saveFormData = false
        s.cacheMode = if (incognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT

        // Ayrı profil yoksa (eski WebView) gizli sekmenin localStorage'ı
        // normal sekmelerle ortak olurdu; en azından o kapatılır. Ayrı
        // profilde depolama oturumla birlikte silindiği için açık kalır ve
        // siteler bozulmaz.
        if (incognito && !isolated) {
            s.domStorageEnabled = false
        }

        applyTheme(web, prefs)
        applyPageZoom(web, prefs)
        applySafeBrowsing(s, prefs)
        applyCosmeticRuntime(context, web, prefs)
        applyPerfRuntime(context, web, prefs)
        applyGpcRuntime(web, prefs)
        applyWebRtcRuntime(web, prefs)

        web.addJavascriptInterface(bridge, "OrbitCosmetic")
        // Sayfa içi çeviri köprüsü; kullanıcı çeviriyi başlatmadıkça hiçbir isteği kabul etmez.
        PageTranslator.attach(web)
        // blob:/data: indirmeleri; anahtarsız istek kabul etmez.
        com.orbit.browser.download.LocalDownloads.attach(web)
        // Arka planda süreci canlı tutan bildirim yalnızca gerçekten ses
        // çalınırken çıksın diye sayfanın oynatma durumu izlenir.
        MediaPlaybackTracker.attach(web)

        val cookies = incognitoCookies ?: CookieManager.getInstance()
        web.cookies = cookies
        cookies.apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, !prefs.blockThirdPartyCookies)
        }

        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)
        return web
    }

    /**
     * WebView'in taban rengi: sayfa kendi arka planını boyamadığı her yerde
     * (gövdede `background` tanımlı değilse, resim yüklenene kadar, sayfa
     * sonundaki boşlukta) görünen renk.
     *
     * Eskiden koyu temada koşulsuz lacivert veriliyordu; sayfayı karartan
     * bir şey olmadığı için siteler kendi **siyah metnini** o lacivertin
     * üzerine çiziyor ve yazı okunmaz oluyordu (LinkedIn, forumlar…).
     * Bu yüzden koyu taban yalnızca iki durumda kullanılır:
     *
     * - [blank]: başlangıç ekranının taşıyıcısı olan `about:blank` — burada
     *   sayfa içeriği yok, beyaz flaşı önlemek gerekir;
     * - "Web sayfalarını koyu yap" açıkken — o zaman metin de karartılır.
     *
     * Diğer her durumda taban, tarayıcıların ortak davranışı olan beyazdır.
     */
    fun applyBaseBackground(web: WebView, prefs: Prefs, blank: Boolean) {
        val context = web.context
        val night = (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val color = when {
            blank -> androidx.core.content.ContextCompat.getColor(
                context,
                if (night) R.color.m3_surface_dark else R.color.m3_surface_light
            )
            prefs.forceDarkWeb -> androidx.core.content.ContextCompat.getColor(
                context, R.color.m3_surface_dark
            )
            else -> android.graphics.Color.WHITE
        }
        web.setBackgroundColor(color)
    }

    fun applyTheme(web: WebView, prefs: Prefs) {
        val forceDark = prefs.forceDarkWeb
        if (Features.algorithmicDarkening) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(web.settings, forceDark)
        } else if (Features.forceDark) {
            @Suppress("DEPRECATION")
            WebSettingsCompat.setForceDark(
                web.settings,
                if (forceDark) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF
            )
        }
    }

    /**
     * Menüdeki "Yakınlaştır": site başına kayıtlı sayfa yakınlaştırmasını
     * yeni belgelere belge başında uygular. Pinch'ten farklı olarak sayfa
     * CSS `zoom` ile yeniden dizilir; yana taşmaz (Chrome/Brave gibi).
     *
     * Betik site haritasını içinde taşır ve yalnızca harita değişince
     * yeniden kaydedilir; hiçbir site ayarlı değilse betik yoktur.
     */
    fun applyPageZoom(web: WebView, prefs: Prefs) {
        if (!Features.documentStartScript) return
        val map = prefs.pageZoom
        val existing = web.getTag(R.id.orbit_page_zoom_script) as? PerfScript
        val script = if (map.isEmpty()) "" else buildPageZoomScript(map)
        if (existing?.source == script) return
        try {
            existing?.handler?.remove()
        } catch (_: Throwable) {
        }
        web.setTag(R.id.orbit_page_zoom_script, null)
        if (script.isEmpty()) return
        try {
            val handler = WebViewCompat.addDocumentStartJavaScript(web, script, setOf("*"))
            web.setTag(R.id.orbit_page_zoom_script, PerfScript(script, handler))
        } catch (t: Throwable) {
            Log.w(TAG, "Sayfa yakınlaştırma betiği eklenemedi: ${t.message}")
        }
    }

    /** Açık belgenin yakınlaştırmasını yenilemeden değiştirir. */
    fun setPageZoomLive(web: WebView, percent: Int) {
        web.evaluateJavascript("$PAGE_ZOOM_FN($percent);", null)
    }

    private fun buildPageZoomScript(map: Map<String, Int>): String {
        val sb = StringBuilder("(function(){if(window.top!==window)return;var Z={")
        map.entries.joinTo(sb, ",") { (h, p) -> "\"${h.replace("\"", "")}\":$p" }
        sb.append("};var p=Z[location.hostname];if(p)").append(PAGE_ZOOM_FN).append("(p);})();")
        return sb.toString()
    }

    /**
     * Sayfa yakınlaştırmasını kuran işlev. `<html>`'in satır içi stiline
     * değil ayrı bir `<style>`'a yazılır: siteler `documentElement.style`'ı
     * ezebiliyor. Yalnızca üst belgeye uygulanır; iframe'ler zaten onunla
     * birlikte ölçeklenir, ayrıca yakınlaştırılırsa katlanırdı.
     */
    private const val PAGE_ZOOM_FN =
        "(function(p){var d=document,r=d.documentElement;if(!r)return;" +
            "var s=d.getElementById('__orbit_zoom');" +
            "if(p===100){if(s)s.remove();return;}" +
            "if(!s){s=d.createElement('style');s.id='__orbit_zoom';(d.head||r).appendChild(s);}" +
            "s.textContent='html{zoom:'+p+'% !important}';})"

    /**
     * Safe Browsing her gezinmeye bir denetim turu ekler; zayıf cihazlarda
     * bu, adres girildikten sonraki ilk baytın gecikmesinde hissedilir.
     * Varsayılan açık kalır, isteyen Ayarlar > Gizlilik'ten kapatabilir.
     */
    private fun applySafeBrowsing(s: WebSettings, prefs: Prefs) {
        if (Features.safeBrowsing) {
            WebSettingsCompat.setSafeBrowsingEnabled(s, prefs.safeBrowsing)
        }
    }

    /**
     * Kozmetik çalışma zamanını sayfa betiklerinden *önce* çalıştırır.
     *
     * Betik 16 KB ve `"*"` kalıbıyla kayıtlı olduğu için **her belgede, her
     * iframe dahil** ayrıştırılıp çalıştırılıyordu — kozmetik filtreleme
     * kapalıyken bile. Kapalıyken hiçbir işe yaramayan bu maliyet artık
     * ödenmiyor; ayar değişince [applyCosmeticRuntime] yeniden çağrılarak
     * betik canlı görünüme eklenir ya da kaldırılır.
     */
    fun applyCosmeticRuntime(context: Context, web: WebView, prefs: Prefs) {
        if (!Features.documentStartScript) return
        val wanted = prefs.adBlockEnabled && prefs.cosmeticFiltering
        val existing = web.getTag(R.id.orbit_cosmetic_script) as? ScriptHandler

        if (!wanted) {
            if (existing != null) {
                try {
                    existing.remove()
                } catch (t: Throwable) {
                    Log.w(TAG, "Belge başı betiği kaldırılamadı: ${t.message}")
                }
                web.setTag(R.id.orbit_cosmetic_script, null)
            }
            return
        }
        if (existing != null) return

        val script = loadScript(context) ?: return
        try {
            val handler = WebViewCompat.addDocumentStartJavaScript(web, script, setOf("*"))
            web.setTag(R.id.orbit_cosmetic_script, handler)
        } catch (t: Throwable) {
            Log.w(TAG, "Belge başı betiği eklenemedi: ${t.message}")
        }
    }

    /** Do Not Track açıkken her gezinmeye eklenen başlıklar. */
    fun privacyHeaders(prefs: Prefs): Map<String, String> =
        if (prefs.doNotTrack) mapOf("DNT" to "1", "Sec-GPC" to "1") else emptyMap()

    /** `navigator.globalPrivacyControl` (GPC) ve `navigator.doNotTrack`; her belgede, betiklerden önce. */
    const val GPC_SCRIPT =
        "(function(){var d=function(n,v){try{Object.defineProperty(Navigator.prototype,n," +
            "{get:function(){return v},configurable:true})}catch(e){}};" +
            "d('globalPrivacyControl',true);d('doNotTrack','1')})();"

    /**
     * WebRTC'yi sayfadan gizler: bağlantı nesneleri tanımsız olur, siteler
     * WebRTC yokmuş gibi davranır (görüntülü görüşme siteleri çalışmaz).
     * Kamera/mikrofon (getUserMedia) site izinleriyle ayrı yönetilir.
     */
    const val WEBRTC_BLOCK_SCRIPT =
        "(function(){['RTCPeerConnection','webkitRTCPeerConnection','RTCDataChannel'," +
            "'RTCSessionDescription','RTCIceCandidate','RTCRtpSender','RTCRtpReceiver'," +
            "'RTCRtpTransceiver','RTCDtlsTransport','RTCIceTransport','RTCSctpTransport'," +
            "'RTCCertificate','RTCEncodedAudioFrame','RTCEncodedVideoFrame']" +
            ".forEach(function(n){try{Object.defineProperty(window,n,{value:undefined," +
            "writable:false,configurable:false})}catch(e){try{delete window[n]}catch(e2){}}})})();"

    /**
     * Gizlilik ayarlarını *açık* bir görünüme uygular (Ayarlar'dan dönüşte).
     * JavaScript ve üçüncü taraf çerez ayarı yalnızca WebView kurulurken
     * okunuyordu; açık sekmeler eski değerle kalıyordu.
     *
     * @return JavaScript ya da WebRTC ayarı değişti; sayfa yenilenmeli
     *   (ikisi de yalnızca sonraki belge yüklemesinde etkili olur).
     */
    fun applyPrivacyRuntime(web: WebView, prefs: Prefs): Boolean {
        val s = web.settings
        val jsChanged = s.javaScriptEnabled != prefs.javaScriptEnabled
        if (jsChanged) s.javaScriptEnabled = prefs.javaScriptEnabled

        val cookies = (web as? OrbitWebView)?.cookies ?: CookieManager.getInstance()
        val accept3p = !prefs.blockThirdPartyCookies
        if (cookies.acceptThirdPartyCookies(web) != accept3p) {
            cookies.setAcceptThirdPartyCookies(web, accept3p)
        }

        applyGpcRuntime(web, prefs)
        val rtcChanged = applyWebRtcRuntime(web, prefs)
        return jsChanged || rtcChanged
    }

    /** WebRTC engeli açıksa betiği belge başına ekler, kapalıysa kaldırır; değiştiyse true. */
    fun applyWebRtcRuntime(web: WebView, prefs: Prefs): Boolean {
        if (!Features.documentStartScript) return false
        val existing = web.getTag(R.id.orbit_webrtc_script) as? ScriptHandler
        if (!prefs.blockWebRtc) {
            if (existing == null) return false
            try {
                existing.remove()
            } catch (t: Throwable) {
                Log.w(TAG, "WebRTC betiği kaldırılamadı: ${t.message}")
            }
            web.setTag(R.id.orbit_webrtc_script, null)
            return true
        }
        if (existing != null) return false
        return try {
            val handler = WebViewCompat.addDocumentStartJavaScript(web, WEBRTC_BLOCK_SCRIPT, setOf("*"))
            web.setTag(R.id.orbit_webrtc_script, handler)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "WebRTC betiği eklenemedi: ${t.message}")
            false
        }
    }

    /** Do Not Track açıksa GPC betiğini belge başına ekler, kapalıysa kaldırır. */
    fun applyGpcRuntime(web: WebView, prefs: Prefs) {
        if (!Features.documentStartScript) return
        val existing = web.getTag(R.id.orbit_gpc_script) as? ScriptHandler
        if (!prefs.doNotTrack) {
            if (existing != null) {
                try {
                    existing.remove()
                } catch (t: Throwable) {
                    Log.w(TAG, "GPC betiği kaldırılamadı: ${t.message}")
                }
                web.setTag(R.id.orbit_gpc_script, null)
            }
            return
        }
        if (existing != null) return
        try {
            val handler = WebViewCompat.addDocumentStartJavaScript(web, GPC_SCRIPT, setOf("*"))
            web.setTag(R.id.orbit_gpc_script, handler)
        } catch (t: Throwable) {
            Log.w(TAG, "GPC betiği eklenemedi: ${t.message}")
        }
    }

    /**
     * Son çare açık mı: uygulama arka planda ve sistem süreci öldürmek üzere
     * (`TRIM_MEMORY_COMPLETE`). Herhangi bir etkinliğimiz yeniden görünür
     * olunca kapanır. Süreç düzeyindedir; yeni WebView'ler de buna uyar.
     */
    @Volatile
    var rendererLastResort: Boolean = false

    /**
     * Oluşturucu önceliği (API 26+).
     *
     * Varsayılan Via ve 2.7 gibidir: `(IMPORTANT, false)`, yani oluşturucu
     * ana sürece hep bağlı kalır, sayfa Ayarlar'dan ya da arka plandan
     * dönünce olduğu gibi durur. 91a324a'da bağ baştan `waived` yapılmıştı;
     * "görünmez" WebView'in görünürlüğü olduğu için Ayarlar açılınca bile
     * bırakılıyor, 1 GB cihazda oluşturucu o an öldürülüp sayfa dönüşte
     * yeniden yükleniyordu.
     *
     * Bağ yalnızca son çare olarak bırakılır ([rendererLastResort]):
     * uygulama arka planda ve sistem bir sonraki adımda süreci öldürecekken.
     * O zaman sistem ana süreçten önce oluşturucuyu öldürür; sekmeler,
     * oturum ve geçmiş kaybolmaz, sayfa öne gelince yeniden yüklenir.
     * (API 34+ `TRIM_MEMORY_COMPLETE` gönderilmiyor; orada hep Via davranışı.)
     *
     * Ses çalarken ([keepWhenHidden]) son çarede de bağ korunur; radyo
     * susmasın. Optimizasyon paketi kapalıysa hiç bırakılmaz.
     */
    fun applyRendererPriority(
        web: WebView,
        prefs: Prefs,
        keepWhenHidden: Boolean = MediaPlaybackTracker.isAudioPlaying(web.context) ||
            com.orbit.browser.media.MediaKeepAliveService.userPaused
    ) {
        if (Build.VERSION.SDK_INT < 26) return
        val waived = prefs.optimizations && rendererLastResort &&
            !keepWhenHidden && !AppVisibility.isVisible
        try {
            web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, waived)
        } catch (_: Throwable) {
        }
    }

    /**
     * Оптимизация производительности, применяемая к новым документам через
     * document-start-скрипт: базовый пакет (lazy-картинки + async-декод) и
     * турбо-пакет (content-visibility, отключение анимаций, GPU-облегчение).
     * Турбо-части пропускаются на хостах из исключений.
     */
    fun applyPerfRuntime(context: Context, web: WebView, prefs: Prefs) {
        applyRendererPriority(web, prefs)
        if (!Features.documentStartScript) return
        val wanted = prefs.optimizations || prefs.gpuEase ||
            (prefs.turboPack && (prefs.turboContentVis || prefs.turboNoAnim || prefs.turboLibCache)) ||
            prefs.siteOverrides.isNotEmpty()
        val existing = web.getTag(R.id.orbit_perf_script) as? PerfScript

        if (!wanted) {
            if (existing != null) {
                try {
                    existing.handler.remove()
                } catch (t: Throwable) {
                    Log.w(TAG, "Бетік оптимизации не удалось снять: ${t.message}")
                }
                web.setTag(R.id.orbit_perf_script, null)
            }
            return
        }

        // Ayarlardan her dönüşte (onResume) çağrılır. Betik metni aynı
        // kaldıysa oluşturucuya gidip betiği söküp yeniden kaydetmek boşa
        // IPC demek; yalnızca içerik değiştiğinde yenilenir.
        val script = buildPerfScript(prefs)
        if (existing != null && existing.source == script) return
        try {
            existing?.handler?.remove()
        } catch (_: Throwable) {
        }
        web.setTag(R.id.orbit_perf_script, null)

        if (script.isEmpty()) return
        try {
            val handler = WebViewCompat.addDocumentStartJavaScript(web, script, setOf("*"))
            web.setTag(R.id.orbit_perf_script, PerfScript(script, handler))
        } catch (t: Throwable) {
            Log.w(TAG, "Бетік оптимизации не удалось добавить: ${t.message}")
        }
        if (BuildConfig.DEBUG) {
            Log.i(
                TAG,
                "perf: глобально{base=${prefs.optimizations},cv=${prefs.turboPack && prefs.turboContentVis}," +
                    "anim=${prefs.turboPack && prefs.turboNoAnim},gpu=${prefs.gpuEase}," +
                    "lib=${prefs.turboPack && prefs.turboLibCache}} профили=${prefs.siteOverrides}"
            )
        }
    }

    /**
     * Belge başı betiği desteklenmeyen WebView'ler (ör. 95 ve öncesi) için:
     * aynı betik `onPageStarted`'ta çalıştırılır. Erken ayrıştırılan
     * görsellere yetişmez ama sonradan eklenenleri yakalar.
     */
    fun perfScriptFallback(prefs: Prefs): String? {
        if (Features.documentStartScript) return null
        val wanted = prefs.optimizations || prefs.gpuEase ||
            (prefs.turboPack && (prefs.turboContentVis || prefs.turboNoAnim)) ||
            prefs.siteOverrides.isNotEmpty()
        return if (wanted) buildPerfScript(prefs) else null
    }

    private fun buildPerfScript(prefs: Prefs): String {
        val sb = StringBuilder()
        sb.append("(function(){")
        sb.append("var G={base:").append(prefs.optimizations)
            .append(",cv:").append(prefs.turboPack && prefs.turboContentVis)
            .append(",anim:").append(prefs.turboPack && prefs.turboNoAnim)
            .append(",gpu:").append(prefs.gpuEase)
            .append(",lib:").append(prefs.turboPack && prefs.turboLibCache).append("};")
        sb.append("var O=[")
        prefs.siteOverrides.forEach { (h, f) ->
            sb.append("{h:\"").append(h).append("\",f:{")
            sb.append(f.map { (k, b) -> "\"$k\":" + b }.joinToString(","))
            sb.append("}},")
        }
        sb.append("];")
        sb.append("var hn=location.hostname;var ov=null;")
        sb.append("for(var i=0;i<O.length;i++){if(O[i].h===hn){ov=O[i].f;break;}}")
        sb.append("function get(k){return ov&&(k in ov)?ov[k]:G[k];}")
        // Belge başında <html> henüz yok: stil, kök öğe oluşunca eklenir.
        sb.append("function addStyle(css){var s=document.createElement('style');s.textContent=css;")
        sb.append("function put(){var r=document.head||document.documentElement;if(!r)return false;r.appendChild(s);return true;}")
        sb.append("if(!put()){var o=new MutationObserver(function(){if(put())o.disconnect();});o.observe(document,{childList:true});}}")
        // Her parça ayrı: biri hata verirse diğerleri yine çalışır.
        sb.append("function run(f){try{f();}catch(e){}}")
        sb.append("if(get('base')){")
        sb.append("run(function(){").append(LAZY_SCRIPT).append("});")
        sb.append("run(function(){").append(VIEWPORT_SCRIPT).append("});")
        sb.append("}")
        sb.append("if(get('cv')){")
        sb.append("run(function(){").append(CONTENT_VIS_SCRIPT).append("});")
        sb.append("}")
        sb.append("if(get('anim')){")
        sb.append("run(function(){").append(NO_ANIM_SCRIPT).append("});")
        sb.append("}")
        sb.append("if(get('gpu')){")
        sb.append("run(function(){").append(GPU_SCRIPT).append("});")
        sb.append("}")
        sb.append("})();")
        return sb.toString()
    }

    fun loadScript(context: Context): String? {
        cosmeticScript?.let { return it }
        return try {
            context.assets.open(SCRIPT_ASSET).bufferedReader().use { it.readText() }
                .also { cosmeticScript = it }
        } catch (t: Throwable) {
            Log.e(TAG, "Kozmetik betik okunamadı", t)
            null
        }
    }

    /** Yeniden yükleme yapmadan masaüstü/mobil kimliğini uygular. */
    fun applyDesktopMode(web: WebView, desktop: Boolean) {
        val s = web.settings
        s.userAgentString = if (desktop) DESKTOP_UA else null
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
    }

    fun setDesktopMode(web: WebView, desktop: Boolean) {
        applyDesktopMode(web, desktop)
        web.reload()
    }

    /**
     * Sekme arka plana alınırken çağrılır; render belleğini serbest bırakır.
     *
     * Eskiden burada `about:blank` yükleniyordu. Bu, hemen ardından
     * yok edilecek bir görünümde tam bir gezinme başlatmak demek — sekme
     * değiştirmede boşa giden onlarca milisaniye. `destroy()` zaten sesi
     * durdurup oluşturucuyu kapatıyor.
     */
    /**
     * Oluşturucusu ölmüş görünümü bırakır. Belgeye göre böyle bir WebView'de
     * hiyerarşiden çıkarma ve `destroy` dışında hiçbir şey çağrılmamalı.
     */
    fun destroyDead(web: WebView) {
        PageTranslator.of(web)?.onNewDocument()
        com.orbit.browser.download.LocalDownloads.detach(web)
        MediaPlaybackTracker.detach(web)
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
    }

    fun destroy(web: WebView) {
        web.stopLoading()
        web.onPause()
        web.removeJavascriptInterface("OrbitCosmetic")
        PageTranslator.detach(web)
        com.orbit.browser.download.LocalDownloads.detach(web)
        MediaPlaybackTracker.detach(web)
        // İstemciler Tab ve MainActivity'ye referans taşır; yok edilen WebView'e
        // bağlı kalan her geri çağrı o nesneleri bir sonraki GC'ye kadar tutar.
        web.webViewClient = WebViewClient()
        web.webChromeClient = null
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
    }

    private const val SCRIPT_ASSET = "orbit_cosmetic.js"
    private const val TAG = "WebViewFactory"

    /** Базовый пакет: lazy-загрузка картинок + async-декод (и на новые узлы). */
    private const val LAZY_SCRIPT = """
        (function () {
          function mark(img) {
            if (!img.getAttribute('loading')) { img.loading = 'lazy'; }
            img.decoding = 'async';
          }
          function scan(root) {
            // Eklenen düğüm çoğu zaman <img>'nin kendisi; getElementsByTagName
            // yalnızca alt öğelere baktığı için eskiden atlanıyordu.
            if (root.tagName === 'IMG') { mark(root); return; }
            var imgs = (root.getElementsByTagName ? root.getElementsByTagName('img') : []);
            for (var i = 0; i < imgs.length; i++) { mark(imgs[i]); }
          }
          scan(document);
          new MutationObserver(function (ms) {
            for (var m = 0; m < ms.length; m++) {
              for (var n = 0; n < ms[m].addedNodes.length; n++) {
                if (ms[m].addedNodes[n].nodeType === 1) { scan(ms[m].addedNodes[n]); }
              }
            }
          // Belge başında `documentElement` henüz yok (null); belgenin
          // kendisi her zaman var. Eskiden `observe(null)` hata veriyor,
          // gözlemci hiç kurulmuyordu.
          }).observe(document, { childList: true, subtree: true });
        })();
    """

    /** Турбо: рендерить только видимую область (content-visibility). */
    private const val CONTENT_VIS_SCRIPT = """
        (function () {
          if (CSS.supports('content-visibility', 'auto')) {
            addStyle('main,article,section,[class*="feed"],[class*="timeline"]{content-visibility:auto;contain-intrinsic-size:auto 800px;}');
          }
        })();
    """

    /**
     * Temel paket: viewport bekçisi. Sayfanın kendi viewport etiketi
     * sonradan (SPA geçişinde) silinirse aynı içerikle geri koyar.
     *
     * Eskiden belge başında "etiket yok" sanıp `width=device-width`
     * ekliyordu: o an sayfanın kendi etiketi daha okunmamıştı. Üstelik
     * `document.head` henüz null olduğu için betik orada çöküyor, aynı
     * paketteki diğer parçaları da durduruyordu. Hiç viewport'u olmayan
     * masaüstü sitelerine artık dokunulmaz.
     */
    private const val VIEWPORT_SCRIPT = """
        (function () {
          document.addEventListener('DOMContentLoaded', function () {
            var m = document.querySelector('meta[name=viewport]');
            if (!m || !document.head) return;
            var content = m.getAttribute('content');
            new MutationObserver(function () {
              var cur = document.querySelector('meta[name=viewport]');
              if (cur) { content = cur.getAttribute('content'); return; }
              var n = document.createElement('meta');
              n.setAttribute('name', 'viewport');
              n.setAttribute('content', content);
              document.head.appendChild(n);
            }).observe(document.head, { childList: true });
          });
        })();
    """

    /** Турбо: отключить CSS-анимации и переходы. */
    private const val NO_ANIM_SCRIPT = """
        (function () {
          addStyle('*,*::before,*::after{animation-duration:0.01ms!important;animation-iteration-count:1!important;transition-duration:0.01ms!important;}');
        })();
    """

    /** Турбо: GPU-облегчение — тени/blur/fixed-фоны выключены (дешевле скролл). */
    private const val GPU_SCRIPT = """
        (function () {
          addStyle('*,*::before,*::after{box-shadow:none!important;filter:none!important;backdrop-filter:none!important;}*{background-attachment:scroll!important;}');
        })();
    """
}
