package com.orbit.browser.adblock

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import com.orbit.browser.data.Prefs
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream

/**
 * Filtre listelerinin indirilmesi, derlenmesi ve motorun yaşam döngüsü.
 *
 * Soğuk açılışta 3 MB'lık metni yeniden ayrıştırmak zayıf cihazlarda
 * saniyeler sürdüğü için derlenmiş motor diske serileştirilir; sonraki
 * açılışlarda yalnızca bu ikili dosya okunur.
 */
class AdblockService private constructor(context: Context) {

    private val app = context.applicationContext
    private val prefs = Prefs(app)

    /**
     * İndirme ve derleme. Arka plan önceliğiyle çalışır: soğuk açılışta
     * 4 MB'lık listeyi ayrıştırırken kullanıcı arayüzü iş parçacığıyla eşit
     * öncelikte yarışması, zayıf cihazda ilk karenin gecikmesi demekti.
     */
    private val io = background("adblock", Process.THREAD_PRIORITY_BACKGROUND)

    /**
     * Sayfa çalışırken yapılan motor sorguları (genel kozmetik seçiciler).
     * İndirmeyle aynı sıraya girmemesi için ayrı; tek iş parçacığı olduğu
     * için sorgular kendiliğinden birikmeden sırayla işlenir. Sonucu sayfa
     * beklediğinden indirmeden bir tık öncelikli.
     */
    private val queries = background("adblock-query", Process.THREAD_PRIORITY_DEFAULT + 2)

    private val main = Handler(Looper.getMainLooper())

    /** İstek başına verilen kararların önbelleği; motor değişince temizlenir. */
    val decisions = DecisionCache()

    private val filtersDir = File(app.filesDir, "filters")
    private val engineFile = File(app.filesDir, "engine.bin")
    private val trialFile = File(app.filesDir, "engine.trial")
    private val hostsFile = File(app.filesDir, "hosts.bin")

    /**
     * Önbellekten kurulan motorun deneme süresi işareti. Dosya bir boş
     * işarettir (eskiden `Prefs` içinde eşzamanlı yazılan bir boolean'dı).
     * Varlığı: önbellekten kurulan motor henüz bir sorguyu sağ salim
     * yanıtlamadı. Oluşturma, silme ve varlık denetimi ~1 ms sürer; `fsync`
     * yoktur. Gerekçe: yerel bir çöküşte süreç ölür ama çekirdek dosyayı
     * (sayfa önbelleği) tutar, işaret kalır. Dosyanın kaybolabileceği tek
     * durum ani güç kesintisidir ve bunun burada bir sakıncası yoktur.
     * Açılışta dosya varsa süreç önbellekli motorla yerel olarak çökmüş
     * demektir: `engine.bin` silinir, çöküş döngüsü kırılır.
     */
    private var engineCacheTrial: Boolean
        get() = trialFile.exists()
        set(v) {
            try {
                // İçerik: önbellekli motorun art arda kaç açılışta
                // kanıtlanamadan öldüğü (API < 30'da çöküş ayırt edilemiyor).
                if (v) trialFile.writeText((trialStrikes() + 1).toString()) else trialFile.delete()
            } catch (_: Throwable) {
            }
        }

    /** İşaret dosyasındaki sayaç; dosya yoksa 0, okunamazsa 1. */
    private fun trialStrikes(): Int = try {
        if (!trialFile.exists()) 0 else trialFile.readText().trim().toIntOrNull() ?: 1
    } catch (_: Throwable) {
        1
    }

    @Volatile
    var engine: AdblockEngine = AdblockEngine.empty()
        private set

    /**
     * Saf ana bilgisayar kurallarının hızlı yolu. Motordan **önce** kurulur:
     * ~670 KB'lık tablo milisaniyeler içinde okunurken tam motor bu cihaz
     * sınıfında ~900 ms sürüyor. Böylece motor hazırlanırken de engelleme
     * çalışır.
     */
    @Volatile
    var hosts: HostBlocklist = HostBlocklist.EMPTY
        private set

    @Volatile
    var state: State = State.IDLE
        private set

    private val blocked = AtomicLong(prefs.blockedCount)
    private val listeners = ArrayList<(State) -> Unit>()

    enum class State { IDLE, LOADING, READY, FAILED }

    val blockedTotal: Long get() = blocked.get()

    /**
     * Ağ iş parçacığından çağrılır. Sayaç bellekte tutulur; diske yazım
     * seyrekleştirildi ve uygulamadan çıkarken [flushCounters] ile tamamlanır.
     */
    fun onBlocked() {
        val n = blocked.incrementAndGet()
        if (n % 250L == 0L) prefs.blockedCount = n
    }

    /** Uygulama arka plana alınırken sayaç kalıcı hale getirilir. */
    fun flushCounters() {
        prefs.blockedCount = blocked.get()
        // Süreç önbellekli motorla buraya kadar çökmeden geldi. Arka planda
        // bellek yüzünden öldürülürse bu bir çöküş sayılmasın; yoksa bir
        // sonraki açılış önbelleği boş yere silip yeniden derlerdi.
        if (engineCacheTrial) engineCacheTrial = false
    }

