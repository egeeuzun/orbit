package com.orbit.browser.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.orbit.browser.adblock.FilterLists
import java.util.HashSet

/** Tüm ayarlar tek bir SharedPreferences dosyasında; ekstra bağımlılık yok. */
class Prefs(context: Context) {

    private val app: Context = context.applicationContext

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("orbit", Context.MODE_PRIVATE)
            .also { Hot.attach(it) }

    /** Сессии открытых вкладок — отдельный файл вне облачного бэкапа. */
    private val spSession: SharedPreferences =
        context.applicationContext.getSharedPreferences("orbit_session", Context.MODE_PRIVATE)

    init {
        // Новые defaultOn-списки каталога на уже установленной версии
        // не включены: набор сохранён в SharedPreferences. Одноразово
        // объединяем его с дефолтным набором, чтобы пользователь не
        // потерял свой выбор при обновлении.
        if (!sp.getBoolean(KEY_LISTS_MIGRATED_V2, false)) {
            val merged = HashSet(enabledLists)
            merged.addAll(FilterLists.defaultIds)
            sp.edit {
                putStringSet(KEY_LISTS, merged)
                putBoolean(KEY_LISTS_MIGRATED_V2, true)
            }
        }
        // 2.5'in yukarıdaki göçü AdGuard Base ve Tracking'i herkese ekledi;
        // ikisi motor derlemesini 1 GB'lık cihazda OOM'a sürüklüyordu (bkz.
        // FilterLists). Bir kez geri alınır — 2.5'ten önce bu listeler
        // katalogda yoktu, yani etkin olmaları neredeyse her zaman göçten.
        // İsteyen Ayarlar'dan yeniden açabilir.
        if (!sp.getBoolean(KEY_LISTS_MIGRATED_V3, false)) {
            sp.edit {
                putStringSet(KEY_LISTS, enabledLists - FilterLists.withdrawnDefaults)
                putBoolean(KEY_LISTS_MIGRATED_V3, true)
            }
        }
        // Старые турбо-исключения → пер-сайт профили (cv/anim выключены,
        // как раньше делало исключение); иначе дефолт — chatgpt.com.
        if (!sp.getBoolean(KEY_SITE_OVERRIDES_V2, false)) {
            val old = sp.getStringSet(KEY_TURBO_EXCLUDED, null)
            val profiles = mutableMapOf<String, Map<String, Boolean>>()
            if (old != null) {
                for (h in old) profiles[h] = mapOf(FEATURE_CV to false, FEATURE_ANIM to false)
            }
            if (profiles.isEmpty()) {
                profiles["chatgpt.com"] = mapOf(FEATURE_CV to false, FEATURE_ANIM to false)
            }
            sp.edit {
                putStringSet(
                    KEY_SITE_OVERRIDES,
                    profiles.map { (h, f) ->
                        "$h=${f.map { (k, b) -> "$k:${if (b) 1 else 0}" }.joinToString(",")}"
                    }.toSet()
                )
                putBoolean(KEY_SITE_OVERRIDES_V2, true)
                remove(KEY_TURBO_EXCLUDED)
            }
        }
    }

    // ------------------------------------------------------------- arama / açılış

    var searchEngine: String
        get() = sp.getString(KEY_SEARCH, DEFAULT_SEARCH)!!
        set(v) = sp.edit { putString(KEY_SEARCH, v) }

    var searchSuggestions: Boolean
        get() = sp.getBoolean(KEY_SEARCH_SUGGESTIONS, true)
        set(v) = sp.edit { putBoolean(KEY_SEARCH_SUGGESTIONS, v) }

    var homePage: String
        get() = sp.getString(KEY_HOME, HOME_URL)!!
        set(v) = sp.edit { putString(KEY_HOME, v) }

    /**
     * Başlangıç ekranı fotoğrafının sürümü ([HomeBackground] dosyası);
     * 0 = fotoğraf yok. Her yeni seçimde değişir, başlangıç ekranı yeniden çözer.
     */
    var homeBackgroundStamp: Long
        get() = sp.getLong(KEY_HOME_BG, 0L)
        set(v) = sp.edit { putLong(KEY_HOME_BG, v) }

    /** Uygulamaların açabildiği bağlantılar: sor / hep sitede kal / hep uygulamada aç. */
    var appLinkMode: String
        get() = sp.getString(KEY_APP_LINKS, APP_LINKS_ASK)!!
        set(v) = sp.edit { putString(KEY_APP_LINKS, v) }

    // -------------------------------------------------------------------- gizlilik

    var javaScriptEnabled: Boolean
        get() = sp.getBoolean(KEY_JS, true)
        set(v) = sp.edit { putBoolean(KEY_JS, v) }

