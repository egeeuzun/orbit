//! Brave'in `adblock` motoru için ince bir JNI köprüsü.
//!
//! Motorun kendisi uBlock Origin filtre sözdizimini (ağ kuralları, kozmetik
//! filtreler, scriptlet ve redirect kaynakları) uygular. Buradaki kod yalnızca
//! Kotlin tarafına güvenli bir yüzey açar ve JNI sınır geçişlerini en aza
//! indirmek için CSS'i Rust tarafında birleştirir.

pub mod hosts;

use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

use adblock::blocker::BlockerResult;
use adblock::engine::RegexDiscardPolicy;
use adblock::lists::{parse_filter, FilterParseError, FilterSet, ParseOptions};
use adblock::request::{Request, RequestError};
use adblock::Engine;
use std::time::Duration;

use jni::objects::{JClass, JObjectArray, JString};
use jni::sys::{jboolean, jint, jintArray, jlong, jobjectArray, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

/// `check_network_request` sonucunun bit maskesi (Kotlin tarafıyla ortak).
const R_MATCHED: jint = 1;
const R_EXCEPTION: jint = 1 << 1;
const R_IMPORTANT: jint = 1 << 2;
const R_REDIRECT: jint = 1 << 3;
/// Motor bir panik yüzünden zehirlendi; sonuç yok sayılmalı ve motor
/// yeniden kurulmalı (bkz. [`guarded`]).
const R_POISONED: jint = 1 << 30;

/// Tek bir CSS bloğuna sığdırılacak azami seçici sayısı. Uzun seçici
/// listeleri zayıf cihazlarda stil çözümlemesini yavaşlattığı için bölünür.
const CSS_CHUNK: usize = 250;

struct Handle {
    engine: Arc<Engine>,
    /// Bu motora yapılan bir çağrı paniklediyse kalıcı olarak `true`.
    /// Zehirli motora bir daha girilmez: bozuk veri üzerinde ikinci bir
    /// panik ya da tanımsız davranış riski alınmaz, Kotlin motoru bırakıp
    /// önbelleği silerek listelerden yeniden derler.
    poisoned: AtomicBool,
    /// Önbellek dosyasından eşlenen motorun eşlemesi (motorla paylaşılır);
    /// [`cache::warm`] bununla sayfaları belleğe getirir. Listelerden
    /// derlenen motorda yok.
    map: Option<Arc<memmap2::Mmap>>,
}

impl Handle {
    fn new(engine: Engine) -> Self {
        // Varsayılan 3 dakikada kullanılmayan derlenmiş ifadeler atılıyor:
        // bir sayfayı okuyup bağlantıya dokunan kullanıcıda hepsi yeni
        // sayfanın ilk isteklerinde, ortak kilit altında baştan derleniyordu.
        engine.set_regex_discard_policy(RegexDiscardPolicy {
            cleanup_interval: Duration::from_secs(60),
            discard_unused_time: Duration::from_secs(20 * 60),
        });
        Handle {
            engine: Arc::new(engine),
            poisoned: AtomicBool::new(false),
            map: None,
        }
    }
}

/// Motor birden çok Java iş parçacığından aynı anda sorgulanıyor. Bu bağ,
/// `single-thread` özelliği (varsayılanlarda açık) yanlışlıkla gelirse
/// derlemeyi durdurur.
const _: fn() = || {
    fn assert_send_sync<T: Send + Sync>() {}
    assert_send_sync::<Engine>();
};

#[inline]
fn as_handle<'a>(ptr: jlong) -> Option<&'a Handle> {
    if ptr == 0 {
        None
    } else {
        unsafe { Some(&*(ptr as *const Handle)) }
    }
}

fn into_ptr(h: Handle) -> jlong {
    Box::into_raw(Box::new(h)) as jlong
}

/// Panikleri JNI sınırının içinde yutar.
///
/// Rust paniği `extern "system"`ten geçemez (geçmeye kalkarsa süreç
/// `abort` ile ölür). Bu yalnızca `panic = "unwind"` ile derlenmiş bir
/// .so'da işe yarar: `panic = "abort"` altında `catch_unwind` hiçbir şey
/// yakalamaz, panik doğrudan `abort()` olur. Eski sürümün bozuk
/// `engine.bin` ile verdiği SIGABRT tam olarak buydu (bkz. Cargo.toml).
fn catch<T>(fallback: T, body: impl FnOnce() -> T) -> T {
    install_panic_hook();
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(body)) {
        Ok(v) => v,
        Err(_) => fallback,
    }
}

/// Motor tutamacı alan giriş noktaları için [`catch`]: panik motoru
/// zehirler, zehirli motora bir daha girilmez ve [`fallback`] döner.
fn guarded<T>(ptr: jlong, fallback: T, body: impl FnOnce(&Handle) -> T) -> T {
    install_panic_hook();
    let h = match as_handle(ptr) {
        Some(h) => h,
        None => return fallback,
    };
    if h.poisoned.load(Ordering::Acquire) {
        return fallback;
    }
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| body(h))) {
        Ok(v) => v,
        Err(_) => {
            h.poisoned.store(true, Ordering::Release);
            fallback
        }
    }
}

#[cfg(target_os = "android")]
#[link(name = "log")]
extern "C" {
    fn __android_log_write(
        prio: std::ffi::c_int,
        tag: *const std::ffi::c_char,
        text: *const std::ffi::c_char,
    ) -> std::ffi::c_int;
}

/// Android'de stderr bir yere gitmez; panik iletisi logcat'e yazılsın.
fn install_panic_hook() {
    static ONCE: std::sync::Once = std::sync::Once::new();
    ONCE.call_once(|| {
        #[cfg(target_os = "android")]
        std::panic::set_hook(Box::new(|info| {
            let msg = format!("Rust panic (yakalandı, motor zehirlendi): {info}").replace('\0', " ");
            if let Ok(text) = std::ffi::CString::new(msg) {
                unsafe {
                    __android_log_write(6, c"AdblockJni".as_ptr(), text.as_ptr());
                }
            }
        }));
    });
}

fn jstr(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(|v| v.into()).unwrap_or_default()
}

/// Seçicileri `a,b,c{display:none!important}` bloklarına böler.
fn selectors_to_css(selectors: &HashSet<String>) -> String {
    if selectors.is_empty() {
        return String::new();
    }
    let mut out = String::with_capacity(selectors.len() * 24);
    for chunk in selectors
        .iter()
        .collect::<Vec<_>>()
        .chunks(CSS_CHUNK)
    {
        let mut first = true;
        for s in chunk {
            if !first {
                out.push(',');
            }
            out.push_str(s);
            first = false;
        }
        out.push_str("{display:none!important}");
    }
    out
}

