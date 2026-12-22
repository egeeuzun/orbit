package com.orbit.browser.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.orbit.browser.R
import com.orbit.browser.browser.Tab
import com.orbit.browser.databinding.ItemSuggestionBinding

/** Adres çubuğunun tek öneri satırı. */
data class Suggestion(
    val type: Type,
    val title: String,
    /** Gidilecek adres; pano satırında boştur, içerik ancak dokununca okunur. */
    val url: String = "",
    val subtitle: String = "",
    /** Yalnız [Type.TAB]: geçilecek açık sekme. */
    val tab: Tab? = null,
    /** Doldurma okunun çubuğa yazacağı metin; null ise ok gösterilmez. */
    val fill: String? = null
) {
    enum class Type(val icon: Int) {
        TAB(R.drawable.ic_tabs),
        BOOKMARK(R.drawable.ic_bookmark),
        HISTORY(R.drawable.ic_history),
        SEARCH(R.drawable.ic_search),
        CLIP_LINK(R.drawable.ic_globe),
        CLIP_TEXT(R.drawable.ic_copy)
    }
}

/** [EntryAdapter]'dan ayrı: o liste ekranlarında da kullanılıyor, satırları farklı. */
class SuggestionAdapter(
    private val onClick: (Suggestion) -> Unit,
    private val onFill: (String) -> Unit
) : RecyclerView.Adapter<SuggestionAdapter.Holder>() {

    private val items = ArrayList<Suggestion>()

    fun submit(newItems: List<Suggestion>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(ItemSuggestionBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        val row = holder.binding
        row.suggestionIcon.setImageResource(item.type.icon)
        row.suggestionTitle.text = item.title
        row.suggestionSubtitle.text = item.subtitle
        row.suggestionSubtitle.visibility = if (item.subtitle.isEmpty()) View.GONE else View.VISIBLE
        val fill = item.fill
        row.suggestionFill.visibility = if (fill == null) View.GONE else View.VISIBLE
        row.suggestionFill.setOnClickListener(if (fill == null) null else View.OnClickListener { onFill(fill) })
        holder.itemView.setOnClickListener { onClick(item) }
    }

    override fun getItemCount(): Int = items.size

    class Holder(val binding: ItemSuggestionBinding) : RecyclerView.ViewHolder(binding.root)
}