    var blockThirdPartyCookies: Boolean
        get() = sp.getBoolean(KEY_3P_COOKIES, true)
        set(v) = sp.edit { putBoolean(KEY_3P_COOKIES, v) }

    var doNotTrack: Boolean
        get() = sp.getBoolean(KEY_DNT, true)
        set(v) = sp.edit { putBoolean(KEY_DNT, v) }

    /**
     * Google Safe Browsing. Kapatmak gezinme gecikmesini düşürür (her adres
     * için yapılan denetim kalkar) ama kötü amaçlı site uyarısı da kalkar.
     */
    var safeBrowsing: Boolean
        get() = sp.getBoolean(KEY_SAFE_BROWSING, true)
        set(v) = sp.edit { putBoolean(KEY_SAFE_BROWSING, v) }

    var saveHistory: Boolean
        get() = sp.getBoolean(KEY_HISTORY, true)
        set(v) = sp.edit { putBoolean(KEY_HISTORY, v) }

    var clearOnExit: Boolean
        get() = sp.getBoolean(KEY_CLEAR_EXIT, false)
        set(v) = sp.edit { putBoolean(KEY_CLEAR_EXIT, v) }

    // ------------------------------------------------------------------ engelleme

    // Bu üçü istek başına okunur; değerleri [Hot] içinde bellekte tutulur.

    var adBlockEnabled: Boolean
        get() = Hot.adBlock
        set(v) {
            Hot.adBlock = v
            sp.edit { putBoolean(KEY_ADBLOCK, v) }
        }

    var cosmeticFiltering: Boolean
        get() = Hot.cosmetic
        set(v) {
            Hot.cosmetic = v
            sp.edit { putBoolean(KEY_COSMETIC, v) }
        }

    /**
     * Engelleme düzeyi (Brave'deki gibi): [BLOCK_STANDARD] yalnızca üçüncü
     * taraf istekleri engeller, sitenin kendi alan adından gelenlere dokunmaz
     * (daha az site bozulur); [BLOCK_STRICT] birinci tarafı da engeller.
     */
    var blockingLevel: Int
        get() = Hot.level
        set(v) {
            Hot.level = v
            sp.edit { putInt(KEY_BLOCK_LEVEL, v) }
        }

    /** PDF'ler indirilmeden Orbit'in kendi görüntüleyicisinde açılsın. */
    var openPdf: Boolean
        get() = sp.getBoolean(KEY_OPEN_PDF, true)
        set(v) = sp.edit { putBoolean(KEY_OPEN_PDF, v) }

    /**
     * Orbit'in kendi çok bağlantılı indirme yöneticisi; kapalıysa sistemin
     * DownloadManager'ı kullanılır.
     */
    var builtinDownloader: Boolean
        get() = sp.getBoolean(KEY_BUILTIN_DL, true)
        set(v) = sp.edit { putBoolean(KEY_BUILTIN_DL, v) }

    /** İndirme başına en çok bağlantı (parça) sayısı. */
    var downloadConnections: Int
        get() = sp.getInt(KEY_DL_CONNECTIONS, 4).coerceIn(1, 16)
        set(v) = sp.edit { putInt(KEY_DL_CONNECTIONS, v) }

    /** WebRTC'yi tamamen kapatır (yerel / VPN dışı IP sızıntısı). */
    var blockWebRtc: Boolean
        get() = sp.getBoolean(KEY_WEBRTC, false)
        set(v) = sp.edit { putBoolean(KEY_WEBRTC, v) }

    /** DOM taramasına dayalı genel kozmetik filtreleme (uBO'nun yaptığı gibi). */
    var genericCosmetic: Boolean
        get() = Hot.generic
        set(v) {
            Hot.generic = v
            sp.edit { putBoolean(KEY_GENERIC_COSMETIC, v) }
        }

    var enabledLists: Set<String>
        get() = sp.getStringSet(KEY_LISTS, null) ?: FilterLists.defaultIds
        set(v) = sp.edit { putStringSet(KEY_LISTS, v) }

    var customRules: String
        get() = sp.getString(KEY_CUSTOM_RULES, "")!!
        set(v) = sp.edit { putString(KEY_CUSTOM_RULES, v) }

    /** Kapalıyken kurallar silinmez, yalnızca motora verilmez. */
    var customRulesEnabled: Boolean
        get() = sp.getBoolean(KEY_CUSTOM_RULES_ON, true)
        set(v) = sp.edit { putBoolean(KEY_CUSTOM_RULES_ON, v) }

    val activeCustomRules: String
        get() = if (customRulesEnabled) customRules else ""

