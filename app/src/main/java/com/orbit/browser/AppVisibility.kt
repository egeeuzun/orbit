package com.orbit.browser

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Uygulamanın (sürecin) herhangi bir etkinliği görünür mü?
 *
 * MainActivity'nin kendi `onStop`'u bunu söyleyemez: Ayarlar, İndirilenler
 * gibi kendi etkinliklerimiz açılınca da MainActivity durur, ama uygulama
 * hâlâ ön plandadır. Oluşturucu bağı ancak uygulama *gerçekten* arka plana
 * geçince bırakılsın diye sayaç süreç düzeyinde tutulur (bkz.
 * [com.orbit.browser.browser.WebViewFactory.applyRendererPriority]).
 *
 * Yeni etkinliğin `onStart`'ı eskisinin `onStop`'undan önce geldiği için
 * kendi etkinliklerimiz arasında geçişte sayaç sıfıra düşmez.
 * Yalnızca ana iş parçacığından kullanılır.
 */
object AppVisibility : Application.ActivityLifecycleCallbacks {

    fun interface Listener {
        fun onAppVisibilityChanged(visible: Boolean)
    }

    private var started = 0
    private val listeners = ArrayList<Listener>()

    /** En az bir etkinliğimiz başlatılmış (görünür) durumda. */
    val isVisible: Boolean
        get() = started > 0

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(this)
    }

    fun addListener(l: Listener) {
        if (l !in listeners) listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    override fun onActivityStarted(activity: Activity) {
        if (started++ == 0) {
            // Son çare yalnızca uygulama arka plandayken geçerli. Burada
            // kapatılır ki hangi etkinlikle öne dönülürse dönülsün (Main
            // yok edilmiş olsa bile) yeni WebView'ler bağlı doğsun.
            com.orbit.browser.browser.WebViewFactory.rendererLastResort = false
            notify(true)
        }
    }

    override fun onActivityStopped(activity: Activity) {
        if (started == 0) return
        if (--started == 0) notify(false)
    }

    private fun notify(visible: Boolean) {
        for (l in ArrayList(listeners)) l.onAppVisibilityChanged(visible)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}
