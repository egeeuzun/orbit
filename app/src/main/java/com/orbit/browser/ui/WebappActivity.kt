package com.orbit.browser.ui

import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.orbit.browser.R
import com.orbit.browser.adblock.AdblockService
import com.orbit.browser.browser.CosmeticBridge
import com.orbit.browser.browser.DownloadHelper
import com.orbit.browser.browser.OrbitChromeClient
import com.orbit.browser.browser.OrbitWebView
import com.orbit.browser.browser.OrbitWebViewClient
import com.orbit.browser.browser.SslExceptions
import com.orbit.browser.browser.Tab
import com.orbit.browser.browser.WebViewFactory
import com.orbit.browser.data.Prefs
import com.orbit.browser.download.DownloadTarget
import com.orbit.browser.download.LocalDownloads
import com.orbit.browser.util.UrlUtils

/**
 * «Sekme olarak uygulama» modu: masaüstü kısayolundan açılan, arayüzü olmayan
 * tam ekran WebView. Adres çubuğu, paneller ve durum çubuğu yok; sistem
 * çubukları yukarıdan kaydırmayla geçici görünür.
 */
class WebappActivity : ComponentActivity(), OrbitWebViewClient.Callbacks, OrbitChromeClient.Host {

    private val permissionPrompter = PermissionPrompter(this)

    private val filePicker = FilePicker(this)

    private lateinit var web: OrbitWebView
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var adblock: AdblockService
    private var adblockEnabled = false
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val target = intent.getStringExtra(EXTRA_URL)
            ?: intent.data?.toString()
        if (target.isNullOrBlank() || !UrlUtils.isHttp(target)) {
            finish()
            return
        }
        val prefs = Prefs(this)
        adblock = AdblockService.get(this)
        adblockEnabled = prefs.adBlockEnabled
        if (adblockEnabled) adblock.start()

        val bridge = CosmeticBridge(adblock) { prefs.adBlockEnabled && prefs.cosmeticFiltering }
        web = WebViewFactory.create(this, prefs, bridge, false)
        bridge.attach(web)