    var customFilterUrls: Set<String>
        get() = sp.getStringSet(KEY_CUSTOM_URLS, null) ?: emptySet()
        set(v) = sp.edit { putStringSet(KEY_CUSTOM_URLS, v) }

    var lastListUpdate: Long
        get() = sp.getLong(KEY_LAST_UPDATE, 0L)
        set(v) = sp.edit { putLong(KEY_LAST_UPDATE, v) }

    /**
     * Son (başarılı ya da değil) otomatik indirme denemesi. Çevrimdışıyken
     * `lastListUpdate` ilerlemediği için her açılışta ağ denenirdi; bu değer
     * yeniden denemeyi seyreltir. Ayarlardaki "son güncelleme" tarihini etkilemez.
     */
    var lastListAttempt: Long
        get() = sp.getLong(KEY_LAST_ATTEMPT, 0L)
        set(v) = sp.edit { putLong(KEY_LAST_ATTEMPT, v) }

    var engineStamp: String
        get() = sp.getString(KEY_STAMP, "")!!
        set(v) = sp.edit { putString(KEY_STAMP, v) }

    /**
     * `engine.bin` dosyasının yazıldığı andaki boyutu ve değiştirilme zamanı
     * (`boyut@zaman`). Açılışta dosyanın bu damgayla eşleşmesi aranır.
     *
     * Yalnızca `stat` çağrısı olan ucuz bir ön eleme; asıl bütünlük denetimi
     * yerel taraftaki uzunluk + xxHash32 özetidir (lib.rs `cache`).
     */
    var engineFileSeal: String
        get() = sp.getString(KEY_ENGINE_SEAL, "")!!
        set(v) = sp.edit { putString(KEY_ENGINE_SEAL, v) }

    /**
     * Tam xxHash32 özeti doğrulanmış `engine.bin`'in [engineFileSeal] değeri
     * (`sealOf`). Dosyanın şu anki damgası bununla eşleşiyorsa sonraki
     * açılışlarda özet atlanır; yalnızca başlık denetlenir. Dosya yeniden
     * yazılmadan önce boşaltılır, böylece yazım yarıda kesilirse bayat bir
     * doğrulama işareti kalmaz. Yazım **eşzamanlı** yapılır.
     */
    var engineVerifiedSeal: String
        get() = sp.getString(KEY_ENGINE_VERIFIED_SEAL, "")!!
        set(v) = sp.edit(commit = true) { putString(KEY_ENGINE_VERIFIED_SEAL, v) }

    /**
     * Başlayıp bitmeyen motor derlemesinin girdi damgası. Derleme süreci
     * öldürürse açılışta aynı girdiyle sonsuz yeniden denenmesin diye
     * derlemeden önce **eşzamanlı** ([beginEngineBuild]) yazılır; derleme
     * bitince [finishEngineBuild] ya da [clearPendingBuild] siler.
     */
    val pendingBuildStamp: String
        get() = sp.getString(KEY_PENDING_BUILD, "")!!

    /**
     * Aynı damgayla başlatılıp bitirilemeyen derleme sayısı (süren deneme
     * dahil). Yalnızca [pendingBuildStamp] doluyken anlamlıdır. Eski sürümün
     * bıraktığı işarette bu alan yoktur (0): işaret varsa en az bir deneme
     * ölmüş demektir.
     */
    val pendingBuildAttempts: Int
        get() = sp.getInt(KEY_PENDING_ATTEMPTS, 0)

    /** Derlemeyi yürüten sürecin pid'i; çıkış nedenini sorgulamak için (API 30+). */
    val pendingBuildPid: Int
        get() = sp.getInt(KEY_PENDING_PID, 0)

    /** Son derleme denemesinin başlangıç zamanı (ms); bekleme süresi için. */
    val pendingBuildTime: Long
        get() = sp.getLong(KEY_PENDING_TIME, 0L)

    /**
     * Derleme başlarken **tek bir eşzamanlı yazımla**: işaret + deneme sayısı +
     * pid + zaman damgası kaydedilir ve doğrulama işareti boşaltılır.
     * Doğrulama işareti `engine.bin` yeniden yazılmadan önce silinmeli
     * (bkz. [engineVerifiedSeal]); ayrı yazım yerine buraya katıldı, derleme
     * başına bir `fsync` eksik.
     */
    fun beginEngineBuild(stamp: String, attempts: Int, pid: Int, now: Long) {
        sp.edit(commit = true) {
            putString(KEY_PENDING_BUILD, stamp)
            putInt(KEY_PENDING_ATTEMPTS, attempts)
            putInt(KEY_PENDING_PID, pid)
            putLong(KEY_PENDING_TIME, now)
            putString(KEY_ENGINE_VERIFIED_SEAL, "")
        }
    }

