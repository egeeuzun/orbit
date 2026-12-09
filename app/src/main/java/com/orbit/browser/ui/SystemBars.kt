package com.orbit.browser.ui

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.max

/**
 * Çerçevesiz, kamera delikli ve kavisli ekranlar için sistem çubukları.
 *
 * Android 15+ (targetSdk 35+) uygulamayı kenardan kenara çizmeye zorlar ve
 * `statusBarColor` / `navigationBarColor` artık uygulanmaz: çubukların
 * arkasını uygulama boyamazsa orası boş (siyah) kalır, açık temada koyu
 * durum çubuğu simgeleri görünmez olur.
 */
object SystemBars {

    /**
     * Yalnızca kenar şeritlerini (durum çubuğu, gezinme çubuğu, yan kesim)
     * boyayan zemin. Ortadaki alan çizilmez: sayfa zaten opak, düşük
     * bellekli cihazlarda fazladan tam ekran boyama (overdraw) olmasın.
     */
    class BandDrawable(
        private val topColor: Int,
        private val sideColor: Int,
        private val bottomColor: Int,
    ) : Drawable() {
        private val paint = Paint()
        private var l = 0
        private var t = 0
        private var r = 0
        private var b = 0

        fun setBands(left: Int, top: Int, right: Int, bottom: Int) {
            if (left == l && top == t && right == r && bottom == b) return
            l = left; t = top; r = right; b = bottom
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (t > 0) { paint.color = topColor; canvas.drawRect(0f, 0f, w, t.toFloat(), paint) }
            if (b > 0) { paint.color = bottomColor; canvas.drawRect(0f, h - b, w, h, paint) }
            paint.color = sideColor
            if (l > 0) canvas.drawRect(0f, t.toFloat(), l.toFloat(), h - b, paint)
            if (r > 0) canvas.drawRect(w - r, t.toFloat(), w, h - b, paint)
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /** Sistem çubukları ve kamera kesimi birlikte (hangisi büyükse). */
    fun safeInsets(insets: WindowInsetsCompat): androidx.core.graphics.Insets =
        insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())

    /**
     * İkincil ekranlar (Ayarlar, listeler, İndirmeler, Hakkında): içerik
     * çubukların ve kesimin içine yerleşir, kenar boşluğunu pencere zemini
     * boyar. Klavye açılınca alt boşluk klavye kadar olur (kenardan kenara
     * düzende `adjustResize` kendiliğinden daraltmıyor).
     */
    fun fitContent(activity: Activity) {
        val window = activity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val night = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val safe = safeInsets(insets)
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(safe.left, safe.top, safe.right, max(safe.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(content)
    }
}
