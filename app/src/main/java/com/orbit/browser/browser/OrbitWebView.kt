package com.orbit.browser.browser

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.WebView

/**
 * Otomatik araç çubuğu gizleme/gösterme için kaydırma olaylarını yakalayan
 * ve dokunulduğunda klavye odağını alan WebView.
 */
class OrbitWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : WebView(context, attrs, defStyleAttr) {

    var onScrollListener: ((dy: Int, scrollY: Int) -> Unit)? = null

    /**
     * Bu WebView'in profiline ait çerez yöneticisi ([WebViewFactory.create]
     * atar). İzole gizli sekmede gizli profilinki, değilse varsayılan.
     * İndirmeler çerezi buradan alır; böylece bir profilin oturumu öbürünün
     * indirmesine sızmaz.
     */
    var cookies: CookieManager? = null

    /** Tam ekran videoya girilmeden önceki gerçek kaydırma konumu. */
    var lastScrollY = 0
        private set

    /**
     * Görünümde gerçekten açık olan sayfa; hiç sayfa açılmadıysa null.
     * `url` boş sekmede açılamamış adresi de verebiliyor.
     */
    val committedUrl: String?
        get() = copyBackForwardList().currentItem?.url?.takeIf { it.isNotEmpty() && it != "about:blank" }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        lastScrollY = t
        onScrollListener?.invoke(t - oldt, t)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            if (!hasFocus()) {
                requestFocus()
            }
        }
        return super.onTouchEvent(event)
    }
}
