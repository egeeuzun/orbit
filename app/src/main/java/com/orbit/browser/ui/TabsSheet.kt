package com.orbit.browser.ui

import android.content.Context
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.orbit.browser.R
import com.orbit.browser.browser.FaviconStore
import com.orbit.browser.browser.Tab
import android.content.res.ColorStateList
import android.graphics.Bitmap
import androidx.core.widget.ImageViewCompat
import com.google.android.material.color.MaterialColors
import com.orbit.browser.databinding.ItemTabBinding
import com.orbit.browser.util.UrlUtils

/**
 * Sekme listesi: Google Chrome tarzı alt sayfa sekmeler menüsü.
 */
class TabsSheet(
    private val context: Context,
    /** Canlı sekme listesi ve geçerli sekme; kapatmadan sonra yeniden okunur. */
    private val tabs: () -> List<Tab>,
    private val current: () -> Tab?,
    private val onSelect: (Tab) -> Unit,
    private val onClose: (Tab) -> Unit,
    private val onNew: (incognito: Boolean) -> Unit,
    private val onCloseAll: () -> Unit,
    private val canReopen: () -> Boolean,
    private val onReopen: () -> Unit
) {

    fun show() {
        val dialog = BottomSheetDialog(context)
        val density = context.resources.displayMetrics.density

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
        }

        val dragHandle = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((32 * density).toInt(), (4 * density).toInt()).apply {
                bottomMargin = (8 * density).toInt()
            }
            background = ContextCompat.getDrawable(context, R.drawable.bg_sheet_drag_handle)
        }
        root.addView(dragHandle)

        val header = TextView(context).apply {
            text = context.getString(R.string.open_tabs_count, tabs().size)
            textSize = 15f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(com.google.android.material.color.MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, 0))
            setPadding((20 * density).toInt(), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        // "Tüm sekmeleri kapat" bilerek gömülü: başlıktaki ⋮ menüsünde durur ve
        // onay ister. Alttaki "Yeni sekme" düğmelerinin ya da satırlardaki ✕'lerin
        // yanına konsaydı yanlışlıkla basılıp bütün oturum gidebilirdi.
        val more = android.widget.ImageButton(context).apply {
            setImageResource(R.drawable.ic_more)
            ImageViewCompat.setImageTintList(this, ColorStateList.valueOf(
                MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0)))
            val outValue = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, outValue, true)
            setBackgroundResource(outValue.resourceId)
            contentDescription = context.getString(R.string.menu)
            val pad = (9 * density).toInt()
            setPadding(pad, pad, pad, pad)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams((40 * density).toInt(), (40 * density).toInt()).apply {
                marginEnd = (12 * density).toInt()
            }
            setOnClickListener { anchor ->
                androidx.appcompat.widget.PopupMenu(context, anchor).apply {
                    val reopen = menu.add(R.string.reopen_closed_tab).setEnabled(canReopen())
                    menu.add(R.string.close_all_tabs)
                    setOnMenuItemClickListener { item ->
                        if (item === reopen) {
                            onReopen()
                            dialog.dismiss()
                        } else {
                            confirmCloseAll(dialog)
                        }
                        true
                    }
                }.show()
            }
        }
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (4 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(header)
            addView(more)
        }
        root.addView(headerRow)

        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val adapter = Adapter(
            items = ArrayList(tabs()),
            current = current(),
            onSelect = { tab ->
                onSelect(tab)
                dialog.dismiss()
            },
            onClose = { tab, position, self ->
                onClose(tab)
                // Liste ve başlık TabManager'ın gerçek durumundan yeniden
                // kurulur. Eskiden başlık açılışta bir kez yazılıyordu ve
                // sekme kapatılınca "2 Açık Sekme" olarak kalıyordu; geçerli
                // sekme kapatıldığında yerine geçen sekme de vurgulanmıyordu.
                val live = tabs()
                val oldCurrent = self.current
                self.current = current()
                self.items.removeAt(position)
                if (self.items == live) {
                    self.notifyItemRemoved(position)
                    if (oldCurrent !== self.current) {
                        val i = self.items.indexOf(self.current)
                        if (i >= 0) self.notifyItemChanged(i)
                    }
                } else {
                    // Son sekme kapandı ve yerine yeni başlangıç sekmesi açıldı.
                    self.items.clear()
                    self.items.addAll(live)
                    self.notifyDataSetChanged()
                }
                header.text = context.getString(R.string.open_tabs_count, live.size)
                if (self.items.isEmpty()) dialog.dismiss()
            }
        )
        list.adapter = adapter
        root.addView(list)

        val actionsLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((16 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), 0)
        }

        actionsLayout.addView(actionButton(context, R.string.new_tab, false) {
            onNew(false)
            dialog.dismiss()
        })
        actionsLayout.addView(actionButton(context, R.string.new_incognito_tab, true) {
            onNew(true)
            dialog.dismiss()
        })
        root.addView(actionsLayout)

        dialog.setContentView(root)
        // Yatay ve tablet yerleşiminde sekme listesi peek yüksekliğine
        // sıkışıp yalnızca birkaç satır gösteriyor; genişletilmiş açılış
        // sürüklemeye gerek bırakmıyor.
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }

    private fun confirmCloseAll(sheet: BottomSheetDialog) {
        val count = tabs().size
        androidx.appcompat.app.AlertDialog.Builder(context)
            .setTitle(R.string.close_all_tabs)
            .setMessage(context.resources.getQuantityString(R.plurals.close_all_tabs_confirm, count, count))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.close_all_tabs_action) { _, _ ->
                onCloseAll()
                sheet.dismiss()
            }
            .show()
    }

    private fun actionButton(context: Context, textRes: Int, isIncognito: Boolean, onClick: () -> Unit): View {
        val density = context.resources.displayMetrics.density
        val tv = TextView(context).apply {
            text = (if (isIncognito) "🕶 " else "+ ") + context.getString(textRes)
            textSize = 13f
            setTypeface(null, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_google_status_pill)
            setPadding((16 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), (10 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = if (!isIncognito) (8 * density).toInt() else 0
            }
            setOnClickListener { onClick() }
        }
        return tv
    }

    private class Adapter(
        val items: ArrayList<Tab>,
        var current: Tab?,
        val onSelect: (Tab) -> Unit,
        val onClose: (Tab, Int, Adapter) -> Unit
    ) : RecyclerView.Adapter<Holder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemTabBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val tab = items[position]
            // Gizli sekme artık ikonuyla belli; başlıktaki emoji gereksiz.
            val prefix = ""
            bindIcon(holder, tab)
            // Başlangıç sekmesinin iç adresi (orbit://home) kullanıcıya gösterilmez.
            val ctx = holder.itemView.context
            holder.binding.tabTitle.text = prefix + if (tab.showsHome) {
                ctx.getString(R.string.new_tab)
            } else {
                UrlUtils.titleOrHost(tab.shownTitle, tab.shownUrl)
            }
            holder.binding.tabUrl.text = if (tab.showsHome) "" else UrlUtils.forDisplay(tab.shownUrl)

            val isActive = tab === current
            holder.binding.tabContainer.setBackgroundResource(
                if (isActive) R.drawable.bg_tab_item_active else R.drawable.bg_tab_item_normal
            )
            holder.itemView.alpha = if (isActive) 1f else 0.85f

            holder.itemView.setOnClickListener { onSelect(tab) }
            holder.binding.tabClose.setOnClickListener {
                val index = holder.bindingAdapterPosition
                if (index != RecyclerView.NO_POSITION) onClose(items[index], index, this)
            }
        }

        override fun getItemCount() = items.size

        /** Sekme şeridiyle aynı kaynaklar: canlı sayfanın ikonu, sonra [FaviconStore]. */
        private fun bindIcon(holder: Holder, tab: Tab) {
            val icon = holder.binding.tabIcon
            val ctx = icon.context
            val host = UrlUtils.host(tab.shownUrl)
            holder.iconHost = host
            fun placeholder(res: Int) {
                ImageViewCompat.setImageTintList(
                    icon, ColorStateList.valueOf(
                        MaterialColors.getColor(icon, com.google.android.material.R.attr.colorOnSurfaceVariant)
                    )
                )
                icon.setImageResource(res)
            }
            fun favicon(b: Bitmap) {
                ImageViewCompat.setImageTintList(icon, null)
                icon.setImageBitmap(b)
            }
            when {
                tab.incognito -> placeholder(R.drawable.ic_incognito)
                tab.showsHome -> placeholder(R.drawable.ic_home)
                host.isEmpty() -> placeholder(R.drawable.ic_globe)
                else -> {
                    val live = tab.webView?.favicon ?: FaviconStore.cached(host)
                    if (live != null) {
                        favicon(live)
                    } else {
                        placeholder(R.drawable.ic_globe)
                        val px = (24 * ctx.resources.displayMetrics.density).toInt()
                        FaviconStore.iconAsync(ctx, host, px) { bitmap ->
                            // Görünüm bu arada başka sekmeye bağlandıysa atılır.
                            if (bitmap != null && holder.iconHost == host) favicon(bitmap)
                        }
                    }
                }
            }
        }
    }

    private class Holder(val binding: ItemTabBinding) : RecyclerView.ViewHolder(binding.root) {
        var iconHost: String = ""
    }
}