    /**
     * Derleme başarıyla (ya da önbelleğe yazılamayarak) bittiğinde: yeni
     * üçlü (damga, dosya damgası, doğrulama işareti) ve bekleyen derleme
     * işaretinin silinmesi **tek eşzamanlı yazımla** kalıcı olur. Böylece
     * her kesinti anında ya eski durum (işaret duruyor) ya da tam yeni durum
     * görülür; damga yazılıp işaret kalmış (ya da tersi) bir ara hâl olmaz.
     */
    fun finishEngineBuild(stamp: String, fileSeal: String, verifiedSeal: String) {
        sp.edit(commit = true) {
            putString(KEY_STAMP, stamp)
            putString(KEY_ENGINE_SEAL, fileSeal)
            putString(KEY_ENGINE_VERIFIED_SEAL, verifiedSeal)
            removePending()
        }
    }

    /** Bekleyen derleme işaretini siler (derleme süreç yaşarken bitti ya da başarısız oldu). */
    fun clearPendingBuild() {
        sp.edit(commit = true) { removePending() }
    }

    private fun SharedPreferences.Editor.removePending() {
        remove(KEY_PENDING_BUILD)
        remove(KEY_PENDING_ATTEMPTS)
        remove(KEY_PENDING_PID)
        remove(KEY_PENDING_TIME)
    }

    var blockedCount: Long
        get() = sp.getLong(KEY_BLOCKED, 0L)
        set(v) = sp.edit { putLong(KEY_BLOCKED, v) }

    // --------------------------------------------------------- site bazlı izin listesi

    fun isAllowlisted(host: String): Boolean =
        host.isNotEmpty() && Hot.allowlist.contains(host)

    fun setAllowlisted(host: String, allowed: Boolean) {
        if (host.isEmpty()) return
        val set = HashSet(Hot.allowlist)
        if (allowed) set.add(host) else set.remove(host)
        Hot.allowlist = set
        sp.edit { putStringSet(KEY_ALLOWLIST, set) }
    }

    // -------------------------------------------------------------------- görünüm

    /** 0 = sistem, 1 = açık, 2 = koyu */
    var theme: Int
        get() = sp.getInt(KEY_THEME, 0)
        set(v) = sp.edit { putInt(KEY_THEME, v) }

    /** Vurgu renginin anahtarı ([com.orbit.browser.ui.Accent]). */
    var accent: String
        get() = sp.getString(KEY_ACCENT, null) ?: "blue"
        set(v) = sp.edit { putString(KEY_ACCENT, v) }

    /** Sayfayı WebView'in karanlık moduyla zorla koyult. */
    var forceDarkWeb: Boolean
        get() = sp.getBoolean(KEY_FORCE_DARK, false)
        set(v) = sp.edit { putBoolean(KEY_FORCE_DARK, v) }

    /**
     * Menüdeki "Yakınlaştır" ile site başına seçilen sayfa yakınlaştırması
     * (host → yüzde). %100 olan siteler saklanmaz. İstek yolunda okunmadığı
     * için [Hot]'ta tutulmaz; yalnızca menüde ve görünüm kurulurken okunur.
     */
    var pageZoom: Map<String, Int>
        get() = sp.getStringSet(KEY_PAGE_ZOOM, null).orEmpty().mapNotNull { e ->
            val i = e.lastIndexOf('=')
            if (i <= 0) return@mapNotNull null
            val pct = e.substring(i + 1).toIntOrNull() ?: return@mapNotNull null
            e.substring(0, i) to pct
        }.toMap()
        set(v) = sp.edit {
            putStringSet(
                KEY_PAGE_ZOOM,
                v.filterValues { it != PAGE_ZOOM_DEFAULT }.map { (h, p) -> "$h=$p" }.toSet()
            )
        }

    fun pageZoomFor(host: String): Int = pageZoom[host] ?: PAGE_ZOOM_DEFAULT

    fun setPageZoom(host: String, percent: Int) {
        if (host.isEmpty()) return
        val next = pageZoom.toMutableMap()
        if (percent == PAGE_ZOOM_DEFAULT) next.remove(host) else next[host] = percent
        pageZoom = next
    }

    /**
     * Adres çubuğu konumu.
     *
     * - `URL_BAR_AUTO` (öntanım): sw >= 600dp cihazlarda üstte, telefonda altta.
     * - `URL_BAR_TOP`: her yerde üstte (klasik masaüstü tarzı).
     * - `URL_BAR_BOTTOM`: her yerde altta (parmak menzili).
     *
     * MainActivity `onCreate`'te okur ve buna göre farklı layout inflate eder;
     * değişince `recreate()` gerekir.
     */
    var urlBarPosition: String
        get() = sp.getString(KEY_URL_BAR_POSITION, URL_BAR_AUTO)!!
        set(v) = sp.edit { putString(KEY_URL_BAR_POSITION, v) }

