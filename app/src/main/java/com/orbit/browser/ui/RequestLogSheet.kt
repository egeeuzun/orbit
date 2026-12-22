package com.orbit.browser.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import com.orbit.browser.browser.RequestLog

/**
 * "Ağ istekleri" paneli: geçerli sayfanın istekleri ana bilgisayar bazında,
 * engellenenler üstte. Görünümler kodla kurulur; panel nadir açıldığı için
 * ayrı bir düzen dosyası ve bağlayıcı sınıf gerekmiyor.
 */
class RequestLogSheet(
    private val context: Context,
    private val host: String,
    private val log: RequestLog
) {

    fun show() {
        val snap = log.snapshot()
        val onSurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, Color.BLACK)
        val muted = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY)

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
            addSheetHandle()
        }

        fun text(s: CharSequence, sp: Float, color: Int, bold: Boolean = false, lines: Int = 0) =
            TextView(context).apply {
                text = s
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
                setTextColor(color)
                if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                if (lines > 0) {
                    maxLines = lines
                    ellipsize = TextUtils.TruncateAt.END
                }
            }

        column.addView(text(context.getString(R.string.requests_title), 18f, onSurface, bold = true))
        column.addView(text(host, 13f, muted, lines = 1))

        if (snap.rows.isEmpty()) {
            column.addView(text(context.getString(R.string.requests_empty), 14f, muted).also {
                it.setPadding(0, dp(16), 0, 0)
            })
        } else {
            column.addView(
                text(
                    context.getString(R.string.requests_summary, snap.allowed, snap.blocked, snap.rows.size),
                    14f, onSurface, bold = true
                ).also { it.setPadding(0, dp(12), 0, dp(4)) }
            )

            // Engellenen çok olan üstte, sonra toplam istek sayısına göre.
            val sorted = snap.rows.sortedWith(
                compareByDescending<RequestLog.Row> { it.blocked }.thenByDescending { it.allowed }
            )
            for (row in sorted.take(MAX_ROWS)) {
                column.addView(rowView(row, onSurface, muted, ::text))
            }
            if (sorted.size > MAX_ROWS) {
                column.addView(
                    text(context.getString(R.string.requests_more, sorted.size - MAX_ROWS), 13f, muted)
                        .also { it.setPadding(0, dp(10), 0, 0) }
                )
            }
        }

        val scroll = ScrollView(context).apply {
            addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = BottomSheetDialog(context)
        dialog.setContentView(scroll)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }

    private fun rowView(
        row: RequestLog.Row,
        onSurface: Int,
        muted: Int,
        text: (CharSequence, Float, Int, Boolean, Int) -> TextView
    ): LinearLayout {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        box.addView(text(row.host, 14f, onSurface, true, 1))
        val countsColor = if (row.blocked > 0) BLOCKED_COLOR else muted
        box.addView(text(context.getString(R.string.requests_row_counts, row.allowed, row.blocked), 12f, countsColor, false, 1))
        if (row.types.isNotEmpty()) box.addView(text(row.types, 12f, muted, false, 2))
        row.sampleBlocked?.let {
            box.addView(text(context.getString(R.string.requests_blocked_example, it), 11f, muted, false, 2))
        }
        return box
    }

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val MAX_ROWS = 60
        val BLOCKED_COLOR = Color.parseColor("#EA580C")
    }
}
