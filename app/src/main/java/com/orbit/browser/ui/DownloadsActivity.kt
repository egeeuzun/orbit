package com.orbit.browser.ui

import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import com.orbit.browser.databinding.ActivityListBinding
import com.orbit.browser.download.DownloadItem
import com.orbit.browser.download.DownloadItem.State
import com.orbit.browser.download.DownloadStore
import com.orbit.browser.download.Downloads

/** Orbit indirme yöneticisinin listesi: ilerleme, hız, duraklat/sürdür, aç. */
class DownloadsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityListBinding
    private val adapter = Adapter()
    private val listener: () -> Unit = { reload() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Android 15+ kenardan kenara: araç çubuğu durum çubuğunun altına binmesin.
        SystemBars.fitContent(this)
        Downloads.init(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setTitle(R.string.downloads_title)
        }
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        binding.list.itemAnimator = null
        binding.emptyView.setText(R.string.downloads_empty)
    }

    override fun onStart() {
        super.onStart()
        DownloadStore.addListener(listener)
        reload()
    }

    override fun onStop() {
        DownloadStore.removeListener(listener)
        super.onStop()
    }

    private fun reload() {
        val items = DownloadStore.all()
        adapter.submit(items)
        binding.emptyView.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, ID_CLEAR, 0, R.string.downloads_clear_finished)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == ID_CLEAR) {
            DownloadStore.removeFinished()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun confirmRemove(item: DownloadItem) {
        val options = arrayOf(
            getString(R.string.download_remove_from_list),
            getString(R.string.download_delete_file),
        )
        AlertDialog.Builder(this)
            .setTitle(item.fileName)
            .setItems(options) { _, which -> Downloads.remove(this, item.id, deleteFile = which == 1) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        private var items: List<DownloadItem> = emptyList()

        fun submit(list: List<DownloadItem>) {
            val sameIds = list.map { it.id } == items.map { it.id }
            items = list
            // İlerleme yarım saniyede bir gelir: aynı liste ise yalnız satırlar yenilenir.
            if (sameIds) notifyItemRangeChanged(0, list.size) else notifyDataSetChanged()
        }

        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(parent)
        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])
    }

    private inner class Holder(parent: ViewGroup) : RecyclerView.ViewHolder(
        LinearLayout(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    ) {
        private val density = resources.displayMetrics.density
        private fun dp(v: Int) = (v * density).toInt()
        private val root = itemView as LinearLayout
        private val name = TextView(root.context)
        private val status = TextView(root.context)
        private val bar = ProgressBar(root.context, null, android.R.attr.progressBarStyleHorizontal)
        private val action = ImageView(root.context)
        private val close = ImageView(root.context)

        init {
            val onSurface = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurface)
            val onVariant = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurfaceVariant)
            root.orientation = LinearLayout.HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.setPadding(dp(20), dp(12), dp(8), dp(12))
            root.background = selectable(android.R.attr.selectableItemBackground)

            val texts = LinearLayout(root.context).apply { orientation = LinearLayout.VERTICAL }
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            name.setTextColor(onSurface)
            name.maxLines = 2
            name.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            status.setTextColor(onVariant)
            status.setPadding(0, dp(2), 0, 0)
            texts.addView(name)
            texts.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(6) })
            texts.addView(status)
            bar.max = 1000
            root.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            for (v in arrayOf(action, close)) {
                v.setPadding(dp(10), dp(10), dp(10), dp(10))
                v.background = selectable(android.R.attr.selectableItemBackgroundBorderless)
                v.imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
                root.addView(v, LinearLayout.LayoutParams(dp(44), dp(44)))
            }
            close.setImageResource(R.drawable.ic_close)
            close.contentDescription = getString(R.string.cancel)
        }

        fun bind(item: DownloadItem) {
            val ctx = root.context
            name.text = item.fileName
            val done = item.downloaded
            val total = item.total
            val size = { v: Long -> Formatter.formatShortFileSize(ctx, v) }
            val running = item.state == State.RUNNING || item.state == State.QUEUED
            bar.visibility = if (running || item.state == State.PAUSED) View.VISIBLE else View.GONE
            bar.isIndeterminate = running && total <= 0
            if (total > 0) bar.progress = (done * 1000 / total).toInt()

            status.text = when (item.state) {
                State.QUEUED -> getString(R.string.download_state_starting)
                State.RUNNING -> buildString {
                    append(size(done))
                    if (total > 0) append(" / ").append(size(total))
                    if (item.speed > 0) {
                        append(" · ").append(size(item.speed)).append("/s")
                        if (total > 0) {
                            val eta = (total - done) / item.speed
                            append(" · ").append(DateUtils.formatElapsedTime(eta))
                        }
                    }
                    if (item.activeConnections > 1) {
                        append(" · ").append(resources.getQuantityString(R.plurals.download_connections, item.activeConnections, item.activeConnections))
                    }
                }
                State.PAUSED -> getString(R.string.download_state_paused) + " · " + size(done) +
                    (if (total > 0) " / " + size(total) else "")
                State.DONE -> size(total) + " · " + DateUtils.getRelativeTimeSpanString(item.completedAt)
                State.FAILED -> getString(R.string.download_failed) + (item.error?.let { " · $it" } ?: "")
                State.CANCELED -> getString(R.string.download_state_canceled)
            }

            action.visibility = View.VISIBLE
            when (item.state) {
                State.RUNNING, State.QUEUED -> {
                    action.setImageResource(R.drawable.ic_pause)
                    action.contentDescription = getString(R.string.download_pause)
                    action.setOnClickListener { Downloads.pause(item.id) }
                }
                State.PAUSED, State.FAILED, State.CANCELED -> {
                    action.setImageResource(if (item.state == State.PAUSED) R.drawable.ic_play else R.drawable.ic_refresh)
                    action.contentDescription = getString(R.string.download_resume)
                    action.setOnClickListener { Downloads.resume(ctx, item.id) }
                }
                State.DONE -> action.visibility = View.GONE
            }
            // blob:/data: duraklatılamaz ve yeniden denenemez.
            if (item.isLocal) action.visibility = View.GONE
            close.setOnClickListener {
                if (running) Downloads.cancel(ctx, item.id) else confirmRemove(item)
            }
            root.setOnClickListener { if (item.state == State.DONE) Downloads.open(ctx, item) }
            root.setOnLongClickListener { confirmRemove(item); true }
        }

        private fun selectable(attr: Int) = TypedValue().let { tv ->
            root.context.theme.resolveAttribute(attr, tv, true)
            androidx.core.content.ContextCompat.getDrawable(root.context, tv.resourceId)
        }
    }

    companion object {
        private const val ID_CLEAR = 1
    }
}