fn string_array<'l>(env: &mut JNIEnv<'l>, items: &[String]) -> jobjectArray {
    let class = match env.find_class("java/lang/String") {
        Ok(c) => c,
        Err(_) => return std::ptr::null_mut(),
    };
    let empty = match env.new_string("") {
        Ok(s) => s,
        Err(_) => return std::ptr::null_mut(),
    };
    let arr: JObjectArray = match env.new_object_array(items.len() as i32, class, &empty) {
        Ok(a) => a,
        Err(_) => return std::ptr::null_mut(),
    };
    for (i, s) in items.iter().enumerate() {
        if let Ok(js) = env.new_string(s) {
            let _ = env.set_object_array_element(&arr, i as i32, js);
        }
    }
    arr.into_raw()
}

// ---------------------------------------------------------------- yaşam döngüsü
//
// Liste metni ve motor önbelleği Java yığınına hiç girmez: Kotlin yalnızca
// dosya yollarını verir, okuma ve yazma burada yapılır. Eskiden 8 MB'lık
// liste metni `readText` kopyaları, büyüyen bir `StringBuilder` ve
// `toString()` ile Java yığınında birkaç kez çoğalıyor (SM-G530FZ'de derleme
// sırasında Java yığını 6 → 68 MB), ardından JNI sınırında bir kez daha
// kopyalanıyordu; 12 MB'lık `engine.bin` de her soğuk açılışta önce Java
// `byte[]`'ına okunuyordu.

/// Java `String[]` dosya yollarını okur.
fn paths_of(env: &mut JNIEnv, paths: &JObjectArray) -> Vec<String> {
    let len = env.get_array_length(paths).unwrap_or(0);
    let mut out = Vec::with_capacity(len as usize);
    for i in 0..len {
        if let Ok(obj) = env.get_object_array_element(paths, i) {
            let js = JString::from(obj);
            out.push(jstr(env, &js));
        }
    }
    out
}

/// Dosyayı metin olarak okur. Geçersiz UTF-8 (bozuk liste) Kotlin'in
/// `readText`'i gibi yerine koyma karakteriyle okunur; geçerliyse kopya yok.
fn read_text(path: &str) -> Option<String> {
    let bytes = std::fs::read(path).ok()?;
    Some(match String::from_utf8(bytes) {
        Ok(s) => s,
        Err(e) => String::from_utf8_lossy(e.as_bytes()).into_owned(),
    })
}

/// Önce geçici dosyaya yazıp `fsync` eder, sonra yerine taşır ve dizini de
/// `fsync` eder: yazma ya da güç kesintisi yarıda kalırsa eski dosya (ya da
/// hiç dosya) kalır, yarım dosya kalmaz. Yerine taşıma (yeni dosya düğümü)
/// eşlenmiş eski önbelleği kullanan motorun altındaki baytları da değiştirmez.
fn write_atomic(path: &str, parts: &[&[u8]]) -> bool {
    use std::io::Write;
    let tmp = format!("{path}.tmp");
    let written = std::fs::File::create(&tmp)
        .and_then(|mut f| {
            for p in parts {
                f.write_all(p)?;
            }
            f.sync_all()
        })
        .is_ok();
    if !written || std::fs::rename(&tmp, path).is_err() {
        let _ = std::fs::remove_file(&tmp);
        return false;
    }
    if let Some(dir) = std::path::Path::new(path).parent() {
        if let Ok(d) = std::fs::File::open(dir) {
            let _ = d.sync_all();
        }
    }
    true
}

pub mod cache {
    //! `engine.bin` biçimi: Orbit başlığı + adblock'un DAT dosyası.
    //!
    //! ```text
    //! 0  "ORBC"            sihirli sayı
    //! 4  u8                biçim sürümü (CACHE_VERSION)
    //! 5  [u8; 7]           sıfır
    //! 12 u64 LE            DAT uzunluğu (dosya boyu - HEADER_LEN)
    //! 20 u32 LE            DAT'ın xxHash32 özeti
    //! 24 DAT               adblock başlığı (32 bayt) + FlatBuffer
    //! ```
    //!
    //! 24 + 32 = 56: FlatBuffer verisi dosyanın 56. baytında, yani sayfa
    //! hizalı eşlemede 8 bayt hizalı bir adreste başlar ve kopyalanmadan
    //! kullanılır. adblock 0.13.11'den beri DAT başlığı 8'in katı (önceden
    //! 29 bayttı, bizimki de 19'du); HEADER_LEN de 8'in katı kalmalı.
    //!
    //! Neden kendi özetimiz: adblock'un SeaHash'i 64 bit çarpımlarla çalışıyor,
    //! 32 bit ARM'de yavaş; üstelik `MADV_RANDOM`'lu eşleme üzerinden
    //! okununca 12 MB sayfa sayfa (önden okuma olmadan) diskten çekiliyordu.
    //! Özet artık önden okumalı ardışık erişimle ve 32 bit dostu xxHash32 ile
    //! hesaplanır. FlatBuffer erişimi doğrulamasızdır (`unsafe`); bozuk bir
    //! dosya panikten de kötüsüne (SIGSEGV) yol açabilir. Bu yüzden özet
    //! tutmayan dosya motora hiç verilmez.

    use adblock::Engine;

    pub const MAGIC: [u8; 4] = *b"ORBC";
    /// 1: 19 baytlık başlık (adblock 0.13.6); 2: 24 baytlık başlık (0.13.11).
    pub const VERSION: u8 = 2;
    pub const HEADER_LEN: usize = 24;
    const _: () = assert!(HEADER_LEN % 8 == 0);

    #[derive(Debug, PartialEq, Eq)]
    pub enum CacheError {
        Io,
        BadHeader,
        BadLength,
        BadChecksum,
        Deserialize,
        Panicked,
    }

    pub fn header(dat: &[u8]) -> [u8; HEADER_LEN] {
        let mut h = [0u8; HEADER_LEN];
        h[0..4].copy_from_slice(&MAGIC);
        h[4] = VERSION;
        h[12..20].copy_from_slice(&(dat.len() as u64).to_le_bytes());
        h[20..24].copy_from_slice(&xxh32(dat, 0).to_le_bytes());
        h
    }

