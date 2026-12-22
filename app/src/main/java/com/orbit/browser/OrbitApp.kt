package com.orbit.browser

import android.app.Application
import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.appcompat.app.AppCompatDelegate
import com.orbit.browser.adblock.AdblockService
import com.orbit.browser.data.BrowserDb
import com.orbit.browser.data.BrowsingData
import com.orbit.browser.data.Prefs

class OrbitApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // PDF çizim süreci yetkisizdir: ayarlara ve WebView'e ulaşamaz, gerek de duymaz.
        if (isIsolated()) return
        // Oluşturucu bağının bırakılma anı buna bakar (Ayarlar açıkken uygulama
        // hâlâ ön planda); ilk etkinlik başlamadan kurulmalı.
        AppVisibility.install(this)
        com.orbit.browser.ui.Accent.install(this)
        val prefs = Prefs(this)

        AppCompatDelegate.setDefaultNightMode(
            when (prefs.theme) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )

        // Gizli sekmelerin ayrı bir veri dizini kullanabilmesi için süreç adı ayrımı.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val process = getProcessName()
            if (packageName != process) WebView.setDataDirectorySuffix(process)
        }

        // Açılış hızını katlamak için WebView sağlayıcısını, SharedPreferences önbelleğini
        // ve SQLite veritabanı bağlantısını uygulama açıldığı an arka planda paralel ısıt.
        // MainActivity açıldığında 0 ms I/O gecikmesi oluşur.
        Thread {
            try {
                CookieManager.getInstance()
                // Yalnızca nesneyi kurmak dosyayı açmaz; bağlantı burada açılır.
                BrowserDb.get(this@OrbitApp).readableDatabase
                BrowsingData.purgeDiscarded(this@OrbitApp)
            } catch (_: Throwable) {}
        }.start()

        if (prefs.adBlockEnabled) AdblockService.get(this).start()
    }

    /** `Process.isIsolated()` Android 9'dan önce yok; kimlik aralığı aynıdır. */
    private fun isIsolated(): Boolean = android.os.Process.myUid() % 100_000 in 90_000..99_999
}
