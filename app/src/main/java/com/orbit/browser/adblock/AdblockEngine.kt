package com.orbit.browser.adblock

import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Yerel motor tutamacının güvenli sarmalayıcısı.
 *
 * `shouldInterceptRequest` birden çok iş parçacığından çağrılırken listeler
 * arka planda yenilenebiliyor; okuma kilidi, sorgu sürerken eski tutamacın
 * serbest bırakılmasını (use-after-free) engeller.
 */
class AdblockEngine private constructor(@Volatile private var handle: Long) {

    private val lock = ReentrantReadWriteLock()

    /**
     * Yerel tarafta bir panik yakalandı (bozuk motor verisi). Motor bundan
     * sonra hiçbir şey engellemez; [onPoisoned] bir kez çağrılır ve sahibi
     * motoru bırakıp yeniden derler. Geri çağrı okuma kilidi tutulurken
     * gelir: içinde [close]/[swap] çağrılmamalı, işi başka iş parçacığına
     * aktarmalı.
     */
    @Volatile
    var poisoned = false
        private set

    @Volatile
    var onPoisoned: (() -> Unit)? = null

    /**
     * Önbellekten kurulan motorun deneme süresi: ilk başarılı eşleşme ve
     * ilk başarılı kozmetik sorgudan sonra bir kez çağrılır (bkz.
     * `AdblockService.engineCacheTrial`, `engine.trial` dosyası).
     */
    @Volatile
    var onProven: (() -> Unit)? = null
    private val proven = java.util.concurrent.atomic.AtomicInteger(0)

    private fun markPoisoned() {
        if (poisoned) return
        poisoned = true
        onPoisoned?.let { cb -> onPoisoned = null; cb() }
    }

    private fun markProven(bit: Int) {
        if (onProven == null) return
        // `getAndUpdate` API 24+ (minSdk 21: API 23'te NoClassDefFoundError
        // ile çöküyordu); elle CAS döngüsü.
        var prev: Int
        do {
            prev = proven.get()
        } while (!proven.compareAndSet(prev, prev or bit))
        if (prev or bit == PROVEN_ALL) {
            onProven?.let { cb -> onProven = null; cb() }
        }
    }

    /** Yerel çağrı sonuç vermediyse nedeni zehirlenme mi. */
    private fun checkPoisoned(h: Long) {
        val p = try {
            NativeAdblock.nativeIsPoisoned(h)
        } catch (_: Throwable) {
            false
        }
        if (p) markPoisoned()
    }

    /**
     * Eşlenen motor dosyasının sayfalarını eşzamanlı olarak belleğe getirir
     * (motor kurulmadan önce, `io` iş parçacığında). Aksi
     * halde ilk sorgular sayfaları tek tek diskten çeker ve yerel tarafın
     * global kilidini tutarken bunu yaptıkları için paralel gelen tüm
     * `shouldInterceptRequest` çağrıları onların disk beklemesi kadar uyur
     * (cihazda çağrı toplamı ~8 kat düştü; arka planda ısıtma daha zayıf ve
     * gürültülüydü). Bedeli: motor 0,4-0,9 sn geç hazır, ~12 MB paylaşımlı,
     * temiz dosya sayfası RSS'te.
     */
    private fun warm() = lock.read {
        val h = handle
        if (h == 0L) return@read
        try {
            NativeAdblock.nativeWarm(h)
        } catch (_: UnsatisfiedLinkError) {
            // Eski .so: sembol yok, ısıtma atlanır.
        }
    }

    fun isValid(): Boolean = lock.read { handle != 0L }

    /** İstek başına bakılır, bu yüzden kilitsiz: motor şu an karar verebiliyor mu. */
    val ready: Boolean get() = handle != 0L && !poisoned

    /**
     * @return [NativeAdblock] bit maskesi; motor yoksa 0.
     */
    fun match(url: String, sourceUrl: String, requestType: String, method: String): Int = lock.read {
        val h = handle
        if (h == 0L || poisoned) return@read 0
        val r = NativeAdblock.nativeMatch(h, url, sourceUrl, requestType, method)
        if (r and NativeAdblock.POISONED != 0) {
            markPoisoned()
            0
        } else {
            markProven(PROVEN_MATCH)
            r
        }
    }

    /** `$important` kuralı istisnaları geçersiz kılar (motorun `should_block` mantığı). */
    fun blocks(url: String, sourceUrl: String, requestType: String, method: String = "GET"): Boolean {
        val r = match(url, sourceUrl, requestType, method)
        if (r and NativeAdblock.IMPORTANT != 0) return true
        return r and NativeAdblock.MATCHED != 0 && r and NativeAdblock.EXCEPTION == 0
    }