    /// Yalnızca başlık: sihirli sayı, sürüm ve uzunluk. Dosyayı okumaz.
    pub fn check_header(file: &[u8]) -> Result<(), CacheError> {
        if file.len() < HEADER_LEN || file[0..4] != MAGIC || file[4] != VERSION || file[5..12] != [0; 7] {
            return Err(CacheError::BadHeader);
        }
        let len = u64::from_le_bytes(file[12..20].try_into().unwrap());
        if len != (file.len() - HEADER_LEN) as u64 {
            return Err(CacheError::BadLength);
        }
        Ok(())
    }

    /// Başlık + dosyanın tamamı üzerinde özet.
    pub fn check(file: &[u8]) -> Result<(), CacheError> {
        check_header(file)?;
        let want = u32::from_le_bytes(file[20..24].try_into().unwrap());
        if xxh32(&file[HEADER_LEN..], 0) != want {
            return Err(CacheError::BadChecksum);
        }
        Ok(())
    }

    /// Eşlenmiş önbellek dosyası; motor yaşadığı sürece eşleme açık kalır.
    struct MappedCache {
        map: std::sync::Arc<memmap2::Mmap>,
    }

    impl AsRef<[u8]> for MappedCache {
        fn as_ref(&self) -> &[u8] {
            &self.map[HEADER_LEN..]
        }
    }

    fn advise(map: &memmap2::Mmap, advice: memmap2::Advice) {
        let _ = map.advise(advice);
    }

    /// Önbellek dosyasını doğrulayıp eşlenmiş belleği kopyalamadan kullanan
    /// bir motor kurar. Bozuk, kısalmış ya da başka biçimde bir dosya
    /// `Err` döner; panik yok.
    ///
    /// `verify` doğruysa dosyanın tamamı xxHash32 ile sınanır (~12 MB okuma).
    /// Yanlışsa yalnızca başlık (sihirli sayı, sürüm, uzunluk) denetlenir;
    /// bu, dosya bütünlüğü daha önce sınanmış ve değişmemişse yeterlidir
    /// (Kotlin tarafı bunu `engineVerifiedSeal` ile izler).
    ///
    /// Dönen `bool`: FlatBuffer yerinde kullanılıyor (kopyasız) mu.
    pub fn load(path: &str, verify: bool) -> Result<(Engine, bool), CacheError> {
        load_mapped(path, verify).map(|(engine, in_place, _)| (engine, in_place))
    }

    /// [`load`] ile aynı; ek olarak eşlemeyi de verir ([`warm`] için).
    pub fn load_mapped(
        path: &str,
        verify: bool,
    ) -> Result<(Engine, bool, std::sync::Arc<memmap2::Mmap>), CacheError> {
        let file = std::fs::File::open(path).map_err(|_| CacheError::Io)?;
        let map = unsafe { memmap2::Mmap::map(&file) }.map_err(|_| CacheError::Io)?;
        check_header(&map)?;
        if verify {
            // Özet için ardışık okuma: çekirdek önden okur, eMMC'de 12 MB tek
            // akışta gelir. Sonra eşlemenin sayfaları bırakılır (sayfa
            // önbelleğinde kalırlar; süreç RSS'ine yazılmazlar) ve sorgu
            // erişimleri için gereksiz önden okumayı kapatan `MADV_RANDOM`'a
            // geçilir.
            advise(&map, memmap2::Advice::Sequential);
            let ok = check(&map);
            unsafe {
                let _ = map.unchecked_advise(memmap2::UncheckedAdvice::DontNeed);
            }
            advise(&map, memmap2::Advice::Random);
            ok?;
        } else {
            // Özet atlandı: sorgu erişimleri rastgele olduğu için yalnızca
            // `MADV_RANDOM` uygulanır.
            advise(&map, memmap2::Advice::Random);
        }
        let mut engine = Engine::default();
        // Bütünlük bizde (özet ya da daha önce doğrulanmış seal): adblock'un
        // ikinci (SeaHash) taraması atlanır.
        let map = std::sync::Arc::new(map);
        match engine.deserialize_external_fast(Box::new(MappedCache { map: map.clone() })) {
            Ok(in_place) => Ok((engine, in_place, map)),
            Err(_) => Err(CacheError::Deserialize),
        }
    }

    /// Eşlenen dosyanın tüm sayfalarını bu eşlemeye dokunarak belleğe alır.
    ///
    /// Neden: eşleme `MADV_RANDOM`'lu ve 1 GB'lık cihazda dosya sayfa
    /// önbelleğinde çoğunlukla yok (SM-G530FZ: %7 yerleşik). İlk sorgular
    /// sayfaları tek tek, 4 KB'lık eşzamanlı okumalarla çekiyor ve bunu
    /// `blocker.rs`'in tek global kilidi altında yaptığı için kilidi bekleyen
    /// tüm `shouldInterceptRequest` iş parçacıkları tutucunun disk beklemesi
    /// kadar uyuyordu (cihaz izi: çağrıların uykusu `sys_futex` içinde, tutucu
    /// iş parçacığı 140-200 ms D/DK durumunda). Yalnızca `read()` ile okunan sayfalar (eşlenmemiş sayfa
    /// önbelleği) bellek baskısında saniyeler içinde atılıyor; eşlemeye
    /// dokunulan sayfalar ise tutuluyor. Bedeli: ~12 MB paylaşımlı, temiz
    /// (çekirdeğin geri alabileceği) dosya sayfası RSS'te.
    ///
    /// Geçici olarak `MADV_SEQUENTIAL` uygulanır ki çekirdek ardışık önden
    /// okuma yapsın; bittiğinde `MADV_RANDOM`'a dönülür.
    pub fn warm(map: &memmap2::Mmap) {
        advise(map, memmap2::Advice::Sequential);
        let mut sum = 0u8;
        let mut i = HEADER_LEN;
        while i < map.len() {
            sum = sum.wrapping_add(unsafe { std::ptr::read_volatile(map.as_ptr().add(i)) });
            i += 4096;
        }
        std::hint::black_box(sum);
        advise(map, memmap2::Advice::Random);
    }

    /// Motoru önbellek biçiminde atomik olarak yazar.
    pub fn store(engine: &Engine, path: &str) -> bool {
        let dat = engine.serialize();
        let head = header(&dat);
        super::write_atomic(path, &[&head, &dat])
    }

    const P1: u32 = 0x9E37_79B1;
    const P2: u32 = 0x85EB_CA77;
    const P3: u32 = 0xC2B2_AE3D;
    const P4: u32 = 0x27D4_EB2F;
    const P5: u32 = 0x1656_67B1;