    /**
     * Sayfa çalışırken yapılan motor sorgusunu arka plana taşır.
     * Sonucu ana iş parçacığına döndürmek çağıranın işi ([postMain]).
     */
    fun query(block: () -> Unit) {
        queries.execute(block)
    }

    fun postMain(block: () -> Unit) {
        main.post(block)
    }

    fun addListener(l: (State) -> Unit) {
        listeners.add(l)
        l(state)
    }

    fun removeListener(l: (State) -> Unit) {
        listeners.remove(l)
    }

    private fun publish(s: State) {
        state = s
        main.post { for (l in ArrayList(listeners)) l(s) }
    }

    /** Uygulama açılışında çağrılır; hızlı yol diskteki derlenmiş motordur. */
    fun start() {
        if (state == State.LOADING) return
        // Web uygulaması penceresi de çağırır. Çalışan motoru yeniden yüklemek
        // 11 MB'ı baştan ısıtıp derlenmiş düzenli ifadeleri ve karar
        // önbelleğini boşa atıyordu; değişiklikler [refresh]/[rebuild]'den gelir.
        if (state == State.READY && engine.isValid() && !engine.poisoned) return
        publish(State.LOADING)
        io.execute {
            try {
                // Son açılışta önbellekten kurulan motor tek bir sorguyu
                // bitiremeden süreç öldü: büyük olasılıkla motor verisi
                // yüzünden yerelde çöktü (SIGSEGV/abort `catch_unwind` ile
                // yakalanamaz). Aynı dosya her açılışta aynı çöküş demek.
                // API < 30'da ölüm nedeni bilinmez: ön planda bir force-stop ya
                // da LMK da işareti bırakır. Tek seferde silmek her böyle
                // ölümde 12 MB'lık motoru yeniden derletiyordu (emülatör,
                // API 21/23); ancak art arda ikinci kanıtlanamayan açılışta
                // silinir. Gerçek bir çöküş döngüsü en çok iki çöküş sürer.
                if (engineCacheTrial) {
                    val strikes = trialStrikes()
                    when (lastExitWasNativeCrash()) {
                        true -> {
                            Log.w(TAG, "Önceki oturum önbellekli motorla çöktü; engine.bin siliniyor")
                            dropEngineCache()
                        }
                        false -> engineCacheTrial = false
                        null -> if (strikes >= 2) {
                            Log.w(TAG, "Önbellekli motor $strikes açılıştır kanıtlanamadı; engine.bin siliniyor")
                            dropEngineCache()
                        } else {
                            Log.i(TAG, "Önbellekli motor önceki açılışta kanıtlanamadı (neden bilinmiyor); bir kez daha deneniyor")
                        }
                    }
                }
                // Yarıda kalan atomik yazmanın artığı (12 MB).
                File(engineFile.path + ".tmp").delete()
                val stamp = currentStamp()
                // Hızlı yol tam motordan önce kurulur.
                loadHostsCache(stamp)
                // Boyut+değiştirilme zamanı damgası ucuz bir ön eleme
                // (yalnızca `stat`). Tam xxHash32 özeti (~12 MB okuma) yalnızca
                // dosya son doğrulamadan beri değişmişse alınır: damga
                // `engineVerifiedSeal` ile eşleşiyorsa özet atlanır ve yalnızca
                // başlık (uzunluk, sihirli sayı, sürüm) denetlenir. Başlık
                // tutmazsa yükleme reddedilir ve motor yeniden derlenir.
                val seal = sealOf(engineFile)
                val sealed = engineFile.isFile && seal == prefs.engineFileSeal
                if (stamp == prefs.engineStamp && engineFile.isFile && sealed) {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    val verify = seal != prefs.engineVerifiedSeal
                    // Dosya yerel tarafta okunur: 12 MB'lık bayt dizisi
                    // her soğuk açılışta Java yığınından geçmez. İşaret
                    // yüklemeden önce eşzamanlı yazılır; motor ilk eşleşme ve
                    // kozmetik sorguyu sağ salim yanıtlayınca silinir.
                    engineCacheTrial = true
                    val tMark = android.os.SystemClock.elapsedRealtime()
                    val cached = AdblockEngine.fromCacheFile(engineFile, verify)
                    val tLoad = android.os.SystemClock.elapsedRealtime()
                    if (cached == null) engineCacheTrial = false
                    if (cached != null) {
                        if (verify) prefs.engineVerifiedSeal = seal
                        val tDone = android.os.SystemClock.elapsedRealtime()
                        Log.i(
                            TAG,
                            "motor önbellekten kuruldu: ${engineFile.length() / 1024} KB, " +
                                "doğrulama=$verify, işaret ${tMark - t0} ms, yükleme ${tLoad - tMark} ms, " +
                                "toplam ${tDone - t0} ms"
                        )
                        install(cached, trial = true)
                        releaseFreeMemory()
                        publish(State.READY)
                        // Motor önbellekten geldiğinde yeniden derleme yolu
                        // hiç çalışmaz; hızlı yol tablosu yoksa (sürüm
                        // yükseltmesi) burada bir kez üretilir.
                        ensureHosts(stamp)
                        maybeAutoUpdate()
                        return@execute
                    }
                    Log.w(TAG, "Önbellek okunamadı ya da doğrulanamadı, listeler yeniden derleniyor")
                    dropEngineCache()
                } else if (engineFile.isFile && !sealed) {
                    Log.w(TAG, "Motor önbelleği damgası tutmuyor; listelerden yeniden derlenecek")
                }
                // Aynı girdiyle başlayan son derleme bitmeden süreç öldü.
                // Nedeni iki türlü olabilir: derlemenin kendisi süreci
                // çökertti (OOM) ya da kullanıcı/sistem süreci kapattı
                // (zorla durdur, güncelleme). İlkinde her açılışta yeniden
                // denemek çöküş döngüsü olurdu; ikincisinde vazgeçmek motoru
                // kalıcı olarak FAILED bırakırdı. Bu yüzden başarısız
                // denemeler sayılır: kullanıcı kaynaklı kapanışlar sayılmaz,
                // üst sınıra gelince vazgeçilir ve [BUILD_RETRY_AFTER_MS]
                // sonra bir kez daha denenir. Liste seçimi ya da içeriği
                // değişince (damga değişir) ya da kullanıcı elle güncelleyince
                // sayaç sıfırdan başlar.
                var carry = 0
                if (prefs.pendingBuildStamp == stamp) {
                    carry = failedBuildAttempts()
                    if (carry >= MAX_BUILD_ATTEMPTS &&
                        System.currentTimeMillis() - prefs.pendingBuildTime > BUILD_RETRY_AFTER_MS
                    ) {
                        Log.w(TAG, "Bekleme süresi doldu; derleme bir kez daha denenecek")
                        carry = MAX_BUILD_ATTEMPTS - 1
                    }
                    if (carry >= MAX_BUILD_ATTEMPTS) {
                        Log.w(TAG, "Önceki derleme $carry kez tamamlanamadı; otomatik yeniden deneme atlandı")
                        // Hızlı yol tablosu yine engeller. Eski damgalı ama
                        // sağlam bir motor önbelleği varsa hiç motor
                        // olmamasından iyidir (liste güncellemesinden önceki
                        // sürüm); yoksa FAILED.
                        buildHosts(ruleSources())
                        if (loadStaleEngine()) {
                            publish(State.READY)
                        } else {
                            publish(State.FAILED)
                        }
                        return@execute
                    }
                }
                if (!rebuildFromDisk(stamp, carry)) {
                    // Hiç liste yok: ilk çalıştırma. İndirip derle.
                    refreshNow(force = true)
                } else {
                    maybeAutoUpdate()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Motor kurulamadı", t)
                publish(State.FAILED)
            }
        }
    }

    /** Listeleri indirir ve motoru yeniden derler. */
    fun refresh(onDone: ((Boolean) -> Unit)? = null) {
        io.execute {
            val ok = try {
                refreshNow(force = true)
            } catch (t: Throwable) {
                Log.e(TAG, "Güncelleme başarısız", t)
                false
            }
            onDone?.let { cb -> main.post { cb(ok) } }
        }
    }

    /** Ayar değişikliğinden sonra indirmeden yeniden derler. */
    fun rebuild(onDone: ((Boolean) -> Unit)? = null) {
        io.execute {
            try {
                rebuildFromDisk(currentStamp())
            } catch (t: Throwable) {
                Log.e(TAG, "Yeniden derleme başarısız", t)
            }
            // Dönüş değeri değil durum: indirilmiş liste yokken de motor kurulur.
            onDone?.let { cb -> main.post { cb(state == State.READY) } }
        }
    }

    /**
     * [text] içinde motorun kabul etmediği satırlar (1'den başlar). Denetim
     * yapılamıyorsa boş döner. Arka plan iş parçacığında çağrılmalı.
     */
    fun invalidLines(text: String): IntArray = try {
        if (NativeAdblock.available) NativeAdblock.nativeInvalidLines(text) ?: IntArray(0) else IntArray(0)
    } catch (_: UnsatisfiedLinkError) {
        IntArray(0) // Eski .so
    }

    // ------------------------------------------------------------------ iç işleyiş

    private fun maybeAutoUpdate() {
        val now = System.currentTimeMillis()
        // Çevrimdışıyken `lastListUpdate` ilerlemez; yine de her açılışta ağ
        // denenmesin diye son denemeden bu yana RETRY_INTERVAL_MS beklenir.
        if (now - prefs.lastListUpdate > UPDATE_INTERVAL_MS &&
            now - prefs.lastListAttempt > RETRY_INTERVAL_MS
        ) {
            // Megabaytlarca indirme ve olası yeniden derleme, kullanıcının
            // açılıştaki ilk sayfasıyla ağ ve işlemci için yarışmasın.
            main.postDelayed({
                io.execute {
                    try {
                        refreshNow(force = false)
                    } catch (t: Throwable) {
                        Log.w(TAG, "Otomatik güncelleme atlandı: ${t.message}")
                    }
                }
            }, AUTO_UPDATE_DELAY_MS)
        }
    }

    private fun refreshNow(force: Boolean): Boolean {
        publish(State.LOADING)
        filtersDir.mkdirs()
        val stampBefore = currentStamp()
        prefs.lastListAttempt = System.currentTimeMillis()
        var downloaded = 0
        for (id in prefs.enabledLists) {
            val list = FilterLists.byId(id) ?: continue
            val target = File(filtersDir, "$id.txt")
            if (!force && target.isFile &&
                System.currentTimeMillis() - target.lastModified() < UPDATE_INTERVAL_MS
            ) continue
            try {
                if (download(list.url, target) != Download.FAILED) downloaded++
            } catch (t: Throwable) {
                Log.w(TAG, "${list.id} indirilemedi: ${t.message}")
            }
        }
        for (url in prefs.customFilterUrls) {
            if (url.isBlank()) continue
            val id = "custom_" + url.hashCode().toUInt().toString(16)
            val target = File(filtersDir, "$id.txt")
            if (!force && target.isFile &&
                System.currentTimeMillis() - target.lastModified() < UPDATE_INTERVAL_MS
            ) continue
            try {
                if (download(url, target) != Download.FAILED) downloaded++
            } catch (t: Throwable) {
                Log.w(TAG, "Özel liste $url indirilemedi: ${t.message}")
            }
        }
        if (downloaded > 0) prefs.lastListUpdate = System.currentTimeMillis()
        // Hiçbir dosya değişmediyse (çevrimdışı, ya da sunucu aynı içeriği
        // verdi) motor zaten güncel: 55-178 MB'lık tam derleme boşuna olur.
        val stampAfter = currentStamp()
        if (stampAfter == stampBefore && stampAfter == prefs.engineStamp &&
            engineFile.isFile && engine.isValid() && !engine.poisoned
        ) {
            publish(State.READY)
            return true
        }
        return rebuildFromDisk(stampAfter)
    }

    /**
     * Motoru diskteki listelerden derler.
     * @param carriedFailures aynı damgayla daha önce ölen derleme sayısı ([start])
     * @return kullanılabilir bir motor kurulduysa true
     */
    private fun rebuildFromDisk(stamp: String, carriedFailures: Int = 0): Boolean {
        val sources = ruleSources()
        // Hızlı yol motordan önce üretilir: derleme uzun sürerken de
        // engelleme çalışsın.
        buildHosts(sources)

        // Süreç derleme sırasında ölürse işaret kalır; [start] onu görüp
        // deneme sayısına göre yeniden dener ya da vazgeçer. Süreç yaşadığı
        // sürece (istisna dahil) işaret kaldırılır. İşaret, deneme sayısı ve
        // pid tek eşzamanlı yazımla kaydedilir; doğrulama işareti de burada
        // boşaltılır (dosya yeniden yazılmadan önce).
        prefs.beginEngineBuild(stamp, carriedFailures + 1, Process.myPid(), System.currentTimeMillis())
        try {
            val built = AdblockEngine.fromFiles(sources.paths, sources.extra)
            if (built == null) {
                publish(State.FAILED)
                return false
            }

            // Serileştirme kurulumdan ÖNCE yapılmalı: [install] tutamacın sahipliğini
            // çalışan motora devreder ve [built] geçersiz hale gelir.
            // Derlenmiş motoru sakla: sonraki açılış saniyeler yerine milisaniye sürer.
            // Yazamazsak damga temizlenir; aksi halde açılışta bayat önbellek
            // güncel sanılıp yüklenirdi.
            // (Doğrulama işareti derleme başında [Prefs.beginEngineBuild] ile
            // boşaltıldı; yazım yarıda kalırsa açılışta yeni dosya tam
            // özetle sınanır.)
            val saved = try {
                built.serializeTo(engineFile)
            } catch (t: Throwable) {
                Log.w(TAG, "Motor önbelleğe yazılamadı: ${t.message}")
                false
            }
            val seal = if (saved) sealOf(engineFile) else ""

            // Önbellek yazıldıysa motor ondan, eşlenmiş dosyadan yeniden
            // kurulur ve derlenen kopya bırakılır. Yoksa derlemenin yapıldığı
            // oturum boyunca motor 12 MB'lık kendi kopyasını ve derlemeden
            // kalan parçalanmayı taşıyordu (SM-T320: native heap 56 MB;
            // yeniden açılışta 15 MB). Liste güncellemesi 3 günde bir ve her
            // liste ayarı değişikliğinde bu yoldan geçiliyor.
            // Yeni yazılan dosya burada tam özetle doğrulanır; geçerse sonraki
            // açılışlar özeti atlayabilir.
            val mapped = if (saved) AdblockEngine.fromCacheFile(engineFile, verify = true) else null

            // Damga, dosya damgası, doğrulama işareti ve bekleyen derleme
            // işareti TEK eşzamanlı yazımla kalıcı olur ve bu, `engine.bin`
            // atomik olarak yerine konduktan (yerel taraf: geçici dosya +
            // fsync + rename) SONRA yapılır. Her kesinti anında durum
            // tutarlıdır:
            //  - yeniden adlandırmadan önce: eski dosya + eski damga/mühür
            //    geçerli, işaret duruyor (eski motor yedek olarak yüklenebilir);
            //  - yeniden adlandırma ile bu yazım arası: dosya mührü tutmaz,
            //    açılışta bir kez yeniden derlenir (kalıcı FAILED olmaz);
            //  - bu yazımdan sonra: yeni üçlü geçerli, işaret yok.
            // Eskiden damgalar `apply()` ile eşzamansız yazılıyordu; süreç
            // öldürülürse kayboluyor ve işaret tek başına kalıyordu.
            // Yazamazsak damga temizlenir; aksi halde bayat önbellek
            // güncel sanılıp yüklenirdi.
            prefs.finishEngineBuild(
                stamp = if (saved) stamp else "",
                fileSeal = seal,
                verifiedSeal = if (mapped != null) seal else ""
            )
            if (mapped != null) {
                built.close()
                install(mapped)
            } else {
                install(built)
            }
            publish(State.READY)
            return sources.used > 0
        } finally {
            // Başarıda işaret [Prefs.finishEngineBuild] ile zaten silindi;
            // burası yalnızca başarısızlık / istisna yolu içindir (okuma
            // bellekten, ek yazım yok).
            if (prefs.pendingBuildStamp.isNotEmpty()) prefs.clearPendingBuild()
            // Derlemenin geçici yapıları ve (varsa) eski motor serbest
            // bırakıldı; ayırıcı o sayfaları kendiliğinden geri vermiyor.
            releaseFreeMemory()
        }
    }

    /**
     * Yerel ayırıcının elindeki boş sayfaları sisteme iade eder. Derleme ve
     * önbellekten kurulum sonrasında, bir de sistem bellek istediğinde çağrılır.
     */
    fun releaseFreeMemory() {
        if (!NativeAdblock.available) return
        try {
            NativeAdblock.nativeReleaseFreeMemory()
        } catch (_: Throwable) {
            // Eski .so: sembol yok, iade atlanır.
        }
    }

    /**
     * Motorun girdisi: diskteki liste dosyalarının yolları ve küçük ek metin
     * (paket içi başlangıç listesi, kullanıcının elle yazdığı kurallar).
     *
     * Liste metinleri burada okunmaz; yerel taraf dosyaları kendisi okur.
     * Eskiden ~8 MB'lık metin Java yığınında birkaç kez çoğalıyordu.
     */
    private class RuleSources(val paths: Array<String>, val extra: String, val used: Int)

    private fun ruleSources(): RuleSources {
        val paths = ArrayList<String>()
        for (id in prefs.enabledLists) {
            val f = File(filtersDir, "$id.txt")
            if (f.isFile) paths.add(f.absolutePath)
        }
        for (url in prefs.customFilterUrls) {
            val id = "custom_" + url.hashCode().toUInt().toString(16)
            val f = File(filtersDir, "$id.txt")
            if (f.isFile) paths.add(f.absolutePath)
        }
        val extra = StringBuilder()
        // Paket içindeki başlangıç listesi (2,5 KB): ilk açılışta ağ beklenmeden korur.
        if (paths.isEmpty()) {
            extra.append(app.assets.open(BUNDLED_LIST).bufferedReader().use { it.readText() })
        }
        prefs.activeCustomRules.takeIf { it.isNotBlank() }?.let { extra.append('\n').append(it) }
        return RuleSources(paths.toTypedArray(), extra.toString(), paths.size)
    }

    /**
     * Hızlı yol tablosu yoksa listelerden bir kez üretir. Motor zaten
     * kurulmuş olduğu için aceleye gerek yok; sıradaki işlerin arkasına
     * konur.
     */
    private fun ensureHosts(stamp: String) {
        if (hosts.size > 0 || stamp != prefs.engineStamp) return
        io.execute {
            try {
                val t0 = android.os.SystemClock.elapsedRealtime()
                buildHosts(ruleSources())
                Log.i(
                    TAG,
                    "hızlı yol listelerden üretildi: ${hosts.size} ana bilgisayar, " +
                        "${android.os.SystemClock.elapsedRealtime() - t0} ms"
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Hızlı yol üretilemedi: ${t.message}")
            }
        }
    }

    /**
     * Hızlı yol tablosunu diskten kurar. Damga tutmuyorsa hiçbir şey
     * yapılmaz: tablo birazdan [rebuildFromDisk] içinde yeniden üretilecek.
     */
    private fun loadHostsCache(stamp: String) {
        if (stamp != prefs.engineStamp || !hostsFile.isFile) return
        try {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val table = HostBlocklist.fromBytes(hostsFile.readBytes())
            hosts = table
            Log.i(
                TAG,
                "hızlı yol kuruldu: ${table.size} ana bilgisayar, " +
                    "${android.os.SystemClock.elapsedRealtime() - t0} ms"
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Hızlı yol okunamadı: ${t.message}")
        }
    }

    /** Hızlı yol tablosunu listelerden üretip diske yazar, sonra diskten kurar. */
    private fun buildHosts(sources: RuleSources) {
        val ok = try {
            NativeAdblock.available &&
                NativeAdblock.nativeHostsToFile(sources.paths, sources.extra, hostsFile.absolutePath)
        } catch (t: Throwable) {
            Log.w(TAG, "Hızlı yol üretilemedi: ${t.message}")
            false
        }
        if (!ok) return
        try {
            // ~700 KB; arama tablosu zaten Java tarafında tutuluyor.
            hosts = HostBlocklist.fromBytes(hostsFile.readBytes())
        } catch (t: Throwable) {
            Log.w(TAG, "Hızlı yol okunamadı: ${t.message}")
        }
    }

    private fun install(built: AdblockEngine, trial: Boolean = false) {
        val current = engine
        val live = if (current.isValid()) {
            current.swap(built)
            current
        } else {
            built.also { engine = it }
        }
        live.onPoisoned = { onEnginePoisoned() }
        live.onProven = if (trial) {
            { engineCacheTrial = false }
        } else null
        if (!trial && engineCacheTrial) engineCacheTrial = false
        // Eski motorun kararları artık geçerli olmayabilir.
        decisions.clear()
    }

    /**
     * API 30+: sürecin son ölümü yerel bir çöküş müydü. Daha eskilerde (ya
     * da kayıt yoksa) `null`: yalnızca işarete güvenilir. Ön planda bir
     * zorla durdurma ya da bellek yüzünden öldürülme önbelleği boş yere
     * sildirmesin; tam derleme zayıf cihazda pahalı.
     */
    private fun lastExitWasNativeCrash(): Boolean? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
        return try {
            val am = app.getSystemService(android.app.ActivityManager::class.java) ?: return null
            val last = am.getHistoricalProcessExitReasons(app.packageName, 0, 1).firstOrNull()
                ?: return null
            last.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Yarıda kalan derlemenin gerçekten başarısız sayılan deneme sayısı.
     * Derlemeyi yürüten sürecin çıkış nedeni (API 30+) kullanıcı ya da sistem
     * kaynaklı bir kapatma ise ([isDeliberateExit]) o deneme sayılmaz: motor
     * bu yüzden kalıcı FAILED kalmamalı. Neden bilinmiyorsa (eski Android,
     * kayıt silinmiş, bellek yüzünden öldürülme) deneme sayılır.
     */
    private fun failedBuildAttempts(): Int {
        val attempts = prefs.pendingBuildAttempts.coerceAtLeast(1)
        val reason = exitReasonOf(prefs.pendingBuildPid)
        val deliberate = reason != null && isDeliberateExit(reason)
        Log.i(TAG, "Yarım kalan derleme: deneme=$attempts, çıkış nedeni=$reason, kasıtlı=$deliberate")
        return if (deliberate) attempts - 1 else attempts
    }

    /** API 30+: [pid]'li sürecin çıkış nedeni (`ApplicationExitInfo.REASON_*`); bilinmiyorsa null. */
    private fun exitReasonOf(pid: Int): Int? {
        if (android.os.Build.VERSION.SDK_INT < 30 || pid <= 0) return null
        return try {
            val am = app.getSystemService(android.app.ActivityManager::class.java) ?: return null
            am.getHistoricalProcessExitReasons(app.packageName, pid, 1).firstOrNull()?.reason
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Kullanıcının ya da sistemin bilerek kapattığı süreçler: zorla durdurma /
     * kaydırarak kapatma, kullanıcı durdurma, izin değişikliği, paket
     * güncellemesi / durum değişikliği. Çöküş (CRASH, CRASH_NATIVE), ANR,
     * SIGNALED ve LOW_MEMORY bilerek dışarıda: derlemenin kendisi bellek
     * tüketip öldürülmüş olabilir.
     */
    private fun isDeliberateExit(reason: Int): Boolean = when (reason) {
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED,
        android.app.ApplicationExitInfo.REASON_USER_STOPPED,
        android.app.ApplicationExitInfo.REASON_PERMISSION_CHANGE,
        REASON_PACKAGE_UPDATED, REASON_PACKAGE_STATE_CHANGE -> true
        else -> false
    }

    /**
     * Anahtardaki damga artık güncel listelerle eşleşmese de diskte sağlam
     * (mührü tutan, doğrulanabilen) bir `engine.bin` varsa onu kurar. Derleme
     * vazgeçildiğinde bir önceki liste sürümünün motoru, hiç motor olmamasından
     * iyidir. Kurulan motor önbellekli motorlar gibi deneme işaretiyle
     * korunur; yüklenemezse önbellek silinir.
     * @return motor kurulduysa true
     */
    private fun loadStaleEngine(): Boolean {
        if (prefs.engineStamp.isEmpty() || !engineFile.isFile) return false
        val seal = sealOf(engineFile)
        if (seal != prefs.engineFileSeal) return false
        return try {
            val verify = seal != prefs.engineVerifiedSeal
            engineCacheTrial = true
            val cached = AdblockEngine.fromCacheFile(engineFile, verify)
            if (cached == null) {
                dropEngineCache()
                return false
            }
            if (verify) prefs.engineVerifiedSeal = seal
            install(cached, trial = true)
            releaseFreeMemory()
            Log.i(TAG, "derleme vazgeçildi; eski damgalı sağlam motor kuruldu: ${engineFile.length() / 1024} KB")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Eski motor kurulamadı: ${t.message}")
            engineCacheTrial = false
            false
        }
    }

    /** Önbellek dosyasını ve ona bağlı damgaları siler. */
    private fun dropEngineCache() {
        engineFile.delete()
        prefs.engineStamp = ""
        prefs.engineFileSeal = ""
        prefs.engineVerifiedSeal = ""
        engineCacheTrial = false
    }

    /**
     * Yerel tarafta bir panik yakalandı ve motor zehirlendi (bozuk veri).
     * Okuma kilidi tutan bir sorgu iş parçacığından gelir; asıl iş arka
     * planda yapılır. Yeniden derleme bitene dek zehirli motor hiçbir şey
     * engellemez, hızlı yol tablosu engellemeye devam eder.
     */
    private fun onEnginePoisoned() {
        Log.e(TAG, "Motor yerel bir panikle zehirlendi; önbellek siliniyor, yeniden derlenecek")
        decisions.clear()
        io.execute {
            try {
                dropEngineCache()
                rebuildFromDisk(currentStamp())
            } catch (t: Throwable) {
                Log.e(TAG, "Zehirlenen motor yeniden derlenemedi", t)
                publish(State.FAILED)
            }
        }
    }

    /**
     * Listeyi indirip [target]'a yazar. Gövde satır satır doğrudan dosyaya
     * akar; eskiden önce tamamı String'e okunuyor, `!#include` varsa bir de
     * iki kat kapasiteli `StringBuilder`'a kopyalanıyordu (en büyük liste
     * için Java yığınında ~10 MB). Önce geçici dosyaya yazılır; indirme
     * yarıda kalır ya da liste anlamsız derecede kısaysa eski dosya korunur.
     *
     * İçerik eskisiyle aynıysa dosya yerinde bırakılır: `renameTo` değiştirilme
     * zamanını yeniler, damga değişir ve motor boş yere baştan derlenirdi.
     */
    private fun download(url: String, target: File): Download {
        val tmp = File(target.path + ".part")
        try {
            tmp.bufferedWriter().use { out -> fetchInto(url, out, 0) }
            if (tmp.length() <= MIN_LIST_BYTES) return Download.FAILED
            if (target.isFile && sameContent(tmp, target)) return Download.UNCHANGED
            return if (tmp.renameTo(target)) Download.REPLACED else Download.FAILED
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private enum class Download { FAILED, UNCHANGED, REPLACED }

    private fun sameContent(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        a.inputStream().buffered(64 * 1024).use { x ->
            b.inputStream().buffered(64 * 1024).use { y ->
                val bx = ByteArray(32 * 1024)
                val by = ByteArray(32 * 1024)
                while (true) {
                    val n = x.read(bx)
                    if (n < 0) return true
                    var got = 0
                    while (got < n) {
                        val m = y.read(by, got, n - got)
                        if (m < 0) return false
                        got += m
                    }
                    for (i in 0 until n) if (bx[i] != by[i]) return false
                }
            }
        }
    }

    /**
     * `!#include <dosya>` yönergelerini çözerek listeyi [out]'a yazar.
     * uBlock Origin'in ana listesi içeriğinin çoğunu bu şekilde parçalara
     * ayırdığı için, çözülmezse listenin neredeyse tamamı kaybolur.
     */
    private fun fetchInto(url: String, out: java.io.Writer, depth: Int) {
        val base = url.substringBeforeLast('/', "")
        httpGet(url) { reader ->
            reader.lineSequence().forEach { line ->
                if (line.startsWith("!#include ") && depth < MAX_INCLUDE_DEPTH) {
                    val rel = line.removePrefix("!#include ").trim()
                    if (rel.isEmpty() || rel.contains("..") || base.isEmpty()) return@forEach
                    try {
                        fetchInto("$base/$rel", out, depth + 1)
                    } catch (t: Throwable) {
                        Log.w(TAG, "include alınamadı: $rel (${t.message})")
                    }
                } else {
                    out.write(line)
                    out.write('\n'.code)
                }
            }
        }
    }

    private fun httpGet(url: String, body: (java.io.BufferedReader) -> Unit) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("Accept-Encoding", "gzip")
        conn.setRequestProperty("User-Agent", "Orbit-Browser")
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            val raw = conn.inputStream
            val stream = if (conn.contentEncoding?.contains("gzip", true) == true) {
                GZIPInputStream(raw)
            } else raw
            stream.bufferedReader().use(body)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Dosyayı hiç okumaz: yalnızca `stat` alanları (boyut, değiştirilme
     * zamanı). Önbellek dosyasının bütünlük denetimi bu damgayla yapılır.
     */
    private fun sealOf(file: File): String = "${file.length()}@${file.lastModified()}"

    /** Motorun hangi girdiden derlendiğini özetler; değişirse önbellek geçersizdir. */
    private fun currentStamp(): String {
        val sb = StringBuilder(ENGINE_FORMAT)
        for (id in prefs.enabledLists.sorted()) {
            val f = File(filtersDir, "$id.txt")
            sb.append('|').append(id).append(':').append(f.length()).append('@').append(f.lastModified())
        }
        for (url in prefs.customFilterUrls.sorted()) {
            val id = "custom_" + url.hashCode().toUInt().toString(16)
            val f = File(filtersDir, "$id.txt")
            sb.append('|').append(id).append(':').append(f.length()).append('@').append(f.lastModified())
        }
        sb.append("|customRules:").append(prefs.activeCustomRules.hashCode())
        return sb.toString()
    }

    companion object {
        private const val TAG = "Adblock"

        /** Ana iş parçacığından düşük öncelikli, tek iş parçacıklı havuz. */
        private fun background(name: String, priority: Int) =
            Executors.newSingleThreadExecutor { r ->
                Thread({
                    Process.setThreadPriority(priority)
                    r.run()
                }, name).apply { isDaemon = true }
            }

        /**
         * Serileştirme biçimi değişirse artırılır; eski önbellekleri geçersiz kılar.
         * v2: adblock 0.13 (FlatBuffers); 0.10'un `engine.bin`'i okunamaz.
         * v3: adblock 0.13.6 — veri biçimi 8 → 9 (`$to=` kovaları). Eski
         *     dosya zaten reddedilirdi; damga değişince 11 MB boşuna okunup
         *     çözülmeye çalışılmaz, motor doğrudan bir kez yeniden derlenir.
         * v4: dosyanın başında 3 bayt dolgu; motor dosyayı kopyalamadan
         *     eşleyerek kullanır (bkz. lib.rs `nativeFromCacheFile`).
         * v5: 3 bayt dolgu yerine 19 baytlık Orbit başlığı (uzunluk +
         *     xxHash32); bozuk ya da kısalmış dosya yüklemede reddedilir.
         * v6: adblock 0.13.11 — veri biçimi 9 → 10 (DAT başlığı 29 → 32
         *     bayt); Orbit başlığı da hizalama için 19 → 24 bayt. Eski dosya
         *     zaten reddedilirdi; ayrıca eski sürüm sınıf/id dizini büyürken
         *     bazı genel gizleme kurallarını kaybediyordu, yeniden derlemeyle
         *     geri gelirler.
         * v7: adblock 0.14.0 — veri biçimi 10 → 11 (alan adları özet yerine
         *     metin olarak saklanır, `$popup` kuralları artık derlenir).
         * v8: hızlı yol tablosunun özeti düzeltildi (hosts.rs `hash`).
         */
        private const val ENGINE_FORMAT = "v8"

        private const val BUNDLED_LIST = "default_filters.txt"
        private const val UPDATE_INTERVAL_MS = 3L * 24 * 60 * 60 * 1000
        private const val AUTO_UPDATE_DELAY_MS = 30_000L
        private const val RETRY_INTERVAL_MS = 6L * 60 * 60 * 1000
        private const val MIN_LIST_BYTES = 256

        /**
         * Aynı girdiyle tamamlanamayan derleme bu sayıya ulaşınca açılışta
         * otomatik yeniden denenmez (OOM çöküş döngüsü koruması).
         */
        private const val MAX_BUILD_ATTEMPTS = 2

        /** Vazgeçilmiş derleme bu süre sonra bir kez daha denenir. */
        private const val BUILD_RETRY_AFTER_MS = 24L * 60 * 60 * 1000

        /** `ApplicationExitInfo.REASON_PACKAGE_UPDATED` / `_PACKAGE_STATE_CHANGE` (API 34); sabit, çünkü minSdk düşük. */
        private const val REASON_PACKAGE_UPDATED = 14
        private const val REASON_PACKAGE_STATE_CHANGE = 15

        /** Bir liste kendi içinde başka listeleri çağırabilir; döngüye karşı sınır. */
        private const val MAX_INCLUDE_DEPTH = 3

        @Volatile
        private var instance: AdblockService? = null

        fun get(context: Context): AdblockService =
            instance ?: synchronized(this) {
                instance ?: AdblockService(context).also { instance = it }
            }
    }
}
