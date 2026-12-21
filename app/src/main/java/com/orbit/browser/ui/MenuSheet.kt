package com.orbit.browser.ui

import android.content.Context
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.orbit.browser.R
import com.orbit.browser.databinding.ItemMenuBinding
import com.orbit.browser.databinding.ViewMenuNavBinding
import com.orbit.browser.databinding.ItemMenuZoomBinding

/**
 * Menü. Adres çubuğu alttayken (telefon) alttan açılan sayfa; üstteyken
 * (tablet, ya da telefonda üst düzen) ⋮ düğmesinin altında açılan menü —
 * Samsung Internet ve masaüstü tarayıcılar gibi. Tablette sayfa ekranın
 * altından açılıyor, ⋮ ise sağ üstte kalıyordu.
 */
class MenuSheet(private val context: Context) {

    data class Item(
        val id: Int,
        val iconRes: Int,
        val label: String,
        val enabled: Boolean = true,
        val active: Boolean = false,
        /** Doluysa satır "Yakınlaştır  −  %100  +" denetimi olarak çizilir. */
        val zoom: Zoom? = null
    )

    /**
     * Menünün en üstündeki ikon satırı: geri, ileri, yer imi, yenile.
     * Telefonda çubukta yer yok; ekran hareketiyle gezinenler "ileri"ye de
     * buradan ulaşır. `null` ise satır eklenmez (tablette düğmeler çubukta,
     * yer imi listede).
     */
    class Nav(
        val canGoBack: Boolean,
        val canGoForward: Boolean,
        val onBack: () -> Unit,
        val onForward: () -> Unit,
        /** Geri / ileri düğmesine uzun basma: sekme geçmişi. */
        val onBackLong: () -> Unit,
        val onForwardLong: () -> Unit,
        val canBookmark: Boolean,
        val bookmarked: Boolean,
        val onBookmark: () -> Unit,
        val canReload: Boolean,
        val onReload: () -> Unit
    )

    private fun navRow(nav: Nav, dismiss: () -> Unit): View {
        val b = ViewMenuNavBinding.inflate(LayoutInflater.from(context))
        val onSurface = com.google.android.material.color.MaterialColors.getColor(
            b.root, com.google.android.material.R.attr.colorOnSurface
        )
        val primary = com.google.android.material.color.MaterialColors.getColor(
            b.root, androidx.appcompat.R.attr.colorPrimary
        )
        fun bind(enabled: Boolean, button: android.widget.ImageButton, action: () -> Unit, tint: Int = onSurface) {
            button.setColorFilter(tint)
            button.imageAlpha = if (enabled) 255 else 97
            button.isEnabled = enabled
            button.setOnClickListener(if (enabled) View.OnClickListener { dismiss(); action() } else null)
        }
        bind(nav.canGoBack, b.menuNavBack, nav.onBack)
        bind(nav.canGoForward, b.menuNavForward, nav.onForward)
        if (nav.canGoBack) b.menuNavBack.setOnLongClickListener { dismiss(); nav.onBackLong(); true }
        if (nav.canGoForward) b.menuNavForward.setOnLongClickListener { dismiss(); nav.onForwardLong(); true }
        if (nav.bookmarked) {
            b.menuNavBookmark.setImageResource(R.drawable.ic_bookmark_filled)
            b.menuNavBookmark.contentDescription = context.getString(R.string.remove_bookmark)
        }
        bind(nav.canBookmark, b.menuNavBookmark, nav.onBookmark, if (nav.bookmarked) primary else onSurface)
        bind(nav.canReload, b.menuNavReload, nav.onReload)
        return b.root
    }

    /**
     * Menüdeki yakınlaştırma denetimi. [step] −1 / +1 ile bir basamak, 0 ile
     * %100'e döner ve yeni değeri verir. Düğmeler menüyü kapatmaz; kullanıcı
     * sayfanın büyüdüğünü menü açıkken görür.
     */
    class Zoom(val percent: Int, val step: (Int) -> Int)