    #[inline(always)]
    fn round(acc: u32, input: u32) -> u32 {
        acc.wrapping_add(input.wrapping_mul(P2))
            .rotate_left(13)
            .wrapping_mul(P1)
    }

    #[inline(always)]
    fn le(b: &[u8]) -> u32 {
        u32::from_le_bytes([b[0], b[1], b[2], b[3]])
    }

    /// xxHash32 (Yann Collet). Yalnızca 32 bit işlemler: armeabi-v7a'da da
    /// hızlı. Bozulma tespiti içindir, kriptografik değildir.
    pub fn xxh32(data: &[u8], seed: u32) -> u32 {
        let mut chunks = data.chunks_exact(16);
        let mut h = if data.len() >= 16 {
            let mut v1 = seed.wrapping_add(P1).wrapping_add(P2);
            let mut v2 = seed.wrapping_add(P2);
            let mut v3 = seed;
            let mut v4 = seed.wrapping_sub(P1);
            for c in &mut chunks {
                v1 = round(v1, le(&c[0..4]));
                v2 = round(v2, le(&c[4..8]));
                v3 = round(v3, le(&c[8..12]));
                v4 = round(v4, le(&c[12..16]));
            }
            v1.rotate_left(1)
                .wrapping_add(v2.rotate_left(7))
                .wrapping_add(v3.rotate_left(12))
                .wrapping_add(v4.rotate_left(18))
        } else {
            seed.wrapping_add(P5)
        };
        h = h.wrapping_add(data.len() as u32);
        let mut rest = chunks.remainder();
        while rest.len() >= 4 {
            h = h.wrapping_add(le(rest).wrapping_mul(P3));
            h = h.rotate_left(17).wrapping_mul(P4);
            rest = &rest[4..];
        }
        for &b in rest {
            h = h.wrapping_add((b as u32).wrapping_mul(P5));
            h = h.rotate_left(11).wrapping_mul(P1);
        }
        h ^= h >> 15;
        h = h.wrapping_mul(P2);
        h ^= h >> 13;
        h = h.wrapping_mul(P3);
        h ^= h >> 16;
        h
    }
}

/// Listelerden yeni bir motor derler. Her liste ayrı eklenir; dosyalar tek
/// bir metinde birleştirilmez, bellekte aynı anda yalnızca bir listenin
/// metni durur.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeNewFromFiles(
    mut env: JNIEnv,
    _class: JClass,
    paths: JObjectArray,
    extra: JString,
    optimize: jboolean,
) -> jlong {
    catch(0, || {
        let paths = paths_of(&mut env, &paths);
        let extra = jstr(&mut env, &extra);
        let mut set = FilterSet::new(false);
    for p in &paths {
        if let Some(text) = read_text(p) {
            // 0.13'ten beri metin sahiplenilir; ayrı bir kopya oluşmaz.
            set.add_filter_list(text, ParseOptions::default());
        }
    }
    if !extra.is_empty() {
        set.add_filter_list(extra, ParseOptions::default());
    }
    let engine = if optimize == JNI_TRUE {
        Engine::new_with_filter_set(set)
    } else {
        Engine::new_with_filter_set_no_optimize(set)
    };
    into_ptr(Handle::new(engine))
    })
}

/// Önceden derlenmiş (serileştirilmiş) motoru dosyadan yükler. Soğuk
/// açılışta listeleri yeniden ayrıştırmaktan çok daha hızlıdır. Başlık,
/// uzunluk ya da özet tutmazsa 0 döner; Kotlin dosyayı silip listelerden
/// yeniden derler (bkz. [`cache::load`]). `verify` doğruysa tam özet sınanır.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeFromCacheFile(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
    verify: jboolean,
) -> jlong {
    catch(0, || {
        let path = jstr(&mut env, &path);
        match cache::load_mapped(&path, verify == JNI_TRUE) {
            Ok((engine, _in_place, map)) => {
                let mut h = Handle::new(engine);
                h.map = Some(map);
                into_ptr(h)
            }
            Err(_) => 0,
        }
    })
}

/// Eşlenmiş motorun sayfalarını belleğe getirir (bkz. [`cache::warm`]).
/// **Eşzamanlıdır**: motor kurulmadan önce `io` iş parçacığında çağrılır.
/// Cihaz A/B'si (SM-G530FZ, 3 tur): arka planda ısıtmada ilk sorgular yine
/// sayfa hatasına düşüp diski ısıtmayla paylaşıyordu; eşzamanlı ısıtma
/// `shouldInterceptRequest` toplamını Vikipedi'de 8745 → 1085 ms indirdi.
/// Bedeli: motor 0,4-0,9 sn geç hazır; bu sürede hosts hızlı yolu engeller.
/// Listelerden derlenen motorda hiçbir şey yapmaz.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeWarm(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) {
    // `guarded` kullanılmaz: yalnızca eşlemeye dokunur, motoru sorgulamaz.
    catch((), || {
        let map = as_handle(ptr).and_then(|h| h.map.clone());
        if let Some(map) = map {
            cache::warm(&map);
        }
    })
}