    fun cosmetic(url: String): CosmeticResult? = lock.read {
        val h = handle
        if (h == 0L || poisoned) return@read null
        val a = NativeAdblock.nativeCosmetic(h, url)
        if (a == null) {
            checkPoisoned(h)
            return@read null
        }
        markProven(PROVEN_COSMETIC)
        CosmeticResult(
            css = a.getOrElse(NativeAdblock.COS_CSS) { "" },
            script = a.getOrElse(NativeAdblock.COS_SCRIPT) { "" },
            proceduralJson = a.getOrElse(NativeAdblock.COS_PROCEDURAL) { "[]" },
            genericHide = a.getOrElse(NativeAdblock.COS_GENERICHIDE) { "0" } == "1",
            exceptions = a.getOrElse(NativeAdblock.COS_EXCEPTIONS) { "" }
        )
    }

    /** DOM'da gerçekten bulunan sınıf/kimliklere karşılık gelen genel seçiciler. */
    fun classIdCss(
        classes: Array<String>,
        ids: Array<String>,
        exceptions: Array<String>
    ): String = lock.read {
        val h = handle
        if (h == 0L || poisoned) return@read ""
        val a = NativeAdblock.nativeClassIdCss(h, classes, ids, exceptions)
        if (a == null) checkPoisoned(h)
        a?.firstOrNull() ?: ""
    }

    /** Motoru doğrudan dosyaya serileştirir; bayt dizisi Java yığınına girmez. */
    fun serializeTo(file: java.io.File): Boolean = lock.read {
        val h = handle
        h != 0L && NativeAdblock.nativeSerializeToFile(h, file.absolutePath)
    }

    /**
     * Yeni derlenmiş motoru devreye alır ve eskisini serbest bırakır.
     *
     * [other] tutamacını devralır; çağrıdan sonra [other] geçersizdir. Bu
     * yüzden [serializeTo] gibi işlemler swap'tan önce yapılmalıdır.
     */
    fun swap(other: AdblockEngine) {
        val incoming = other.detach()
        if (incoming == 0L) return
        lock.write {
            val old = handle
            handle = incoming
            // Yeni motorun durumu temiz başlar; geri çağrıları sahibi
            // (AdblockService.install) yeniden kurar.
            poisoned = false
            proven.set(0)
            onPoisoned = null
            onProven = null
            if (old != 0L) NativeAdblock.nativeFree(old)
        }
    }

    private fun detach(): Long = lock.write {
        val h = handle
        handle = 0L
        h
    }

    fun close() {
        lock.write {
            if (handle != 0L) {
                NativeAdblock.nativeFree(handle)
                handle = 0L
            }
        }
    }

    /** uBlock Origin scriptlet paketini yükler; motor kurulurken bir kez çağrılır. */
    fun loadResources(json: String): Boolean = lock.write {
        val h = handle
        h != 0L && NativeAdblock.nativeLoadResources(h, json)
    }

    data class CosmeticResult(
        val css: String,
        val script: String,
        val proceduralJson: String,
        val genericHide: Boolean,
        /** Sayfada gizlenmemesi gereken seçiciler, satır başına bir tane. */
        val exceptions: String
    )

    companion object {
        private const val PROVEN_MATCH = 1
        private const val PROVEN_COSMETIC = 2
        private const val PROVEN_ALL = PROVEN_MATCH or PROVEN_COSMETIC

        /** Motorsuz (her şeye izin veren) örnek. */
        fun empty() = AdblockEngine(0L)

        fun fromFiles(paths: Array<String>, extra: String): AdblockEngine? {
            if (!NativeAdblock.available) return null
            val h = NativeAdblock.nativeNewFromFiles(paths, extra, true)
            return if (h == 0L) null else AdblockEngine(h)
        }

        /**
         * [verify] doğruysa dosyanın tam özeti sınanır; yanlışsa yalnızca
         * başlık (uzunluk dahil) denetlenir. Bkz. lib.rs `cache::load`.
         */
        fun fromCacheFile(file: java.io.File, verify: Boolean): AdblockEngine? {
            if (!NativeAdblock.available) return null
            val h = NativeAdblock.nativeFromCacheFile(file.absolutePath, verify)
            if (h == 0L) return null
            return AdblockEngine(h).also { it.warm() }
        }
    }
}
