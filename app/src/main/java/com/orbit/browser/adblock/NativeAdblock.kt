package com.orbit.browser.adblock

/**
 * `libadblock_jni.so` içindeki Brave adblock motoruna açılan JNI yüzeyi.
 * Buradaki imzalar `rust/adblock-jni/src/lib.rs` ile birebir eşleşmek zorunda.
 */
internal object NativeAdblock {

    /** Kütüphane yüklenemezse uygulama çökmemeli; engelleme devre dışı kalır. */
    val available: Boolean = try {
        System.loadLibrary("adblock_jni")
        true
    } catch (t: Throwable) {
        false
    }

    // nativeMatch bit maskesi — lib.rs'teki sabitlerle aynı.
    const val MATCHED = 1
    const val EXCEPTION = 1 shl 1
    const val IMPORTANT = 1 shl 2
    const val REDIRECT = 1 shl 3
    /** Motor bir Rust paniğiyle zehirlendi; sonuç geçersiz (lib.rs `R_POISONED`). */
    const val POISONED = 1 shl 30

    // nativeCosmetic dizi indeksleri
    const val COS_CSS = 0
    const val COS_SCRIPT = 1
    const val COS_PROCEDURAL = 2
    const val COS_GENERICHIDE = 3
    /** Satır başına bir istisna seçici. */
    const val COS_EXCEPTIONS = 4

    // Liste metni ve motor önbelleği Java yığınına girmez: yalnızca dosya
    // yolları geçer, okuma/yazma yerel tarafta yapılır (bkz. lib.rs).
    external fun nativeNewFromFiles(paths: Array<String>, extra: String, optimize: Boolean): Long
    external fun nativeFromCacheFile(path: String, verify: Boolean): Long
    external fun nativeSerializeToFile(handle: Long, path: String): Boolean
    external fun nativeFree(handle: Long)

    /** Bu motora yapılan bir çağrı panikledi mi; öyleyse motor kullanılmamalı. */
    external fun nativeIsPoisoned(handle: Long): Boolean

    /** [method] HTTP yöntemi ("GET", "POST"…); `$method=` kuralları buna bakar. */
    external fun nativeMatch(
        handle: Long,
        url: String,
        sourceUrl: String,
        requestType: String,
        method: String
    ): Int

    external fun nativeCosmetic(handle: Long, url: String): Array<String>?
    external fun nativeClassIdCss(
        handle: Long,
        classes: Array<String>,
        ids: Array<String>,
        exceptions: Array<String>
    ): Array<String>?

    external fun nativeLoadResources(handle: Long, json: String): Boolean

    /**
     * Önbellekten eşlenen motorun sayfalarını belleğe getirir; ilk sorguların
     * disk beklemesini (ve global kilit üzerinden diğerlerini bekletmesini)
     * önler. Bkz. `cache::warm` (lib.rs).
     */
    external fun nativeWarm(handle: Long)

    /** Yerel ayırıcının tuttuğu boş sayfaları sisteme iade eder (`mallopt(M_PURGE)`). */
    external fun nativeReleaseFreeMemory()

    /**
     * Filtre metnindeki saf `||host^` kurallarının sıralı 64 bit özet
     * tablosu (küçük sonlu). Ayrıntı: `rust/adblock-jni/src/hosts.rs`.
     */
    external fun nativeHostsToFile(paths: Array<String>, extra: String, outPath: String): Boolean

    /** Motorun kabul etmediği satırların 1 tabanlı numaraları. */
    external fun nativeInvalidLines(text: String): IntArray?
}