    /** Bu yapılandırma için gerçekten kullanılacak konum ("top" ya da "bottom"). */
    fun effectiveUrlBarPosition(smallestScreenWidthDp: Int): String =
        when (urlBarPosition) {
            URL_BAR_TOP -> URL_BAR_TOP
            URL_BAR_BOTTOM -> URL_BAR_BOTTOM
            else -> if (smallestScreenWidthDp >= TABLET_SW_THRESHOLD_DP) URL_BAR_TOP else URL_BAR_BOTTOM
        }

    /** Tablet düzeninde adres çubuğunun altındaki yer imleri çubuğu. */
    var bookmarksBar: Boolean
        get() = sp.getBoolean(KEY_BOOKMARKS_BAR, true)
        set(v) = sp.edit { putBoolean(KEY_BOOKMARKS_BAR, v) }

    /**
     * Kullanıcının seçimi: [LIVE_TABS_AUTO] (varsayılan) ya da elle bir sayı.
     * Eskiden varsayılan her cihazda 1'di; elle seçilmiş değerler korunur.
     */
    var liveTabSetting: Int
        get() = sp.getInt(KEY_LIVE_TABS, LIVE_TABS_AUTO)
        set(v) = sp.edit { putInt(KEY_LIVE_TABS, v) }

    /** Aynı anda canlı tutulacak WebView sayısı (otomatikse RAM'e göre). */
    val liveTabLimit: Int
        get() = liveTabSetting.takeIf { it > 0 } ?: autoLiveTabs(app)

    var blockImages: Boolean
        get() = sp.getBoolean(KEY_BLOCK_IMAGES, false)
        set(v) = sp.edit { putBoolean(KEY_BLOCK_IMAGES, v) }

    /** Базовый пакет оптимизации: lazy-картинки, async-декод, приоритет рендерера. */
    var optimizations: Boolean
        get() = sp.getBoolean(KEY_OPTIMIZATIONS, true)
        set(v) = sp.edit { putBoolean(KEY_OPTIMIZATIONS, v) }

    /** Турбо-пакет: агрессивные оптимизации, могут ломать отдельные функции сайтов. */
    var turboPack: Boolean
        get() = sp.getBoolean(KEY_TURBO_PACK, false)
        set(v) = sp.edit { putBoolean(KEY_TURBO_PACK, v) }

    /** Турбо: не рендерить секции вне экрана (content-visibility). */
    var turboContentVis: Boolean
        get() = sp.getBoolean(KEY_TURBO_CONTENT_VIS, false)
        set(v) = sp.edit { putBoolean(KEY_TURBO_CONTENT_VIS, v) }

    /** Турбо: отключить CSS-анимации и переходы. */
    var turboNoAnim: Boolean
        get() = sp.getBoolean(KEY_TURBO_NO_ANIM, false)
        set(v) = sp.edit { putBoolean(KEY_TURBO_NO_ANIM, v) }

    /** Турбо: отдавать популярные CDN-библиотеки из локального кэша. */
    var turboLibCache: Boolean
        get() = sp.getBoolean(KEY_TURBO_LIB_CACHE, false)
        set(v) = sp.edit { putBoolean(KEY_TURBO_LIB_CACHE, v) }

    /** GPU-облегчение (тени/blur/fixed-фоны выключены) — глобально, вне турбо. */
    var gpuEase: Boolean
        get() = sp.getBoolean(KEY_GPU_EASE, false)
        set(v) = sp.edit { putBoolean(KEY_GPU_EASE, v) }

    /**
     * Пер-сайт профили оптимизации: host → опция→значение (только отличия от
     * глобальных). Опции: base, cv, anim, gpu, lib.
     */
    var siteOverrides: Map<String, Map<String, Boolean>>
        // Ayrıştırılmış harita [Hot] içinde tutulur: eskiden her okumada
        // StringSet çözülüp yeni harita kuruluyordu ve bu, `LibCache`
        // üzerinden **her ağ isteğinde** tekrarlanıyordu.
        get() = Hot.siteOverrides
        set(v) = sp.edit {
            putStringSet(
                KEY_SITE_OVERRIDES,
                v.map { (h, f) ->
                    "$h=${f.map { (k, b) -> "$k:${if (b) 1 else 0}" }.joinToString(",")}"
                }.toSet()
            )
        }

