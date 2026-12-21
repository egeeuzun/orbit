package com.orbit.browser.browser

import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import com.orbit.browser.util.UrlUtils

/**
 * Başlık/ikon/ilerleme, tam ekran video, dosya seçici ve yeni pencere
 * (hedefi `_blank` olan bağlantılar) yönetimi.
 */
class OrbitChromeClient(
    private val tab: Tab,
    private val host: Host
) : WebChromeClient() {

    interface Host {
        fun onProgress(tab: Tab, progress: Int)
        fun onTitle(tab: Tab, title: String)
        fun onIcon(tab: Tab, icon: Bitmap?)
        fun onNewWindow(url: String?): Boolean
        fun onCreateNewTab(): Tab?

        /** Açılır pencere WebView'i açana bağlandıktan sonra çağrılır; sekme artık seçilebilir. */
        fun onNewTabReady(tab: Tab)

        /** Sayfa betiği kendi açtığı pencereyi `window.close()` ile kapattı. */
        fun onCloseTab(tab: Tab)
        fun onShowCustomView(view: View, callback: CustomViewCallback)
        fun onHideCustomView()
        fun onFileChooser(callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean

        /** Kamera / mikrofon / korumalı içerik isteği; varsayılan: reddet. */
        fun onSitePermissionRequest(tab: Tab, request: PermissionRequest) = request.deny()
        fun onSitePermissionRequestCanceled(request: PermissionRequest) {}

        /** Konum isteği; varsayılan: reddet. */
        fun onGeolocationRequest(tab: Tab, origin: String, callback: GeolocationPermissions.Callback) =
            callback.invoke(origin, false, false)
        fun onGeolocationHidePrompt() {}

        /** Sayfaya uzun basıldı; true dönerse sistemin metin seçimi başlamaz. */
        fun onPageLongPress(tab: Tab, web: OrbitWebView): Boolean = false
    }

    /** Varsayılan uygulama her `console.log`'u logcat'e basıyor; sessizce yutulur. */
    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true

    override fun onProgressChanged(view: WebView, newProgress: Int) {
        tab.progress = newProgress
        host.onProgress(tab, newProgress)
    }

    override fun onReceivedTitle(view: WebView, title: String?) {
        tab.title = title.orEmpty()
        host.onTitle(tab, tab.title)
    }

    override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
        host.onIcon(tab, icon)
    }

    /**
     * Yeni sekmede açılan bağlantılar hemen yeni sekmeye geçirilir.
     * Adres veya mesaj hedefine göre yeni sekme oluşturulup görünüm anında eşitlenir.
     */
    override fun onCreateWindow(
        view: WebView,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?
    ): Boolean {
        val result = view.hitTestResult
        val url = result.extra
        when (result.type) {
            // Yalnızca gerçek bağlantı adresi doğrudan açılır. Betikle açılan
            // pencerelerde (`href="#"`, `javascript:`) hedef bağlantının
            // kendisi değildir; onu aşağıdaki transport getirir.
            WebView.HitTestResult.SRC_ANCHOR_TYPE ->
                if (UrlUtils.isHttp(url) && !sameDocument(url, view.url)) return host.onNewWindow(url)
            // Bağlantı içindeki görselde `extra` görselin adresidir; eskiden
            // bağlantı yerine görsel açılıyordu. Bağlantı ayrıca istenir.
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> if (isUserGesture) {
                LinkTarget.request(view) { target ->
                    if (UrlUtils.isHttp(target.url)) host.onNewWindow(target.url)
                }
                return false
            }
        }
        if (resultMsg != null) {
            val newTab = host.onCreateNewTab() ?: return false
            val web = newTab.webView ?: return false
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            transport.webView = web
            resultMsg.sendToTarget()
            host.onNewTabReady(newTab)
            return true
        }
        return false
    }

    private fun sameDocument(a: String?, b: String?): Boolean =
        a != null && b != null && a.substringBefore('#') == b.substringBefore('#')

    override fun onCloseWindow(window: WebView) {
        host.onCloseTab(tab)
    }

    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
        host.onShowCustomView(view, callback)
    }

    override fun onHideCustomView() {
        host.onHideCustomView()
    }

    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams
    ): Boolean = host.onFileChooser(filePathCallback, fileChooserParams)

    /** Konum izni: site kararına göre ya da kullanıcıya sorularak (bkz. PermissionPrompter). */
    override fun onGeolocationPermissionsShowPrompt(
        origin: String?,
        callback: GeolocationPermissions.Callback?
    ) {
        if (origin == null || callback == null) return
        host.onGeolocationRequest(tab, origin, callback)
    }

    override fun onGeolocationPermissionsHidePrompt() {
        host.onGeolocationHidePrompt()
    }

    /** Kamera / mikrofon / korumalı içerik: site kararına göre ya da sorularak. */
    override fun onPermissionRequest(request: PermissionRequest?) {
        if (request == null) return
        host.onSitePermissionRequest(tab, request)
    }

    override fun onPermissionRequestCanceled(request: PermissionRequest?) {
        if (request != null) host.onSitePermissionRequestCanceled(request)
    }
}
