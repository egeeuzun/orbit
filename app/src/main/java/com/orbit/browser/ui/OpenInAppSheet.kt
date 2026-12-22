package com.orbit.browser.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import com.orbit.browser.browser.AppLinks

/**
 * "Uygulamada aç / Sitede kal" sorusu. Panel vazgeçilerek kapatılırsa
 * bağlantı sitede açılır: dokunuş boşa gitmesin.
 */
class OpenInAppSheet(
    private val context: Context,
    private val apps: List<AppLinks.App>,
    /** Gösterilecek adres; boşsa satır çıkmaz. */
    private val url: String,
    /** Boş değilse "bu site için hatırla" kutusu gösterilir. */
    private val rememberHost: String,
    private val incognito: Boolean,
    private val onApp: (app: AppLinks.App, remember: Boolean) -> Unit,
    private val onStay: (remember: Boolean) -> Unit
) {
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    fun show(): Dialog {
        val dialog = BottomSheetDialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(16))
            addSheetHandle()
        }
        val onSurface = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurface)
        val onVariant = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val single = apps.singleOrNull()

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        single?.icon?.let {
            header.addView(ImageView(context).apply { setImageDrawable(it) },
                LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(14) })
        }
        val titles = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(text(
            if (single != null) context.getString(R.string.app_link_title, single.label)
            else context.getString(R.string.app_link_title_many), 18f, onSurface
        ).apply { setTypeface(typeface, Typeface.BOLD) })
        if (url.isNotEmpty()) {
            titles.addView(text(url, 13f, onVariant).apply {
                setPadding(0, dp(4), 0, 0)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        header.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        if (incognito) {
            root.addView(text(context.getString(R.string.app_link_incognito), 14f, onVariant).apply {
                setPadding(0, dp(14), 0, 0)
            })
        }

        val remember = if (rememberHost.isEmpty()) null else MaterialCheckBox(context).apply {
            text = context.getString(R.string.app_link_remember, rememberHost)
            setTextColor(onVariant)
        }
        if (remember != null) {
            root.addView(remember, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) })
        }
        root.addView(View(context), LinearLayout.LayoutParams(0, dp(10)))

        fun button(label: String, style: Int, onClick: () -> Unit) {
            root.addView(MaterialButton(context, null, style).apply {
                text = label
                setOnClickListener { dialog.dismiss(); onClick() }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        for (app in apps) {
            button(context.getString(R.string.app_link_open, app.label),
                com.google.android.material.R.attr.materialButtonStyle) { onApp(app, remember?.isChecked == true) }
        }
        button(context.getString(R.string.app_link_stay),
            com.google.android.material.R.attr.materialButtonOutlinedStyle) { onStay(remember?.isChecked == true) }

        dialog.setOnCancelListener { onStay(false) }
        dialog.setContentView(ScrollView(context).apply { addView(root) })
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
        return dialog
    }

    private fun text(value: String, size: Float, color: Int) = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
    }
}