    /** Эффективное значение опции для хоста: профиль сайта ?: глобальное. */
    fun effectiveFeature(host: String, feature: String, global: Boolean): Boolean {
        return siteOverrides[host]?.get(feature) ?: global
    }

    /**
     * Yerel kütüphane önbelleği herhangi bir yerde (küresel ya da bir site
     * profilinde) açık mı? İstek yolunda önce buna bakılır; kapalıysa
     * adres hiç incelenmez. Değer [Hot] içinde hazır tutulur.
     */
    val libCacheAnywhere: Boolean get() = Hot.libCacheAnywhere

    /**
     * Kullanıcının başlangıç ekranına elle eklediği kısayollar. Izgarada
     * geçmişten türeyenlerden **önce** ve buradaki sırayla görünürler.
     *
     * Sıra korunmalı olduğu için `StringSet` (sırasız) değil, satır başına
     * bir kayıt tutan tek metin kullanılır: `adres \t başlık`. Başlıktaki
     * ayraç karakterleri yazarken boşluğa çevrilir.
     */
    var pinnedShortcuts: List<BrowserDb.Entry>
        get() {
            val raw = sp.getString(KEY_PINNED_SHORTCUTS, "").orEmpty()
            if (raw.isEmpty()) return emptyList()
            val out = ArrayList<BrowserDb.Entry>()
            for (line in raw.split('\n')) {
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                out.add(BrowserDb.Entry(line.substring(0, tab), line.substring(tab + 1)))
            }
            return out
        }
        set(v) = sp.edit {
            putString(
                KEY_PINNED_SHORTCUTS,
                v.joinToString("\n") { "${it.url.clean()}\t${it.title.clean()}" }
            )
        }

    /**
     * Başlangıç ekranından kaldırılan siteler (ana bilgisayar adıyla).
     * Geçmiş silinmez; site yalnızca ızgarada görünmez — aksi hâlde
     * kaldırılan site bir sonraki ziyarette geri gelirdi.
     */
    var hiddenShortcutHosts: Set<String>
        get() = sp.getStringSet(KEY_HIDDEN_SHORTCUTS, null) ?: emptySet()
        set(v) = sp.edit { putStringSet(KEY_HIDDEN_SHORTCUTS, HashSet(v)) }

    /** Izgarayı fabrika hâline döndürür: elle eklenenler ve gizlenenler silinir. */
    fun resetHomeShortcuts() = sp.edit {
        remove(KEY_PINNED_SHORTCUTS)
        remove(KEY_HIDDEN_SHORTCUTS)
    }

    private fun String.clean() = replace('\n', ' ').replace('\t', ' ').trim()

    /**
     * Açılışta son oturumun geri yüklenip yüklenmeyeceği. recreate() ve
     * sistemin süreci öldürmesinde sekmeler `onSaveInstanceState` ile geri
     * gelir (bu ayardan bağımsız); bu ayar, durum paketi olmayan açılışlarda
     * (başlatıcı simgesi, dış bağlantı, süreç öldükten sonra) diskteki son
     * oturumun kullanılıp kullanılmayacağını belirler.
     */
    var restoreTabs: Boolean
        get() = sp.getBoolean(KEY_RESTORE_TABS, false)
        set(v) = sp.edit { putBoolean(KEY_RESTORE_TABS, v) }

    var savedSession: String
        // URI открытых вкладок — приватность: отдельный SharedPreferences,
        // который не попадает в облачный бэкап и перенос (см. backup_rules).
        get() = spSession.getString(KEY_SAVED_SESSION, "")!!
        set(v) = spSession.edit { putString(KEY_SAVED_SESSION, v) }

    /**
     * İstek başına okunan ayarların bellek içi kopyası.
     *
     * `SharedPreferences` her `get` çağrısında kendi kilidini alır.
     * `shouldInterceptRequest` bir sayfa yüklenirken saniyede yüzlerce kez,
     * üstelik birkaç ağ iş parçacığından birden çalışıyor; bu kilit orada
     * ölçülebilir bir sıraya dönüşüyordu. Değerler burada `volatile` alanlarda
     * tutulur, dosya değiştikçe dinleyiciyle tazelenir.
     */
    private object Hot {
        @Volatile var adBlock: Boolean = true
        @Volatile var cosmetic: Boolean = true
        @Volatile var generic: Boolean = true
        @Volatile var level: Int = BLOCK_STRICT
        @Volatile var allowlist: Set<String> = emptySet()
        @Volatile var siteOverrides: Map<String, Map<String, Boolean>> = emptyMap()
        @Volatile var libCacheAnywhere: Boolean = false