/// Motoru serileştirip doğrudan dosyaya yazar.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeSerializeToFile(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    path: JString,
) -> jboolean {
    let path = catch(String::new(), || jstr(&mut env, &path));
    guarded(ptr, JNI_FALSE, |h| {
        if cache::store(&h.engine, &path) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

/// Bu motora yapılan bir çağrı panikledi mi. `true` ise Kotlin motoru
/// bırakmalı, önbelleği silmeli ve listelerden yeniden derlemeli.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeIsPoisoned(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) -> jboolean {
    match as_handle(ptr) {
        Some(h) if h.poisoned.load(Ordering::Acquire) => JNI_TRUE,
        _ => JNI_FALSE,
    }
}

/// Listelerden saf `||host^` kurallarının hızlı yol tablosunu üretip
/// dosyaya yazar. İstisnalar listeler arası değerlendirildiği için
/// (bkz. [`hosts::build`]) metin burada tek parça birleştirilir; bu kopya
/// yalnızca yerel bellekte ve kısa ömürlü.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeHostsToFile(
    mut env: JNIEnv,
    _class: JClass,
    paths: JObjectArray,
    extra: JString,
    out_path: JString,
) -> jboolean {
    catch(JNI_FALSE, || {
        let paths = paths_of(&mut env, &paths);
        let extra = jstr(&mut env, &extra);
        let out_path = jstr(&mut env, &out_path);
        let size: u64 = paths
            .iter()
            .filter_map(|p| std::fs::metadata(p).ok())
            .map(|m| m.len() + 1)
            .sum();
        let mut text = String::with_capacity(size as usize + extra.len() + 1);
        for p in &paths {
            if let Some(t) = read_text(p) {
                text.push_str(&t);
                text.push('\n');
            }
        }
        text.push_str(&extra);
        let table = hosts::build(&text);
        drop(text);
        if write_atomic(&out_path, &[&hosts::to_bytes(&table)]) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}

/// Motorun kabul etmediği satırların 1 tabanlı numaraları. Boş satırlar ve
/// açıklamalar hata değildir.
fn invalid_lines(text: &str) -> Vec<jint> {
    text.split('\n')
        .zip(1..)
        .filter(|(line, _)| {
            !matches!(
                parse_filter(line, false, ParseOptions::default()),
                Ok(_) | Err(FilterParseError::Empty | FilterParseError::Comment)
            )
        })
        .map(|(_, n)| n)
        .collect()
}

/// "Kendi kurallarım" düzenleyicisi için kural denetimi; motor gerektirmez.
/// Sonuç verilemezse `null` döner.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeInvalidLines(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
) -> jintArray {
    catch(std::ptr::null_mut(), || {
        let bad = invalid_lines(&jstr(&mut env, &text));
        let Ok(arr) = env.new_int_array(bad.len() as i32) else {
            return std::ptr::null_mut();
        };
        match env.set_int_array_region(&arr, 0, &bad) {
            Ok(()) => arr.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeFree(
    _env: JNIEnv,
    _class: JClass,
    ptr: jlong,
) {
    catch((), || {
        if ptr != 0 {
            unsafe {
                drop(Box::from_raw(ptr as *mut Handle));
            }
        }
    })
}

extern "C" {
    fn dlsym(handle: *mut std::ffi::c_void, symbol: *const std::ffi::c_char) -> *mut std::ffi::c_void;
}

/// bionic `RTLD_DEFAULT`: 64 bitte 0, 32 bitte 0xffffffff.
#[cfg(target_pointer_width = "64")]
const RTLD_DEFAULT: *mut std::ffi::c_void = 0 as *mut _;
#[cfg(not(target_pointer_width = "64"))]
const RTLD_DEFAULT: *mut std::ffi::c_void = 0xffff_ffff_usize as *mut _;

type MalloptFn = unsafe extern "C" fn(i32, i32) -> i32;

/// `mallopt` bionic'e API 26'da girdi. Doğrudan bağlanınca API 21-25'te
/// `dlopen` "cannot locate symbol mallopt" ile düşüyor ve kütüphane hiç
/// yüklenmiyordu (adblock motoru sessizce devre dışı). Çalışma anında
/// aranır; yoksa ayırıcıya dokunulmaz.
fn mallopt_fn() -> Option<MalloptFn> {
    static F: std::sync::OnceLock<usize> = std::sync::OnceLock::new();
    let p = *F.get_or_init(|| unsafe { dlsym(RTLD_DEFAULT, c"mallopt".as_ptr()) as usize });
    if p == 0 {
        None
    } else {
        Some(unsafe { std::mem::transmute::<usize, MalloptFn>(p) })
    }
}

/// bionic `malloc.h`: önbellekler dahil boş sayfaların tamamı (API 34+) ve
/// yalnızca boş sayfalar (API 28+).
const M_PURGE_ALL: i32 = -104;
const M_PURGE: i32 = -101;

/// Ayırıcının elinde tuttuğu boş sayfaları sisteme geri verir.
///
/// Motor derlemesi birkaç yüz MB'lık geçici yapı kurup bırakıyor; scudo
/// bunları kendiliğinden geri vermediği için süreç RSS'i derlemenin
/// tepesinde takılı kalıyordu (ölçüm: 334 MB yığının 266 MB'ı boş). Eski
/// sürümlerde bilinmeyen parametre 0 döner ve hiçbir şey olmaz.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeReleaseFreeMemory(
    _env: JNIEnv,
    _class: JClass,
) {
    catch((), || unsafe {
        if let Some(mallopt) = mallopt_fn() {
            if mallopt(M_PURGE_ALL, 0) == 0 {
                mallopt(M_PURGE, 0);
            }
        }
    })
}

// ------------------------------------------------------------------ ağ filtresi

/// adblock 0.14'ten beri ayrıştırılamayan bir kaynak adresi (`about:blank`,
/// `data:` ...) hatadır; önceden kaynaksız istek sayılıyordu. Hata "engelleme
/// yok" demek olurdu, bu yüzden istek kaynaksız olarak yeniden kurulur.
fn request(url: &str, source: &str, rtype: &str, method: &str) -> Option<Request> {
    match Request::new(url, source, rtype, method) {
        Err(RequestError::SourceHostnameParseError) => Request::new(url, "", rtype, method).ok(),
        r => r.ok(),
    }
}

/// Ağ isteğini motora sorar; adres ayrıştırılamıyorsa `None`.
///
/// adblock 0.14 `popup` türünü tanıyor ve onu yalnızca `$popup` / `$all`
/// kurallarıyla eşleştiriyor. Öncesinde tür tanınmıyor, `other` sayılıyordu:
/// açılır pencereleri düz `||reklam.com^` kuralları engelliyordu. O koruma
/// kaybolmasın diye `$popup` kuralları (istisnalar dahil) karar vermezse
/// istek bir de `other` olarak sorulur.
fn check(engine: &Engine, url: &str, source: &str, rtype: &str, method: &str) -> Option<BlockerResult> {
    let req = request(url, source, rtype, method)?;
    if rtype != "popup" {
        return Some(engine.check_network_request(&req));
    }
    let res = engine.check_network_request_subset(&req, false, true);
    if res.filter.is_some() || res.exception.is_some() {
        return Some(res);
    }
    Some(engine.check_network_request(&request(url, source, "other", method)?))
}

/// `WebViewClient.shouldInterceptRequest` içinden çağrılır; sıcak yoldur.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeMatch(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    url: JString,
    source_url: JString,
    request_type: JString,
    method: JString,
) -> jint {
    guarded(ptr, R_POISONED, |h| {
        let url = jstr(&mut env, &url);
        let source = jstr(&mut env, &source_url);
        let rtype = jstr(&mut env, &request_type);
        // Motor yöntemi küçük harfle bekliyor; bilinmeyen yöntemde `$method`
        // kuralları (engelleme de istisna da) hiç eşleşmez.
        let method = jstr(&mut env, &method).to_ascii_lowercase();

        let Some(res) = check(&h.engine, &url, &source, &rtype, &method) else {
            return 0;
        };

        let mut flags = 0;
        // 0.13: `matched` alanı kalktı; eşleşen engelleme kuralı `filter`da.
        if res.filter.is_some() {
            flags |= R_MATCHED;
        }
        if res.exception.is_some() {
            flags |= R_EXCEPTION;
        }
        if res.important {
            flags |= R_IMPORTANT;
        }
        if res.redirect.is_some() {
            flags |= R_REDIRECT;
        }
        flags
    })
}

// -------------------------------------------------------------- kozmetik filtre

/// Sayfa için: [0] hazır CSS, [1] enjekte edilecek scriptlet JS,
/// [2] prosedürel filtreler (JSON), [3] generichide ("1"/"0"),
/// [4] sayfanın istisna seçicileri (`site#@#.reklam`), satır başına bir tane;
/// `nativeClassIdCss`'e geri verilir ki genel kurallar onları gizlemesin.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeCosmetic(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    url: JString,
) -> jobjectArray {
    guarded(ptr, std::ptr::null_mut(), |h| {
        let url = jstr(&mut env, &url);
        let res = h.engine.url_cosmetic_resources(&url);

        let css = selectors_to_css(&res.hide_selectors);
        let script = res.injected_script.clone();
        let procedural = serde_json::to_string(&res.procedural_actions).unwrap_or_else(|_| "[]".into());
        let generichide = if res.generichide { "1" } else { "0" };

        string_array(
            &mut env,
            &[css, script, procedural, generichide.to_string(), join_exceptions(&res.exceptions)],
        )
    })
}

/// Sayfadaki gerçek `class`/`id` değerlerine göre genel kozmetik seçicileri
/// getirir. uBlock Origin'in yaptığı gibi; on binlerce seçiciyi baştan
/// enjekte etmek yerine yalnızca DOM'da karşılığı olanlar uygulanır —
/// düşük bellekli cihazlarda kritik fark budur.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeClassIdCss(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    classes: jobjectArray,
    ids: jobjectArray,
    exceptions: jobjectArray,
) -> jobjectArray {
    guarded(ptr, std::ptr::null_mut(), |h| {

        let classes = read_string_array(&mut env, classes);
        let ids = read_string_array(&mut env, ids);
        let exceptions: HashSet<String> = read_string_array(&mut env, exceptions).into_iter().collect();

        let selectors = h
            .engine
            .hidden_class_id_selectors(&classes, &ids, &exceptions);

        let set: HashSet<String> = selectors.into_iter().collect();
        string_array(&mut env, &[selectors_to_css(&set)])
    })
}

/// Kurallar satır satır okunduğu için seçicide satır sonu bulunamaz.
fn join_exceptions(set: &HashSet<String>) -> String {
    let mut v: Vec<&str> = set.iter().map(String::as_str).collect();
    v.sort_unstable();
    v.join("\n")
}

fn read_string_array(env: &mut JNIEnv, arr: jobjectArray) -> Vec<String> {
    if arr.is_null() {
        return Vec::new();
    }
    let arr = unsafe { JObjectArray::from_raw(arr) };
    let len = env.get_array_length(&arr).unwrap_or(0);
    let mut out = Vec::with_capacity(len as usize);
    for i in 0..len {
        let obj = match env.get_object_array_element(&arr, i) {
            Ok(o) => o,
            Err(_) => continue,
        };
        let s = JString::from(obj);
        let owned: Option<String> = env.get_string(&s).ok().map(|v| v.into());
        // Her öğe bir yerel referans ve yerli çağrı bitene kadar yaşar.
        // Kozmetik betiği tek çağrıda 20.000'e kadar ad gönderebiliyor;
        // Android 7 ve öncesinde tablo 512 girdilik, taşarsa süreç çöker.
        let _ = env.delete_local_ref(s);
        if let Some(v) = owned {
            out.push(v);
        }
    }
    out
}

// ------------------------------------------------------------------- kaynaklar

/// Kaynakları motora yükler. Motor `Arc` arkasında paylaşıldığı için bu
/// yalnızca kurulum anında (henüz başka sorgu yokken) geçerlidir.
fn install_resources(ptr: jlong, resources: Vec<adblock::resources::Resource>) -> jboolean {
    let handle = match unsafe { (ptr as *mut Handle).as_mut() } {
        Some(h) => h,
        None => return JNI_FALSE,
    };
    match Arc::get_mut(&mut handle.engine) {
        Some(engine) => {
            engine.use_resources(resources);
            JNI_TRUE
        }
        None => JNI_FALSE,
    }
}

/// Hazır JSON kaynak paketi yükler.
#[no_mangle]
pub extern "system" fn Java_com_orbit_browser_adblock_NativeAdblock_nativeLoadResources(
    mut env: JNIEnv,
    _class: JClass,
    ptr: jlong,
    json: JString,
) -> jboolean {
    // `guarded` kullanılmaz: [`install_resources`] tutamacı `&mut` olarak
    // alıyor, yanında yaşayan bir `&Handle` takma ad kuralını çiğnerdi.
    match as_handle(ptr) {
        Some(h) if !h.poisoned.load(Ordering::Acquire) => {}
        _ => return JNI_FALSE,
    }
    let panicked = AtomicBool::new(false);
    let ok = catch(JNI_FALSE, || {
        panicked.store(true, Ordering::Relaxed);
        let text = jstr(&mut env, &json);
        let r = match serde_json::from_str::<Vec<adblock::resources::Resource>>(&text) {
            Ok(resources) => install_resources(ptr, resources),
            Err(_) => JNI_FALSE,
        };
        panicked.store(false, Ordering::Relaxed);
        r
    });
    if panicked.load(Ordering::Relaxed) {
        if let Some(h) = as_handle(ptr) {
            h.poisoned.store(true, Ordering::Release);
        }
    }
    ok
}

#[cfg(test)]
mod tests {
    use super::*;
    use adblock::lists::{FilterSet, ParseOptions};

    const RULES: &str = "\
||ads.example.com^
||tracker.example.net^$third-party
/banner/*$image
@@||ads.example.com/allowed^
example.org##.ad-box
##.sponsored
example.org##+js(set-constant, foo, true)
";

    fn engine() -> Engine {
        let mut set = FilterSet::new(false);
        let mut text = String::from(RULES);
        // Dosya biraz büyüsün: çok sayıda vektör ve dize olsun.
        for i in 0..2000 {
            text.push_str(&format!("||ad{i}.example{i}.com^\nsite{i}.com##.box-{i}\n"));
        }
        set.add_filter_list(text, ParseOptions::default());
        Engine::new_with_filter_set(set)
    }

    #[test]
    fn site_exceptions_reach_generic_selectors() {
        let mut set = FilterSet::new(false);
        set.add_filter_list(
            "##.sponsored\n###promo\n##.list > .promoted\nshop.example#@#.sponsored\nshop.example#@##promo\nshop.example#@#.list > .promoted\n".to_string(),
            ParseOptions::default(),
        );
        let e = Engine::new_with_filter_set(set);
        let ask = |url: &str| {
            let joined = join_exceptions(&e.url_cosmetic_resources(url).exceptions);
            let back: HashSet<String> = joined.lines().map(String::from).collect();
            let mut v = e.hidden_class_id_selectors(["sponsored", "list"], ["promo"], &back);
            v.sort();
            v
        };
        assert!(ask("https://www.shop.example/a").is_empty());
        assert_eq!(ask("https://news.example/"), ["#promo", ".list > .promoted", ".sponsored"]);
    }

    fn tmp(name: &str) -> String {
        let dir = std::env::temp_dir().join(format!("orbit-cache-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        dir.join(name).to_string_lossy().into_owned()
    }

    fn blocked(e: &Engine, url: &str) -> bool {
        let req = Request::new(url, "https://page.test/", "image", "get").unwrap();
        let r = e.check_network_request(&req);
        r.filter.is_some() && r.exception.is_none()
    }

    fn blocks(e: &Engine, url: &str, source: &str, rtype: &str) -> bool {
        check(e, url, source, rtype, "get").is_some_and(|r| r.should_block())
    }

    #[test]
    fn popups_use_popup_rules_and_keep_plain_host_rules() {
        let mut set = FilterSet::new(false);
        set.add_filter_list(
            "||ads.example^\n||pop.example^$popup\n||both.example^\n@@||both.example^$popup\n||img.example^$image\n".to_string(),
            ParseOptions::default(),
        );
        let e = Engine::new_with_filter_set(set);
        let page = "https://page.test/";
        assert!(blocks(&e, "https://ads.example/x", page, "popup"));
        assert!(blocks(&e, "https://pop.example/x", page, "popup"));
        assert!(!blocks(&e, "https://pop.example/x", page, "script"));
        assert!(!blocks(&e, "https://both.example/x", page, "popup"));
        assert!(blocks(&e, "https://both.example/x", page, "script"));
        assert!(!blocks(&e, "https://img.example/x", page, "popup"));
        assert!(!blocks(&e, "https://clean.test/x", page, "popup"));
    }

    #[test]
    fn invalid_lines_are_numbered() {
        let text = "! not\n||ads.example^\r\n\nsite.example##.box\n||a.example^$yok\nsite.example##..\n@@||ok.example^\nsite.example##+js(set-constant, a, true)\n# not\n##.reklam";
        assert_eq!(invalid_lines(text), [5, 6]);
        assert!(invalid_lines("").is_empty());
    }

    #[test]
    fn unparsable_source_still_blocks() {
        let e = engine();
        for source in ["", "about:blank", "data:text/html,x", "bozuk"] {
            assert!(blocks(&e, "https://ads.example.com/x.js", source, "script"), "{source:?}");
            assert!(!blocks(&e, "https://clean.test/x.js", source, "script"), "{source:?}");
        }
        assert!(check(&e, "bozuk", "https://page.test/", "script", "get").is_none());
    }

    #[test]
    fn xxh32_known_vectors() {
        assert_eq!(cache::xxh32(b"", 0), 0x02CC_5D05);
        assert_eq!(cache::xxh32(b"a", 0), 0x550D_7456);
        assert_eq!(cache::xxh32(b"abc", 0), 0x32D1_53FF);
        assert_eq!(
            cache::xxh32(b"Nobody inspects the spammish repetition", 0),
            0xE229_3B2F
        );
    }

    #[test]
    fn roundtrip_loads_in_place() {
        let path = tmp("ok.bin");
        let e = engine();
        assert!(cache::store(&e, &path));
        let (loaded, in_place) = cache::load(&path, true).expect("geçerli önbellek yüklenmeli");
        assert!(in_place, "FlatBuffer hizalı olmalı (başlık uzunluğu)");
        assert!(blocked(&loaded, "https://ads.example.com/x.png"));
        assert!(blocked(&loaded, "https://ad1999.example1999.com/x.png"));
        assert!(!blocked(&loaded, "https://ads.example.com/allowed/x.png"));
        assert!(!blocked(&loaded, "https://clean.test/x.png"));
        let c = loaded.url_cosmetic_resources("https://example.org/");
        assert!(c.hide_selectors.contains(".ad-box"));
        assert!(!std::path::Path::new(&format!("{path}.tmp")).exists());
    }

    #[test]
    fn truncated_cache_is_rejected_without_panic() {
        let path = tmp("full.bin");
        assert!(cache::store(&engine(), &path));
        let full = std::fs::read(&path).unwrap();
        let mut lens: Vec<usize> = (0..=cache::HEADER_LEN + 64).collect();
        lens.extend((0..full.len()).step_by(997));
        lens.extend(full.len() - 64..full.len());
        let out = tmp("trunc.bin");
        for len in lens {
            std::fs::write(&out, &full[..len]).unwrap();
            let r = std::panic::catch_unwind(|| cache::load(&out, true).map(|_| ()));
            match r {
                Ok(Err(_)) => {}
                Ok(Ok(())) => panic!("{len} baytlık kısaltılmış dosya kabul edildi"),
                Err(_) => panic!("{len} baytlık kısaltılmış dosyada panik"),
            }
        }
    }

    #[test]
    fn bit_flipped_cache_is_rejected_without_panic() {
        let path = tmp("flip-src.bin");
        assert!(cache::store(&engine(), &path));
        let full = std::fs::read(&path).unwrap();
        let out = tmp("flip.bin");
        let mut positions: Vec<usize> = (0..cache::HEADER_LEN + 64).collect();
        positions.extend((0..full.len()).step_by(131));
        positions.push(full.len() - 1);
        for pos in positions {
            for bit in [0u8, 3, 7] {
                let mut bad = full.clone();
                bad[pos] ^= 1 << bit;
                std::fs::write(&out, &bad).unwrap();
                let r = std::panic::catch_unwind(|| cache::load(&out, true).map(|_| ()));
                match r {
                    Ok(Err(_)) => {}
                    Ok(Ok(())) => panic!("{pos}. bayt {bit}. bit dönmüş dosya kabul edildi"),
                    Err(_) => panic!("{pos}. bayt {bit}. bit dönmüş dosyada panik"),
                }
            }
        }
    }

    #[test]
    fn legacy_and_garbage_files_are_rejected() {
        let out = tmp("legacy.bin");
        // Eski biçim (v4): 3 bayt dolgu + DAT.
        let mut legacy = vec![0u8; 3];
        legacy.extend(engine().serialize());
        std::fs::write(&out, &legacy).unwrap();
        assert_eq!(cache::load(&out, true).err(), Some(cache::CacheError::BadHeader));
        std::fs::write(&out, b"").unwrap();
        assert!(cache::load(&out, true).is_err());
        // 0.13.6 dönemi (v5): 19 baytlık başlık, biçim sürümü 1. Özet hiç
        // sınanmasa da (daha önce doğrulanmış mühür) reddedilmeli.
        let dat = engine().serialize();
        let mut v5 = b"ORBC\x01\0\0".to_vec();
        v5.extend((dat.len() as u64).to_le_bytes());
        v5.extend(cache::xxh32(&dat, 0).to_le_bytes());
        v5.extend(&dat);
        std::fs::write(&out, &v5).unwrap();
        for verify in [true, false] {
            assert_eq!(cache::load(&out, verify).err(), Some(cache::CacheError::BadHeader));
        }
        // Orbit başlığı güncel ama içindeki DAT eski biçimde (0.13.11: 10): adblock reddeder.
        let mut old_dat = dat.clone();
        old_dat[4] = 10;
        let mut file = cache::header(&old_dat).to_vec();
        file.extend(&old_dat);
        std::fs::write(&out, &file).unwrap();
        for verify in [true, false] {
            assert_eq!(cache::load(&out, verify).err(), Some(cache::CacheError::Deserialize));
        }
        assert_eq!(cache::load(&tmp("missing.bin"), true).err(), Some(cache::CacheError::Io));
    }

    /// Yamalı `deserialize_external{,_fast}` yolları (ORBIT PATCH): hizalı
    /// veri yerinde kullanılır, hizasız veri kopyalanır, özet yalnızca `fast`
    /// olmayan yolda sınanır, sürüm damgası farklıysa FlatBuffer doğrulanır.
    #[test]
    fn external_paths_keep_patched_behaviour() {
        /// 8 hizalı bellekte `skip` bayt sonra başlayan veri.
        struct Shifted(Vec<u64>, usize, usize);
        impl AsRef<[u8]> for Shifted {
            fn as_ref(&self) -> &[u8] {
                let p = self.0.as_ptr() as *const u8;
                unsafe { std::slice::from_raw_parts(p.add(self.1), self.2) }
            }
        }
        fn shifted(d: &[u8], skip: usize) -> Box<Shifted> {
            let mut v = vec![0u64; (d.len() + skip) / 8 + 1];
            unsafe {
                std::ptr::copy_nonoverlapping(d.as_ptr(), (v.as_mut_ptr() as *mut u8).add(skip), d.len());
            }
            Box::new(Shifted(v, skip, d.len()))
        }
        let dat = engine().serialize();
        let load = |d: &[u8], skip: usize, fast: bool| {
            let mut e = Engine::default();
            let r = if fast {
                e.deserialize_external_fast(shifted(d, skip))
            } else {
                e.deserialize_external(shifted(d, skip))
            };
            // Hata türü dışa açık değil; adıyla karşılaştırılır.
            r.map(|in_place| (e, in_place)).map_err(|e| format!("{e:?}"))
        };
        let mut other_version = dat.clone();
        other_version[16] ^= 1;
        for d in [&dat, &other_version] {
            for fast in [false, true] {
                for (skip, want) in [(0, true), (8, true), (3, false)] {
                    let (e, in_place) = load(d, skip, fast).expect("geçerli veri");
                    assert_eq!(in_place, want, "skip={skip} fast={fast}");
                    assert!(blocked(&e, "https://ad7.example7.com/x.png"));
                    assert!(!blocked(&e, "https://clean.test/x.png"));
                }
            }
        }
        // Yanlış özet: tam yol reddeder, `fast` hiç bakmaz.
        let mut bad_hash = dat.clone();
        bad_hash[8] ^= 1;
        assert!(load(&bad_hash, 0, false).err().unwrap().starts_with("BadChecksum"));
        assert!(load(&bad_hash, 0, true).is_ok());
        // Başka sürümün kestiği veri: `fast` da doğrulayıcıdan geçemez.
        let err = load(&other_version[..dat.len() / 2], 0, true).err().unwrap();
        assert!(err.starts_with("FlatBufferParsingError"), "{err}");
    }

    #[test]
    fn truncated_cache_without_verify_is_rejected_without_panic() {
        // Tam özet atlansa bile başlıktaki uzunluk denetimi kısalmış dosyayı
        // yakalamalı.
        let path = tmp("full-nv.bin");
        assert!(cache::store(&engine(), &path));
        let full = std::fs::read(&path).unwrap();
        let mut lens: Vec<usize> = (0..=cache::HEADER_LEN + 64).collect();
        lens.extend((0..full.len()).step_by(997));
        lens.extend(full.len() - 64..full.len());
        let out = tmp("trunc-nv.bin");
        for len in lens {
            std::fs::write(&out, &full[..len]).unwrap();
            let r = std::panic::catch_unwind(|| cache::load(&out, false).map(|_| ()));
            match r {
                Ok(Err(_)) => {}
                Ok(Ok(())) => panic!("{len} baytlık kısaltılmış dosya (doğrulamasız) kabul edildi"),
                Err(_) => panic!("{len} baytlık kısaltılmış dosyada panik (doğrulamasız)"),
            }
        }
    }

    #[test]
    fn panic_poisons_handle_and_short_circuits() {
        let ptr = into_ptr(Handle::new(Engine::default()));
        let r = guarded(ptr, -1, |_| -> i32 { panic!("deneme paniği") });
        assert_eq!(r, -1);
        assert!(as_handle(ptr).unwrap().poisoned.load(Ordering::Acquire));
        let mut ran = false;
        let r = guarded(ptr, -2, |_| {
            ran = true;
            0
        });
        assert_eq!(r, -2);
        assert!(!ran, "zehirli motora bir daha girilmemeli");
        unsafe { drop(Box::from_raw(ptr as *mut Handle)) };
    }
}