    /** [header] doluysa listenin üstünde durur (bağlantı menüsünde adres). */
    fun show(items: List<Item>, nav: Nav? = null, header: View? = null, onPick: (Int) -> Unit) {
        val dialog = BottomSheetDialog(context)
        val density = context.resources.displayMetrics.density

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (12 * density).toInt(), 0, (16 * density).toInt())
        }

        val dragHandle = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((32 * density).toInt(), (4 * density).toInt()).apply {
                bottomMargin = (8 * density).toInt()
            }
            background = ContextCompat.getDrawable(context, R.drawable.bg_sheet_drag_handle)
        }
        root.addView(dragHandle)

        header?.let {
            root.addView(it, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            setHasFixedSize(true)
        }
        list.adapter = Adapter(items) { id ->
            dialog.dismiss()
            onPick(id)
        }
        val navView = nav?.let { navRow(it) { dialog.dismiss() } }
        if (navView == null) {
            root.addView(list)
        } else {
            // İkon satırı tutamacın hemen altında, listeden ayraçla ayrılır.
            // Uzun liste satırı ekran dışına itmesin diye sınırlandırılır.
            root.addView(navView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            root.addView(
                View(context).apply {
                    setBackgroundColor(com.google.android.material.color.MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOutlineVariant))
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, density.toInt().coerceAtLeast(1)).apply {
                    topMargin = (4 * density).toInt()
                    bottomMargin = (4 * density).toInt()
                }
            )
            list.measure(
                View.MeasureSpec.makeMeasureSpec(context.resources.displayMetrics.widthPixels, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val cap = (context.resources.displayMetrics.heightPixels * 0.9f - 100 * density).toInt()
            val h = minOf(list.measuredHeight, cap.coerceAtLeast((120 * density).toInt()))
            root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        }

        dialog.setContentView(root)
        // Tablet ve yatay ekranlarda `BottomSheetDialog` küçük bir "peek"
        // yüksekliğiyle açılıyor; menüde her satırın görünmesi için gerekli
        // sürükleme, tablette kullanıcıyı yorar. Aşağıdaki iki ayar sayfayı
        // yatay yerleşimlerde tümüyle açılmış olarak (skipCollapsed) gösterir
        // ve peek yüksekliğini fiili içeriğine eşitler.
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }

    /**
     * [anchor]'ın altında, sağ kenarına hizalı açılır menü. Pencerenin altına
     * sığmazsa liste kaydırılır.
     */
    fun showAsDropdown(anchor: View, items: List<Item>, nav: Nav? = null, onPick: (Int) -> Unit) {
        val density = context.resources.displayMetrics.density
        val width = (MENU_WIDTH_DP * density).toInt()
        val margin = (8 * density).toInt()

        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(0, margin, 0, margin)
            clipToPadding = false
        }
        lateinit var popup: android.widget.PopupWindow
        list.adapter = Adapter(items) { id ->
            popup.dismiss()
            onPick(id)
        }
        val exactWidth = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val unbounded = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        list.measure(exactWidth, unbounded)

        // Düğmenin altından pencerenin görünür altına kadar olan yer.
        val frame = android.graphics.Rect()
        anchor.getWindowVisibleDisplayFrame(frame)
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val available = frame.bottom - (loc[1] + anchor.height) - margin
        val maxHeight = available.coerceAtLeast(margin * 12)

        // Üst düzende menü yukarıdan açılır; ikon satırı yine en üstte.
        // Liste kalan yerle sınırlanır.
        val navView = nav?.let { navRow(it) { popup.dismiss() } }
        val content: View
        val height: Int
        if (navView == null) {
            content = list
            height = minOf(list.measuredHeight, maxHeight)
        } else {
            navView.measure(exactWidth, unbounded)
            val listHeight = minOf(list.measuredHeight, (maxHeight - navView.measuredHeight).coerceAtLeast(margin * 8))
            content = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(navView, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = margin / 2
                })
                addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight))
            }
            height = navView.measuredHeight + margin / 2 + listHeight
        }

        popup = android.widget.PopupWindow(content, width, height, true).apply {
            // Şekilli zemin hem rengi hem de gölgenin yuvarlak sınırını verir;
            // zemin olmadan eski API'lerde dışarı dokununca kapanmıyor.
            setBackgroundDrawable(ContextCompat.getDrawable(context, R.drawable.bg_popup_menu))
            elevation = 8 * density
            isOutsideTouchable = true
        }
        popup.showAsDropDown(anchor, 0, 0, Gravity.END)
    }

    private companion object {
        const val MENU_WIDTH_DP = 280
    }

    private class Adapter(
        val items: List<Item>,
        val onPick: (Int) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int) =
            if (items[position].zoom != null) TYPE_ZOOM else TYPE_ITEM

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_ZOOM) {
                ZoomHolder(ItemMenuZoomBinding.inflate(inflater, parent, false))
            } else {
                Holder(ItemMenuBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val item = items[position]
            if (holder is ZoomHolder) {
                bindZoom(holder, item)
                return
            }
            holder as Holder
            holder.binding.menuIcon.setImageResource(item.iconRes)
            holder.binding.menuLabel.text = item.label
            holder.itemView.isEnabled = item.enabled
            holder.itemView.alpha = if (item.enabled) 1f else 0.38f

            if (item.active) {
                holder.binding.menuBadge.visibility = View.VISIBLE
                holder.binding.menuBadge.setImageResource(R.drawable.ic_bookmark_filled)
                val tintPrimary = com.google.android.material.color.MaterialColors.getColor(
                    holder.itemView, androidx.appcompat.R.attr.colorPrimary
                )
                holder.binding.menuBadge.setColorFilter(tintPrimary)
            } else {
                holder.binding.menuBadge.visibility = View.GONE
            }

            val tint = com.google.android.material.color.MaterialColors.getColor(
                holder.itemView, com.google.android.material.R.attr.colorOnSurface
            )
            holder.binding.menuIcon.setColorFilter(tint)

            holder.itemView.setOnClickListener(
                if (item.enabled) View.OnClickListener { onPick(item.id) } else null
            )
        }

        private fun bindZoom(holder: ZoomHolder, item: Item) {
            val zoom = item.zoom ?: return
            val b = holder.binding
            val context = b.root.context
            val tint = com.google.android.material.color.MaterialColors.getColor(
                b.root, com.google.android.material.R.attr.colorOnSurface
            )
            b.zoomIcon.setColorFilter(tint)
            b.zoomOut.setColorFilter(tint)
            b.zoomIn.setColorFilter(tint)
            b.zoomLabel.text = item.label
            b.root.alpha = if (item.enabled) 1f else 0.38f

            fun show(percent: Int) {
                b.zoomValue.text = context.getString(R.string.zoom_percent, percent)
                val levels = com.orbit.browser.data.Prefs.PAGE_ZOOM_LEVELS
                b.zoomOut.isEnabled = item.enabled && percent > levels.first()
                b.zoomIn.isEnabled = item.enabled && percent < levels.last()
                b.zoomOut.alpha = if (b.zoomOut.isEnabled) 1f else 0.38f
                b.zoomIn.alpha = if (b.zoomIn.isEnabled) 1f else 0.38f
            }
            show(zoom.percent)
            b.zoomValue.isEnabled = item.enabled
            b.zoomOut.setOnClickListener { show(zoom.step(-1)) }
            b.zoomIn.setOnClickListener { show(zoom.step(1)) }
            b.zoomValue.setOnClickListener { show(zoom.step(0)) }
        }

        override fun getItemCount() = items.size

        companion object {
            const val TYPE_ITEM = 0
            const val TYPE_ZOOM = 1
        }
    }

    private class Holder(val binding: ItemMenuBinding) : RecyclerView.ViewHolder(binding.root)

    private class ZoomHolder(val binding: ItemMenuZoomBinding) : RecyclerView.ViewHolder(binding.root)
}
