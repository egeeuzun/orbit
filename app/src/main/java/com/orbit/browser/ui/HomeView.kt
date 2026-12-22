package com.orbit.browser.ui

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.orbit.browser.R
import com.orbit.browser.browser.FaviconStore
import com.orbit.browser.data.BrowserDb
import com.orbit.browser.data.Prefs
import com.orbit.browser.databinding.ItemShortcutBinding
import com.orbit.browser.databinding.ViewHomeBinding
import com.orbit.browser.util.UrlUtils

/**
 * Yeni sekmede görünen başlangıç ekranı: uygulama adı, koruma durumu ve
 * kısayol ızgarası. Bir web sayfası değil, düz görünüm — boş sekme için
 * WebView oluşturma maliyeti doğmaz.
 *
 * Izgara iki kaynağı birleştirir: önce kullanıcının elle eklediği sabit
 * kısayollar ([Prefs.pinnedShortcuts]), sonra geçmişten türeyen "en çok
 * ziyaret edilenler" — kullanıcının kaldırdıkları ([Prefs.hiddenShortcutHosts])
 * ve zaten sabitlenmiş olanlar çıkarılarak. Sonda yeni kısayol eklemek için
 * bir "+" kutucuğu durur.
 */
class HomeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val binding: ViewHomeBinding
    private val adapter = ShortcutAdapter()
    private val prefs = Prefs(context)

    var onShortcutClick: ((String) -> Unit)? = null

    /** Kısayola uzun basıldı; ikinci parametre kısayolun elle eklenmiş olduğunu söyler. */
    var onShortcutLongClick: ((BrowserDb.Entry, Boolean) -> Unit)? = null

    /** Izgaranın sonundaki "+" kutucuğuna dokunuldu. */
    var onAddShortcut: (() -> Unit)? = null

    var onSearchBoxClick: (() -> Unit)? = null

    /** Arama kutusunun sonundaki QR düğmesi. */
    var onQrClick: (() -> Unit)? = null

    /** Ekran genişliğine göre değişen kısayol sütunu sayısı (telefon 4,
     *  tablet 6, büyük tablet 8). */
    private val columns: Int = context.resources.getInteger(R.integer.home_shortcut_columns)

    /** Kutucuk ikonunun piksel boyu; favicon dosyası buna göre örneklenerek çözülür. */
    private val iconTargetPx: Int = (ICON_DP * context.resources.displayMetrics.density).toInt()

    init {
        orientation = VERTICAL
        setBackgroundColor(
            com.google.android.material.color.MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurface
            )
        )
        binding = ViewHomeBinding.inflate(LayoutInflater.from(context), this)
        binding.shortcutGrid.layoutManager = GridLayoutManager(context, columns)
        binding.shortcutGrid.adapter = adapter
        binding.shortcutGrid.setHasFixedSize(true)
        // Bütün kutucuklar aynı anda ekranda; varsayılan 5'lik havuz her
        // tazelemede kalanların yeniden şişirilmesi demekti.
        binding.shortcutGrid.recycledViewPool.setMaxRecycledViews(0, columns * 4)
        binding.homeSearchBox.setOnClickListener { onSearchBoxClick?.invoke() }
        binding.homeQr.setOnClickListener { onQrClick?.invoke() }
    }

    // ---------------------------------------------------------- arka plan fotoğrafı

    /** Çizilen fotoğraf ve hangi sürümden çözüldüğü. */
    private var bgBitmap: android.graphics.Bitmap? = null
    private var bgStamp = 0L
    private var bgLoading = 0L
    private val bgMatrix = android.graphics.Matrix()
    private val bgPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

    /** Yazılar okunsun diye fotoğrafın üstüne yüzey renginde yarı saydam katman. */
    private val bgScrim: Int = androidx.core.graphics.ColorUtils.setAlphaComponent(
        com.google.android.material.color.MaterialColors.getColor(
            this, com.google.android.material.R.attr.colorSurface
        ), 150
    )

    /**
     * Ayardaki fotoğrafı (değiştiyse) arka planda çözer. Görünmüyorken ya da
     * boyutu henüz yokken bir şey yapmaz; [onVisibilityChanged] ve
     * [onSizeChanged] tekrar çağırır.
     */
    private fun updateBackground() {
        val stamp = prefs.homeBackgroundStamp
        if (stamp == 0L) {
            if (bgBitmap != null) { bgBitmap = null; bgStamp = 0L; invalidate() }
            return
        }
        if (stamp == bgStamp && bgBitmap != null) return
        if (visibility != View.VISIBLE || width == 0 || height == 0 || bgLoading == stamp) return
        bgLoading = stamp
        // Ekranın yarı çözünürlüğü yeter: üstünde katman var, bellek dörtte bir.
        val w = width / 2
        val h = height / 2
        val app = context.applicationContext
        Thread({
            val bmp = com.orbit.browser.data.HomeBackground.load(app, w, h)
            post {
                if (bgLoading == stamp) bgLoading = 0L
                if (prefs.homeBackgroundStamp != stamp || visibility != View.VISIBLE) return@post
                bgBitmap = bmp
                bgStamp = stamp
                updateBgMatrix()
                invalidate()
            }
        }, "home-bg").start()
    }

    /** Ekranı tamamen kaplayacak şekilde ortadan kırpar (centerCrop). */
    private fun updateBgMatrix() {
        val b = bgBitmap ?: return
        if (width == 0 || height == 0) return
        val scale = maxOf(width.toFloat() / b.width, height.toFloat() / b.height)
        bgMatrix.setScale(scale, scale)
        bgMatrix.postTranslate((width - b.width * scale) / 2f, (height - b.height * scale) / 2f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateBgMatrix()
        updateBackground()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView !== this) return
        if (visibility == View.VISIBLE) {
            updateBackground()
        } else if (bgBitmap != null) {
            // Sayfa açıkken fotoğraf bellekte durmasın; geri dönünce yeniden çözülür.
            bgBitmap = null
            bgStamp = 0L
        }
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        bgBitmap?.let {
            canvas.drawBitmap(it, bgMatrix, bgPaint)
            canvas.drawColor(bgScrim)
        }
        super.dispatchDraw(canvas)
    }

    /** Motor durumu satırı; boşsa yerine "geçmiş yok" metni gösterilir. */
    private var status: String = ""

    fun setStatus(text: String) {
        status = text
        // Aynı metni yeniden atamak da TextView'i ölçüp çizdirir; sık
        // çağrılan arayüz tazelemesinde değişmemişse dokunulmaz.
        if (text.isNotEmpty() && binding.homeStatus.text.toString() != text) {
            binding.homeStatus.text = text
        }
    }

    fun setSearchHint(hint: String) {
        if (binding.homeSearchHint.text.toString() != hint) {
            binding.homeSearchHint.text = hint
        }
    }

    /**
     * Kısayolları tazeler. Sorgu arka planda: başlangıç ekranı yeni sekmede
     * hemen görünmeli, geçmiş büyüdükçe uzayan bir SQLite okumasını
     * beklememeli.
     */
    fun refresh(db: BrowserDb) {
        updateBackground()
        val pinned = prefs.pinnedShortcuts
        val hidden = prefs.hiddenShortcutHosts
        val pinnedHosts = HashSet<String>(pinned.size * 2)
        for (entry in pinned) pinnedHosts.add(UrlUtils.host(entry.url))
        db.topSitesAsync(columns * 3) { sites ->
            // Kaldırılan ve zaten sabitlenmiş siteler geçmiş listesinden düşer.
            val auto = ArrayList<BrowserDb.Entry>(sites.size)
            for (site in sites) {
                val host = UrlUtils.host(site.url)
                if (host in hidden || host in pinnedHosts) continue
                auto.add(site)
            }
            adapter.submit(pinned, auto)
            binding.homeStatus.visibility = View.VISIBLE
            if (pinned.isEmpty() && auto.isEmpty() && status.isEmpty()) {
                binding.homeStatus.text = context.getString(R.string.home_empty)
            }
        }
    }

    private inner class ShortcutAdapter : RecyclerView.Adapter<Holder>() {
        private val items = ArrayList<BrowserDb.Entry>()

        /** Listenin başındaki kaç kayıt elle eklenmiş kısayol; gerisi geçmişten. */
        private var pinnedCount = 0

        fun submit(pinned: List<BrowserDb.Entry>, auto: List<BrowserDb.Entry>) {
            if (pinnedCount == pinned.size && items == pinned + auto) {
                // Liste aynı: kutucuklar yerinde kalır, yalnızca bu arada
                // inmiş olabilecek simgeler sorulur.
                notifyItemRangeChanged(0, items.size, ICON_ONLY)
                return
            }
            items.clear()
            items.addAll(pinned)
            items.addAll(auto)
            pinnedCount = pinned.size
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemShortcutBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            val host = holder.host
            if (host == null || payloads.isEmpty() || payloads.any { it !== ICON_ONLY }) {
                onBindViewHolder(holder, position)
                return
            }
            // Görünen simge, yenisi hazır olana kadar silinmez.
            val cached = FaviconStore.cached(host)
            if (cached != null) showIcon(holder, cached) else loadIcon(holder, host)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            if (position == items.size) {
                bindAddTile(holder)
                return
            }
            val entry = items[position]
            val pinned = position < pinnedCount
            // Elle eklenen kısayolda kullanıcının verdiği ad, geçmişten
            // türeyende alan adı gösterilir.
            val label = if (pinned && entry.title.isNotBlank()) {
                entry.title
            } else {
                UrlUtils.forDisplay(entry.url).substringBefore('/')
            }
            holder.binding.shortcutInitial.text = label.take(1).uppercase()
            holder.binding.shortcutLabel.text = label
            bindIcon(holder, UrlUtils.host(entry.url))
            holder.itemView.isLongClickable = true
            holder.itemView.setOnClickListener { onShortcutClick?.invoke(entry.url) }
            holder.itemView.setOnLongClickListener {
                onShortcutLongClick?.invoke(entry, pinned)
                true
            }
        }

        /**
         * Kutucuğun faviconu. Önbellekteyse aynı karede oturur; değilse
         * arka planda okunur ve bu sırada harf kutucuğu görünür kalır.
         * Görünüm geri dönüştürülüp başka bir siteye bağlanmış olabileceği
         * için sonuç [Holder.host] ile doğrulanır.
         */
        private fun bindIcon(holder: Holder, host: String) {
            holder.host = host
            val cached = FaviconStore.cached(host)
            showIcon(holder, cached)
            if (cached == null) loadIcon(holder, host)
        }

        private fun loadIcon(holder: Holder, host: String) {
            if (host.isEmpty()) return
            FaviconStore.iconAsync(context, host, iconTargetPx) { bitmap ->
                if (bitmap != null && holder.host == host) showIcon(holder, bitmap)
            }
        }

        private fun showIcon(holder: Holder, bitmap: android.graphics.Bitmap?) {
            if (bitmap == null) {
                holder.binding.shortcutIcon.setImageDrawable(null)
                holder.binding.shortcutIcon.visibility = View.GONE
                holder.binding.shortcutInitial.visibility = View.VISIBLE
            } else {
                holder.binding.shortcutIcon.setImageBitmap(bitmap)
                holder.binding.shortcutIcon.visibility = View.VISIBLE
                holder.binding.shortcutInitial.visibility = View.INVISIBLE
            }
        }

        private fun bindAddTile(holder: Holder) {
            holder.host = null
            showIcon(holder, null)
            holder.binding.shortcutInitial.text = "+"
            holder.binding.shortcutLabel.text = context.getString(R.string.shortcut_add)
            holder.itemView.setOnClickListener { onAddShortcut?.invoke() }
            // Görünüm geri dönüştürüldüğünde eski uzun basma dinleyicisi kalmasın.
            holder.itemView.setOnLongClickListener(null)
            holder.itemView.isLongClickable = false
        }

        /** Son kutucuk her zaman "yeni kısayol ekle"dir. */
        override fun getItemCount() = items.size + 1
    }

    private class Holder(val binding: ItemShortcutBinding) : RecyclerView.ViewHolder(binding.root) {
        /** Bu görünüm şu an hangi siteye bağlı; geciken ikon okumaları bununla doğrulanır. */
        var host: String? = null
    }

    companion object {
        private val ICON_ONLY = Any()

        /** `item_shortcut.xml` içindeki kutucuk boyu. Sekme şeridi de favicon
         *  önbelleğini paylaşmak için aynı boyutu ister. */
        const val ICON_DP = 48
    }
}
