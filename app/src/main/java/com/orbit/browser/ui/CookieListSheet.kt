package com.orbit.browser.ui

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import com.orbit.browser.data.SiteData
import android.webkit.CookieManager

/**
 * Bir sitenin çerezleri: ad, değer ve geldiği ana bilgisayar. Değere
 * dokunmak tamamını açar/kapar (uzun değerler kısaltılır); her çerez
 * tek tek silinebilir. WebView çerezin süresini ve bayraklarını
 * (Secure, HttpOnly) vermediği için onlar gösterilemiyor.
 */
class CookieListSheet(
    private val context: Context,
    private val host: String,
    private val cookies: CookieManager,
    /** Liste değişti (çerez silindi); kalan sayı ile. */
    private val onChanged: ((Int) -> Unit)? = null
) {

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    fun show() {
        val dialog = BottomSheetDialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(16))
            addSheetHandle()
        }
        val onSurface = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurface)
        val onVariant = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurfaceVariant)

        root.addView(text(context.getString(R.string.cookies_title), 18f, onSurface, bold = true))
        root.addView(text(host, 13f, onVariant).apply { setPadding(0, dp(2), 0, dp(8)) })

        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)

        fun render() {
            list.removeAllViews()
            val items = SiteData.list(host, cookies)
            if (items.isEmpty()) {
                list.addView(text(context.getString(R.string.cookies_empty), 14f, onVariant).apply {
                    setPadding(0, dp(16), 0, dp(16))
                })
                return
            }
            for (c in items) list.addView(row(c, onSurface, onVariant) {
                SiteData.delete(host, c.name, cookies)
                render()
                onChanged?.invoke(SiteData.list(host, cookies).size)
            })
        }
        render()

        dialog.setContentView(NestedScrollView(context).apply { addView(root) })
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }

    private fun row(c: SiteData.Cookie, onSurface: Int, onVariant: Int, onDelete: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(c.name, 15f, onSurface, bold = true).apply {
            setTextIsSelectable(true)
        })
        val value = text(c.value.ifEmpty { "—" }, 13f, onVariant).apply {
            typeface = Typeface.MONOSPACE
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        var expanded = false
        value.setOnClickListener {
            expanded = !expanded
            value.maxLines = if (expanded) Int.MAX_VALUE else 2
            value.ellipsize = if (expanded) null else TextUtils.TruncateAt.END
        }
        texts.addView(value)
        texts.addView(text(c.host, 11f, onVariant).apply { setPadding(0, dp(2), 0, 0) })
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        row.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_close)
            imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
            contentDescription = context.getString(R.string.cookies_delete, c.name)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = selectable()
            setOnClickListener { onDelete() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        return row
    }

    private fun text(s: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun selectable() = TypedValue().let { tv ->
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
        androidx.core.content.ContextCompat.getDrawable(context, tv.resourceId)
    }
}
