package com.orbit.browser.ui

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.appcompat.widget.PopupMenu
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import com.orbit.browser.browser.FaviconStore
import com.orbit.browser.data.BrowserDb
import com.orbit.browser.data.Prefs
import com.orbit.browser.databinding.ItemBookmarkChipBinding
import com.orbit.browser.util.UrlUtils

/**
 * Tablet yer imleri çubuğu: masaüstü Chrome'daki gibi adres çubuğunun hemen
 * altında yatay kayan tek satır.
 *
 * Yer imi yoksa ya da kullanıcı kapattıysa ([Prefs.bookmarksBar]) hiç yer
 * kaplamaz. Liste arka planda okunur ve [MAX_ITEMS] ile sınırlıdır; gerisi
 * sondaki "Tüm yer imleri" girdisinden açılır. Faviconlar sekme şeridi ve
 * başlangıç ekranıyla aynı [FaviconStore] önbelleğini ve boyutu kullanır.
 */
class BookmarksBar(
    private val list: RecyclerView,
    private val db: BrowserDb,
    private val prefs: Prefs,
    private val actions: Actions
) {

    interface Actions {
        /** Gizli sekmedeyken normal "yeni sekmede aç" önerilmez. */
        val inPrivateTab: Boolean
        fun open(entry: BrowserDb.Entry)
        fun openInNewTab(entry: BrowserDb.Entry)
        fun openInPrivateTab(entry: BrowserDb.Entry)
        fun delete(entry: BrowserDb.Entry)
        fun showAll()
        /** Kullanıcı çubuğu kendi menüsünden kapattı. */
        fun onHidden()
    }

    private val context = list.context
    private val iconTargetPx =
        (HomeView.ICON_DP * context.resources.displayMetrics.density).toInt()
    private val placeholderTint = ColorStateList.valueOf(
        MaterialColors.getColor(list, com.google.android.material.R.attr.colorOnSurfaceVariant)
    )

    private val adapter = Adapter()
    private var items: List<BrowserDb.Entry> = emptyList()
    private var hasMore = false

    /**
     * Öneri paneli açıkken çubuk çekilir: panel, Chrome'daki gibi doğrudan
     * adres çubuğundan sarkar, araya yer imleri girmez.
     */
    var covered = false
        set(value) {
            if (field == value) return
            field = value
            applyVisibility()
        }

    init {
        list.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        list.adapter = adapter
        list.itemAnimator = null
        list.setHasFixedSize(true)
    }

    /**
     * Yer imlerini yeniden okur ve görünürlüğü ayarlar. Okuma, yazımlarla
     * aynı sırada beklediği için önceden istenmiş ekleme/silmeyi hep görür.
     */
    fun refresh() {
        applyVisibility()
        if (!prefs.bookmarksBar) return
        db.bookmarksAsync(MAX_ITEMS + 1) { found ->
            val more = found.size > MAX_ITEMS
            val shown = if (more) found.subList(0, MAX_ITEMS) else found
            if (shown != items || more != hasMore) {
                items = shown
                hasMore = more
                adapter.notifyDataSetChanged()
            }
            applyVisibility()
        }
    }

    /** Sayfa ikonu geldiğinde aynı sitenin görünen yer imlerine anında konur. */
    fun onIcon(host: String, icon: Bitmap) {
        if (host.isEmpty()) return
        for (i in 0 until list.childCount) {
            val holder = list.getChildViewHolder(list.getChildAt(i)) as? Holder ?: continue
            if (holder.iconHost == host) holder.binding.chipIcon.setFavicon(icon)
        }
    }

    private fun applyVisibility() {
        val visibility =
            if (prefs.bookmarksBar && items.isNotEmpty() && !covered) View.VISIBLE else View.GONE
        if (list.visibility != visibility) list.visibility = visibility
    }

    private fun showMenu(anchor: View, entry: BrowserDb.Entry?) {
        val options = ArrayList<Int>()
        if (entry != null) {
            if (!actions.inPrivateTab) options.add(R.string.link_open_new_tab)
            options.add(R.string.link_open_private_tab)
            options.add(R.string.link_copy)
            options.add(R.string.link_share)
            options.add(R.string.entry_edit)
            options.add(R.string.entry_delete)
        }
        options.add(R.string.bookmarks_bar_hide)
        PopupMenu(context, anchor).apply {
            options.forEachIndexed { i, res -> menu.add(0, res, i, res) }
            setOnMenuItemClickListener { item ->
                if (item.itemId == R.string.bookmarks_bar_hide) {
                    prefs.bookmarksBar = false
                    applyVisibility()
                    actions.onHidden()
                } else if (entry != null) {
                    when (item.itemId) {
                        R.string.link_open_new_tab -> actions.openInNewTab(entry)
                        R.string.link_open_private_tab -> actions.openInPrivateTab(entry)
                        R.string.link_copy -> LinkActions.copy(context, entry.url)
                        R.string.link_share -> LinkActions.share(context, entry.url, entry.title)
                        // Çubuk, yazımın ardından dinleyiciyle yenilenir.
                        R.string.entry_edit -> BookmarkEditor.show(context, db, entry)
                        R.string.entry_delete -> actions.delete(entry)
                    }
                }
                true
            }
        }.show()
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {

        override fun getItemCount() = items.size + if (hasMore) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val holder = Holder(
                ItemBookmarkChipBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            )
            holder.itemView.setOnClickListener {
                val entry = holder.entry
                if (entry != null) actions.open(entry) else actions.showAll()
            }
            holder.itemView.setOnLongClickListener {
                showMenu(it, holder.entry)
                true
            }
            return holder
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            // Listenin sonundaki fazladan girdi "Tüm yer imleri"dir.
            val entry = items.getOrNull(position)
            holder.entry = entry
            val title = if (entry == null) {
                context.getString(R.string.bookmarks_bar_all)
            } else {
                UrlUtils.titleOrHost(entry.title, entry.url)
            }
            holder.binding.chipTitle.text = title
            holder.itemView.contentDescription = title
            bindIcon(holder, entry)
        }

        private fun bindIcon(holder: Holder, entry: BrowserDb.Entry?) {
            val icon = holder.binding.chipIcon
            val host = if (entry == null) "" else UrlUtils.host(entry.url)
            holder.iconHost = host
            val cached = if (host.isEmpty()) null else FaviconStore.cached(host)
            if (cached != null) {
                icon.setFavicon(cached)
                return
            }
            ImageViewCompat.setImageTintList(icon, placeholderTint)
            icon.setImageResource(if (entry == null) R.drawable.ic_bookmarks else R.drawable.ic_globe)
            if (host.isEmpty()) return
            FaviconStore.iconAsync(context, host, iconTargetPx) { bitmap ->
                // Görünüm bu arada başka bir yer imine bağlandıysa atılır.
                if (bitmap != null && holder.iconHost == host) icon.setFavicon(bitmap)
            }
        }
    }

    private fun ImageView.setFavicon(bitmap: Bitmap) {
        // Yer tutucu tema rengine boyanır; favicon renkli kalmalı.
        ImageViewCompat.setImageTintList(this, null)
        setImageBitmap(bitmap)
    }

    private class Holder(val binding: ItemBookmarkChipBinding) : RecyclerView.ViewHolder(binding.root) {
        /** `null`: "Tüm yer imleri" girdisi. */
        var entry: BrowserDb.Entry? = null
        var iconHost: String = ""
    }

    private companion object {
        /** Binlerce içe aktarılmış yer iminde de okuma ve kaydırma ucuz kalsın. */
        const val MAX_ITEMS = 50
    }
}