        fullscreenContainer = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(android.graphics.Color.BLACK)
        }
        val root = FrameLayout(this).apply {
            addView(web, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
            addView(fullscreenContainer, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
        }
        setContentView(root)

        val tab = Tab(-1L, false).apply { pageUrl = target }
        web.webViewClient = OrbitWebViewClient(this, tab, adblock, prefs, this)
        web.webChromeClient = OrbitChromeClient(tab, this)
        web.setDownloadListener { url, ua, disposition, mime, size ->
            try {
                if (LocalDownloads.handles(url)) {
                    val job = LocalDownloads.prepare(this, web, url, disposition, mime)
                    if (!DownloadTarget.canWrite(this)) job?.fail(R.string.download_storage_denied)
                    else if (job?.start() != null) {
                        Toast.makeText(this, R.string.download_started, Toast.LENGTH_SHORT).show()
                    }
                } else DownloadHelper.enqueue(
                    this, url, ua, disposition, mime, size,
                    cookies = web.cookies,
                    referer = web.url
                )
            } catch (_: Throwable) {
                // İndirme kuyruğu kullanılamıyorsa sayfa akışını bozma.
            }
        }
        WebViewFactory.applyTheme(web, prefs)
        web.loadUrl(target, WebViewFactory.privacyHeaders(Prefs(this)))

        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) {
                    hideCustomView()
                } else if (web.canGoBack()) {
                    web.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val target = intent.getStringExtra(EXTRA_URL)
            ?: intent.data?.toString()
        if (!target.isNullOrBlank() && UrlUtils.isHttp(target) && ::web.isInitialized) {
            web.loadUrl(target, WebViewFactory.privacyHeaders(Prefs(this)))
        }
    }

    override fun onStart() {
        super.onStart()
        // WebView, son çare açıkken (uygulama arka plandayken) kurulduysa
        // bağı bırakılmış doğmuştur; öne gelince yeniden bağlanır. Bu
        // WebView TabManager'da olmadığı için Main'in dinleyicisi onu görmez.
        if (::web.isInitialized && !rendererGone) {
            WebViewFactory.applyRendererPriority(web, Prefs(this))
        }
    }

    override fun onResume() {
        super.onResume()
        if (rendererGone) return
        web.onResume()
        web.resumeTimers()
        if (WebViewFactory.applyPrivacyRuntime(web, Prefs(this))) web.reload()
        hideSystemBars()
    }

    override fun onPause() {
        // `pauseTimers` süreç geneli: ana tarayıcının sekmelerini de durdurur.
        // MainActivity ön plana dönünce `resumeTimers` ile geri alır.
        if (::web.isInitialized && !rendererGone) {
            web.onPause()
            web.pauseTimers()
        }
        super.onPause()
    }

    override fun onDestroy() {
        sslSheet?.dismiss()
        // Ortak yol: ses gözcüsü kaydı ve JS köprüsü de görünümle birlikte bırakılır.
        if (::web.isInitialized) {
            if (rendererGone) WebViewFactory.destroyDead(web) else WebViewFactory.destroy(web)
        }
        // Tam ekrandayken kapanırsa sayfanın geri çağrısı da tamamlanır.
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        customView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
    }

    private fun hideSystemBars() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        // Прячем только статусбар: со скрытой навигационной полосой SystemUI
        // «съедал» первый свайп с края, из-за чего жест «назад» не работал
        // с первого раза. Видимая навигация отдаёт жест сразу.
        controller.hide(WindowInsetsCompat.Type.statusBars())
    }

    private fun hideCustomView() {
        val view = customView ?: return
        fullscreenContainer.removeView(view)
        fullscreenContainer.visibility = View.GONE
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
    }

    // -------------------------------------------------- OrbitWebViewClient.Callbacks

    override fun onPageUrlChanged(tab: Tab, url: String) = Unit
    override fun onPageStarted(tab: Tab) = Unit
    override fun onPageFinished(tab: Tab) = Unit
    override fun onBlockedCountChanged(tab: Tab) = Unit

    override fun onExternalIntent(tab: Tab, uri: Uri): Boolean {
        if (!uri.scheme.equals("intent", ignoreCase = true)) {
            ExternalLinks.open(this, uri)
            return true
        }
        val parsed = ExternalLinks.parse(uri)
        // Orbit'e dönen istek döngü olurdu; yedek adrese düşer.
        val opened = parsed != null && parsed.intent.`package` != packageName &&
            ExternalLinks.start(this, parsed.intent)
        if (!opened) {
            val fallback = parsed?.fallback
            if (UrlUtils.isHttp(fallback)) web.loadUrl(fallback!!, WebViewFactory.privacyHeaders(Prefs(this)))
            else ExternalLinks.noApp(this)
        }
        return true
    }

    private var sslSheet: android.app.Dialog? = null

    /**
     * Ana tarayıcıdaki seçim; adres çubuğu olmadığı için panel vazgeçilerek
     * kapatılırsa boş pencere bırakılmaz.
     */
    override fun onMainFrameSslError(tab: Tab, url: String, error: android.net.http.SslError) {
        if (isFinishing) return
        sslSheet?.dismiss()
        val leave = {
            val page = web.committedUrl
            if (page == null) finish() else {
                tab.sslError = null
                tab.pageUrl = page
            }
        }
        sslSheet = SiteInfoSheet(
            context = this,
            host = UrlUtils.host(url),
            state = SiteInfoSheet.Security.CERT_ERROR,
            certificate = null,
            error = error,
            onShield = null,
            certActions = SiteInfoSheet.CertActions(onBack = leave, onProceed = {
                if (!rendererGone && SslExceptions.allow(tab.incognito, error)) {
                    tab.sslError = null
                    web.loadUrl(url, WebViewFactory.privacyHeaders(Prefs(this)))
                }
            })
        ).show().apply { setOnCancelListener { leave() } }
    }

    /** Oluşturucu öldü; görünüm yalnızca yok edilebilir. */
    private var rendererGone = false

    override fun onRendererGone(tab: Tab, view: WebView) {
        if (rendererGone) return
        rendererGone = true
        // Pencere baştan kurulur: onCreate aynı adresi yeni bir WebView'de açar.
        recreate()
    }

    // -------------------------------------------------------- OrbitChromeClient.Host

    override fun onProgress(tab: Tab, progress: Int) = Unit
    override fun onTitle(tab: Tab, title: String) = Unit
    override fun onIcon(tab: Tab, icon: android.graphics.Bitmap?) = Unit

    override fun onNewWindow(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        if (adblockEnabled && adblock.engine.blocks(url, web.url.orEmpty(), "popup")) {
            Toast.makeText(this, R.string.popup_blocked, Toast.LENGTH_SHORT).show()
            return true
        }
        if (UrlUtils.isHttp(url)) {
            web.loadUrl(url, WebViewFactory.privacyHeaders(Prefs(this)))
            return true
        }
        return false
    }

    override fun onCreateNewTab(): Tab? = null
    override fun onNewTabReady(tab: Tab) = Unit
    override fun onCloseTab(tab: Tab) = Unit

    override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            callback.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = callback
        fullscreenContainer.addView(view)
        fullscreenContainer.visibility = View.VISIBLE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()
    }

    override fun onHideCustomView() {
        hideCustomView()
    }

    override fun onFileChooser(
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams
    ): Boolean = filePicker.open(callback, params)

    // ------------------------------------------------------------ site izinleri

    override fun onSitePermissionRequest(tab: Tab, request: android.webkit.PermissionRequest) =
        permissionPrompter.onPermissionRequest(tab, request)

    override fun onSitePermissionRequestCanceled(request: android.webkit.PermissionRequest) =
        permissionPrompter.onPermissionRequestCanceled(request)

    override fun onGeolocationRequest(tab: Tab, origin: String, callback: android.webkit.GeolocationPermissions.Callback) =
        permissionPrompter.onGeolocation(tab, origin, callback)

    override fun onGeolocationHidePrompt() = permissionPrompter.onGeolocationHidePrompt()
}
