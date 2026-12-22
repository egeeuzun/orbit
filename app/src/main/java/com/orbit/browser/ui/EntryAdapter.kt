package com.orbit.browser.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import com.orbit.browser.R
import com.orbit.browser.data.BrowserDb
import com.orbit.browser.databinding.ItemEntryBinding
import com.orbit.browser.util.UrlUtils

/**
 * Geçmiş, yer imleri ve adres çubuğu önerileri için ortak liste.
 *
 * [sectionOf] verilirse başlığı değişen her girdinin önüne bir başlık satırı
 * girer (geçmişteki tarih başlıkları); girdiler o sıraya göre dizili gelmeli.
 */
class EntryAdapter(
    private val onClick: (BrowserDb.Entry) -> Unit,
    private val onLongClick: ((BrowserDb.Entry) -> Unit)? = null,
    private val sectionOf: ((BrowserDb.Entry) -> String)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** Başlık satırları `String`, girdiler [BrowserDb.Entry]. */
    private val rows = ArrayList<Any>()

    fun submit(newItems: List<BrowserDb.Entry>) {
        rows.clear()
        addRows(newItems)
        notifyDataSetChanged()
    }

    /** Sonraki sayfa: var olan satırlar yeniden bağlanmaz. */
    fun append(newItems: List<BrowserDb.Entry>) {
        val start = rows.size
        addRows(newItems)
        notifyItemRangeInserted(start, rows.size - start)
    }

    /** Tek girdiyi (boş kalan başlığıyla) çıkarır; kaydırma konumu korunur. */
    fun remove(url: String) {
        val index = rows.indexOfFirst { it is BrowserDb.Entry && it.url == url }
        if (index < 0) return
        rows.removeAt(index)
        notifyItemRemoved(index)
        val header = index - 1
        if (rows.getOrNull(header) is String && (index == rows.size || rows[index] is String)) {
            rows.removeAt(header)
            notifyItemRemoved(header)
        }
    }

    private fun addRows(newItems: List<BrowserDb.Entry>) {
        val sectionOf = sectionOf
        if (sectionOf == null) {
            rows.addAll(newItems)
            return
        }
        var last = (rows.lastOrNull() as? BrowserDb.Entry)?.let(sectionOf)
        for (entry in newItems) {
            val section = sectionOf(entry)
            if (section != last) {
                rows.add(section)
                last = section
            }
            rows.add(entry)
        }
    }

    override fun getItemViewType(position: Int): Int =
        if (rows[position] is String) TYPE_HEADER else TYPE_ENTRY

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        if (viewType == TYPE_HEADER) {
            val view = inflater.inflate(R.layout.item_entry_header, parent, false)
            ViewCompat.setAccessibilityHeading(view, true)
            return HeaderHolder(view)
        }
        return Holder(ItemEntryBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val row = rows[position]
        if (holder !is Holder) {
            (holder.itemView as TextView).text = row as String
            return
        }
        val entry = row as BrowserDb.Entry
        holder.binding.entryTitle.text = UrlUtils.titleOrHost(entry.title, entry.url)
        holder.binding.entryUrl.text = UrlUtils.forDisplay(entry.url)
        holder.itemView.setOnClickListener { onClick(entry) }
        if (onLongClick != null) {
            holder.itemView.setOnLongClickListener { onLongClick.invoke(entry); true }
        } else {
            holder.itemView.setOnLongClickListener(null)
            holder.itemView.isLongClickable = false
        }
    }

    override fun getItemCount(): Int = rows.size

    class Holder(val binding: ItemEntryBinding) : RecyclerView.ViewHolder(binding.root)

    private class HeaderHolder(view: View) : RecyclerView.ViewHolder(view)

    private companion object {
        const val TYPE_ENTRY = 0
        const val TYPE_HEADER = 1
    }
}