        // Dinleyici güçlü referansla tutulmalı; SharedPreferences zayıf tutar.
        private val listener =
            SharedPreferences.OnSharedPreferenceChangeListener { sp, _ -> read(sp) }

        private var attached = false

        @Synchronized
        fun attach(sp: SharedPreferences) {
            if (attached) return
            attached = true
            read(sp)
            sp.registerOnSharedPreferenceChangeListener(listener)
        }

        private fun read(sp: SharedPreferences) {
            adBlock = sp.getBoolean(KEY_ADBLOCK, true)
            cosmetic = sp.getBoolean(KEY_COSMETIC, true)
            generic = sp.getBoolean(KEY_GENERIC_COSMETIC, true)
            level = sp.getInt(KEY_BLOCK_LEVEL, BLOCK_STRICT)
            // Kopyalanır: SharedPreferences kendi kümesini geri verir ve o küme
            // sonraki yazımlarda değişebilir.
            allowlist = sp.getStringSet(KEY_ALLOWLIST, null)?.let { HashSet(it) } ?: emptySet()
            val overrides = parseOverrides(sp.getStringSet(KEY_SITE_OVERRIDES, null))
            siteOverrides = overrides
            libCacheAnywhere =
                (sp.getBoolean(KEY_TURBO_PACK, false) && sp.getBoolean(KEY_TURBO_LIB_CACHE, false)) ||
                    overrides.values.any { it[FEATURE_LIB] == true }
        }

        private fun parseOverrides(raw: Set<String>?): Map<String, Map<String, Boolean>> {
            if (raw.isNullOrEmpty()) return emptyMap()
            val out = HashMap<String, Map<String, Boolean>>(raw.size * 2)
            for (line in raw) {
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val host = line.substring(0, eq)
                val flags = HashMap<String, Boolean>(8)
                for (p in line.substring(eq + 1).split(',')) {
                    val c = p.indexOf(':')
                    if (c > 0) flags[p.substring(0, c)] = p.substring(c + 1) == "1"
                }
                out[host] = flags
            }
            return out
        }
    }

    fun getSearchEngineName(): String =
        SEARCH_ENGINES.entries.firstOrNull { it.value == searchEngine }?.key ?: "Google"

    companion object {
        private const val KEY_OPEN_PDF = "open_pdf"
        private const val KEY_APP_LINKS = "app_links"
        const val APP_LINKS_ASK = "ask"
        const val APP_LINKS_NEVER = "never"
        const val APP_LINKS_ALWAYS = "always"

        const val DEFAULT_SEARCH = "https://www.google.com/search?q=%s"

        /** Yerel başlangıç ekranını temsil eden sözde adres. */
        const val HOME_URL = "orbit://home"

        val SEARCH_ENGINES = linkedMapOf(
            "DuckDuckGo" to "https://duckduckgo.com/?q=%s",
            "Google" to "https://www.google.com/search?q=%s",
            "Bing" to "https://www.bing.com/search?q=%s",
            "Brave" to "https://search.brave.com/search?q=%s",
            "Startpage" to "https://www.startpage.com/sp/search?query=%s",
            "Yandex" to "https://yandex.com.tr/search/?text=%s"
        )

        private const val KEY_SEARCH = "search_engine"
        private const val KEY_SEARCH_SUGGESTIONS = "search_suggestions"
        private const val KEY_HOME = "home_page"
        private const val KEY_JS = "javascript"
        private const val KEY_3P_COOKIES = "block_3p_cookies"
        private const val KEY_DNT = "do_not_track"
        private const val KEY_SAFE_BROWSING = "safe_browsing"
        private const val KEY_HISTORY = "save_history"
        private const val KEY_CLEAR_EXIT = "clear_on_exit"
        private const val KEY_ADBLOCK = "adblock"
        private const val KEY_COSMETIC = "cosmetic"
        private const val KEY_GENERIC_COSMETIC = "generic_cosmetic"
        private const val KEY_BLOCK_LEVEL = "block_level"
        private const val KEY_WEBRTC = "block_webrtc"
        private const val KEY_BUILTIN_DL = "builtin_downloader"
        private const val KEY_DL_CONNECTIONS = "download_connections"
        const val BLOCK_STANDARD = 0
        const val BLOCK_STRICT = 1
        private const val KEY_LISTS = "lists"
        private const val KEY_LISTS_MIGRATED_V2 = "lists_migrated_v2"
        private const val KEY_HOME_BG = "home_background_stamp"
        private const val KEY_LISTS_MIGRATED_V3 = "lists_migrated_v3"
        private const val KEY_CUSTOM_RULES = "custom_rules"
        private const val KEY_CUSTOM_RULES_ON = "custom_rules_on"
        private const val KEY_CUSTOM_URLS = "custom_urls"
        private const val KEY_LAST_UPDATE = "last_update"
        private const val KEY_LAST_ATTEMPT = "last_list_attempt"
        private const val KEY_STAMP = "engine_stamp"
        private const val KEY_ENGINE_SEAL = "engine_file_seal"
        private const val KEY_ENGINE_VERIFIED_SEAL = "engine_verified_seal"
        private const val KEY_PENDING_BUILD = "engine_pending_build"
        private const val KEY_PENDING_ATTEMPTS = "engine_pending_attempts"
        private const val KEY_PENDING_PID = "engine_pending_pid"
        private const val KEY_PENDING_TIME = "engine_pending_time"
        private const val KEY_BLOCKED = "blocked_count"
        private const val KEY_ALLOWLIST = "allowlist"
        private const val KEY_THEME = "theme"
        private const val KEY_ACCENT = "accent"
        private const val KEY_FORCE_DARK = "force_dark"
        private const val KEY_PAGE_ZOOM = "page_zoom"
        const val PAGE_ZOOM_DEFAULT = 100

        /** Chrome'un yakınlaştırma basamakları; − / + bunlar arasında gezer. */
        val PAGE_ZOOM_LEVELS = intArrayOf(50, 67, 75, 80, 90, 100, 110, 125, 150, 175, 200, 250, 300)
        private const val KEY_LIVE_TABS = "live_tabs"

        const val LIVE_TABS_AUTO = 0

        @Volatile private var autoLiveTabsCache = 0

        /** Cihazın toplam RAM'i (bayt); okunamazsa 0. */
        fun totalRam(context: Context): Long = try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
        } catch (_: Throwable) {
            0L
        }

