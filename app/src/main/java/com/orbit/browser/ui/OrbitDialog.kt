package com.orbit.browser.ui

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.MaterialShapeDrawable
import com.orbit.browser.R

/**
 * Uygulamadaki bütün onay, seçim ve giriş pencerelerinin ortak kurucusu.
 * Görünüm `ThemeOverlay.Orbit.Dialog`dan gelir; burada yalnızca temayla
 * verilemeyenler durur.
 *
 * [danger]: onay düğmesi kırmızı olur (geri alınamayan silmeler).
 */
class OrbitDialog(context: Context, danger: Boolean = false) : MaterialAlertDialogBuilder(
    context,
    if (danger) R.style.ThemeOverlay_Orbit_Dialog_Danger else R.style.ThemeOverlay_Orbit_Dialog
) {
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    init {
        // Siyah zeminde gölge görünmez; pencerenin sınırını ince bir çizgi verir.
        (background as? MaterialShapeDrawable)?.setStroke(
            density, ContextCompat.getColor(context, R.color.dialog_outline)
        )
    }

    /** Metin alanları başlıkla hizalı, dolgulu kutulara dönüşür. */
    override fun setView(view: View?): MaterialAlertDialogBuilder {
        if (view != null && styleFields(view) && view is ViewGroup) view.setPadding(dp(24), dp(16), dp(24), dp(4))
        return super.setView(view)
    }

    private fun styleFields(view: View): Boolean {
        if (view is EditText) {
            view.setBackgroundResource(R.drawable.bg_dialog_field)
            view.setPadding(dp(16), dp(13), dp(16), dp(13))
            view.textSize = 16f
            (view.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                if ((view.parent as ViewGroup).indexOfChild(view) > 0) lp.topMargin = dp(10)
                view.layoutParams = lp
            }
            return true
        }
        var found = false
        if (view is ViewGroup) for (i in 0 until view.childCount) found = styleFields(view.getChildAt(i)) or found
        return found
    }

    override fun create(): AlertDialog = super.create().apply {
        // Basma ve seçim rengini satırın kendi yuvarlak zemini çizer.
        listView?.selector = ColorDrawable(0)
    }
}
