package com.orbit.browser.browser

import android.os.Bundle
import android.webkit.WebView
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bir sekme. Düşük bellekli cihazlarda aynı anda yalnızca birkaç [webView]
 * canlı tutulur; geri kalanı [savedState] içinde saklanır ve gerektiğinde
 * yeniden canlandırılır.
 */
class Tab(val id: Long, val incognito: Boolean) {

    var webView: OrbitWebView? = null
    var savedState: Bundle? = null

    /** Bu sekmenin WebView'ine bağlı kozmetik köprüsü; WebView ile birlikte doğar ve ölür. */
    var bridge: CosmeticBridge? = null

    /**
     * Bu sekmeyi `window.open` ile açan sekme. Bu sekme önündeyken açan
     * uyutulmaz; yoksa `window.opener` kopar (OAuth açılır pencereleri
     * sonucu ona `postMessage` ile döndürür).
     */
    var opener: Tab? = null

    /**
     * Bu sekmenin açıldığı sekme (bağlantı menüsü, `target=_blank`,
     * `window.open`). Geçmişin başında "geri" bu sekmeyi kapatıp ona döner.
     * [opener]'dan farklı olarak canlı tutmaz.
     */
    var parent: Tab? = null

    /** Başka bir uygulamadan gelen bağlantı: "geri" sonunda o uygulamaya döner. */
    var fromExternal: Boolean = false

    /** Sekme başlangıç ekranında doğdu: geçmişin başında "geri" oraya döner. */
    var startedAtHome: Boolean = false

    /** Henüz WebView oluşturulmadan yüklenmesi istenen adres. */
    var pendingUrl: String? = null

    /**
     * Canlı WebView'in son iyi durum paketi (geri/ileri geçmişi + kaydırma):
     * yalnızca sayfa yüklenince, uygulama arka plana geçerken ve sekmeden
     * çıkılırken alınır ([TabManager.saveGoodState]). Oluşturucu ölürse
     * [savedState]'e taşınır ve sayfa kaldığı yerden açılır. Sekme uyutulunca
     * düşer — sekme başına bellekte tek paket kalır. Diske yazılmaz.
     */
    var lastGoodState: Bundle? = null

    /**
     * Oluşturucu ölmeden önceki kaydırma konumu ve o anki adres: durum
     * paketi konumu geri getiremezse yeniden yükleme bitince bununla
     * kaydırılır. 0 = geri getirilecek konum yok.
     */
    var restoreScrollY: Int = 0
    var restoreScrollUrl: String? = null

    /**
     * Oluşturucunun son ölümü ya da ölümden sonraki son otomatik yeniden
     * yükleme anı (`elapsedRealtime`). Bu ana yakın ikinci ölüm döngü
     * sayılır: otomatik yükleme ve derin konum geri getirme yapılmaz.
     */
    var rendererGoneAt: Long = 0L

    /**
     * Oluşturucunun son ölümü gerçek bir çöküştü (`RenderProcessGoneDetail
     * .didCrash()`); false ise sistem (çoğunlukla bellek için) öldürdü.
     * Kullanıcıya gösterilen metni seçer.
     */
    var rendererCrashed: Boolean = false

    /** Oluşturucusu uygulama arka plandayken öldü; öne gelince yüklenecek. */
    var reloadOnForeground: Boolean = false

    /** Arka plan iş parçacığından okunur (istek filtreleme). */
    @Volatile
    var pageUrl: String = ""

    @Volatile
    var allowlisted: Boolean = false

    var title: String = ""
    var progress: Int = 100
    var desktopMode: Boolean = false

    /** Başlangıç ekranı gösteriliyor; WebView boş bir belge tutar. */
    var isHome: Boolean = false

    /**
     * Adres başlangıç ekranından girildi: yüklenen adres indirme çıkarsa
     * sekme kapanmaz, başlangıç ekranına döner (Chrome'daki gibi).
     */
    var fromHome: Boolean = false

    /** Bu sayfanın ana bilgisayar bazında istek özeti ("Ağ istekleri" paneli). */
    val requests = RequestLog()

    private val blocked = AtomicInteger(0)

    var blockedOnPage: Int
        get() = blocked.get()
        set(value) = blocked.set(value)

    fun countBlocked(): Int = blocked.incrementAndGet()

    val isLive: Boolean get() = webView != null

    /**
     * Ana belgenin son sertifika hatası (sayfa açılmadı). Site bilgileri ve
     * adres çubuğundaki uyarı simgesi için; yeni gezinmede silinir. Kullanıcının
     * devam ettiği sayfalarda null'dır, onları [SslExceptions] bilir.
     */
    @Volatile
    var sslError: android.net.http.SslError? = null

    /** Ana belge açılamadı; hata ekranı bundan çizilir, WebView bırakılınca silinir. */
    @Volatile
    var loadError: LoadError? = null

    /** Ağ dönünce kendiliğinden bir kez yenilenen adres; döngü olmasın. */
    var autoRetriedUrl: String? = null

    /** Sekmede açık PDF; web sayfasının (ya da başlangıç ekranının) üstünde durur. */
    var pdf: com.orbit.browser.pdf.PdfPage? = null
        set(value) {
            if (field !== value) field?.discard()
            field = value
        }

    /** Kullanıcı başlangıç ekranını mı görüyor (üstünde PDF yok). */
    val showsHome: Boolean get() = isHome && pdf == null

    /** Kullanıcının gördüğü adres ve başlık; PDF açıksa onunki. */
    val shownUrl: String get() = pdf?.url ?: displayUrl()
    val shownTitle: String get() = pdf?.name ?: title

    /** Görüntülenecek adres: canlı WebView yoksa saklanan bilgi kullanılır. */
    fun displayUrl(): String = pendingUrl ?: pageUrl
}