        /**
         * RAM'e göre canlı sekme sayısı. Sistemin bildirdiği toplam, kutudaki
         * değerden biraz azdır (2 GB → ~1,8 GB), eşikler buna göre. Her
         * oluşturucu sayfaya göre 100–300 MB tutar; bellek sıkışınca
         * [com.orbit.browser.browser.TabManager.trimMemory] yine uyutur.
         */
        fun autoLiveTabs(context: Context): Int {
            autoLiveTabsCache.takeIf { it > 0 }?.let { return it }
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val gb = totalRam(context) / (1024.0 * 1024 * 1024)
            var n = when {
                am?.isLowRamDevice == true || gb <= 0.0 || gb < 1.5 -> 1
                gb < 2.5 -> 2
                gb < 3.5 -> 3
                gb < 5.0 -> 4
                gb < 7.0 -> 6
                else -> 8
            }
            // Android 7 ve öncesi: WebView oluşturucusu uygulama sürecinin
            // içinde; sekmeler aynı süreci şişirir, süreç topluca ölür.
            if (android.os.Build.VERSION.SDK_INT < 26) n = n.coerceAtMost(2)
            autoLiveTabsCache = n
            return n
        }
        private const val KEY_BLOCK_IMAGES = "block_images"
        private const val KEY_OPTIMIZATIONS = "optimizations"
        private const val KEY_TURBO_PACK = "turbo_pack"
        private const val KEY_TURBO_CONTENT_VIS = "turbo_content_vis"
        private const val KEY_TURBO_NO_ANIM = "turbo_no_anim"
        private const val KEY_TURBO_LIB_CACHE = "turbo_lib_cache"
        private const val KEY_GPU_EASE = "gpu_ease"
        private const val KEY_SITE_OVERRIDES = "site_overrides"
        private const val KEY_SITE_OVERRIDES_V2 = "site_overrides_v2"
        private const val KEY_TURBO_EXCLUDED = "turbo_excluded"

        const val FEATURE_BASE = "base"
        const val FEATURE_CV = "cv"
        const val FEATURE_ANIM = "anim"
        const val FEATURE_GPU = "gpu"
        const val FEATURE_LIB = "lib"
        private const val KEY_RESTORE_TABS = "restore_tabs"
        private const val KEY_SAVED_SESSION = "saved_session"
        private const val KEY_PINNED_SHORTCUTS = "pinned_shortcuts"
        private const val KEY_HIDDEN_SHORTCUTS = "hidden_shortcuts"

        private const val KEY_URL_BAR_POSITION = "url_bar_position"
        private const val KEY_BOOKMARKS_BAR = "bookmarks_bar"
        const val URL_BAR_AUTO = "auto"
        const val URL_BAR_TOP = "top"
        const val URL_BAR_BOTTOM = "bottom"

        /** Otomatik konum için "tablet" eşiği: kısa kenar dp cinsinden. */
        const val TABLET_SW_THRESHOLD_DP = 600
    }
}
