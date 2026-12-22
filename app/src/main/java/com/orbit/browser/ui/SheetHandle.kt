package com.orbit.browser.ui

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.orbit.browser.R

/** Alt sayfaların tepesindeki tutamaç; sayfanın içeriğinden önce çağrılır. */
internal fun LinearLayout.addSheetHandle() {
    val d = resources.displayMetrics.density
    setPadding(paddingLeft, (12 * d).toInt(), paddingRight, paddingBottom)
    addView(View(context).apply { setBackgroundResource(R.drawable.bg_sheet_drag_handle) },
        LinearLayout.LayoutParams((32 * d).toInt(), (4 * d).toInt()).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = (16 * d).toInt()
        })
}
