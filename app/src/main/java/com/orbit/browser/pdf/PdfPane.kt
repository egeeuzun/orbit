package com.orbit.browser.pdf

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PrintManager
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.concurrent.thread

/**
 * Sekmenin içinde bir PDF (bkz. [PdfRenderService]). Her gösterimde yenisi
 * kurulur; [release] ile çizim süreci de kapanır. Üstte masaüstü
 * tarayıcılardaki gibi sayfa numarası, yakınlaştırma, yazdırma ve indirme düğmeleri durur.
 */
@SuppressLint("ViewConstructor")
class PdfPane(context: Context, val page: PdfPage, private val onDownload: () -> Unit) : LinearLayout(context) {

    private val pdf: PdfView
    private val progress: View
    private val pageLabel: TextView
    private val message: LinearLayout
    private val messageText: TextView
    private val messageButton: Button
    private val downloadButton: View
    private val printButton: View
    private var service: IBinder? = null
    private var opening = false

    private var bound = false
    private var opened = false
    private var retried = false
    private var released = false
    private var paused = false
    private var pageCount = 0

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null || released) return
            this@PdfPane.service = service
            open()
        }

        // Android süreci yeniden kurar ve onServiceConnected yine çağrılır.
        override fun onServiceDisconnected(name: ComponentName?) = onRendererDied()
    }

    init {
        val surface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, 0)
        val onSurface = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, 0)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        orientation = VERTICAL
        // Alttaki web sayfası görünmesin ve dokunma almasın.
        setBackgroundColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceVariant, 0))
        isClickable = true

        val ripple = android.util.TypedValue().also {
            context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true)
        }.resourceId
        fun button(icon: Int, label: Int, action: () -> Unit) = ImageButton(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(onSurface)
            setBackgroundResource(ripple)
            contentDescription = context.getString(label)
            androidx.appcompat.widget.TooltipCompat.setTooltipText(this, contentDescription)
            setOnClickListener { action() }
        }

        pdf = PdfView(context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            onPageChanged = { page, count -> showPage(page, count) }
            onDead = ::onRendererDied
        }
        progress = ProgressBar(context)
        pageLabel = TextView(context).apply {
            setTextColor(onSurface)
            textSize = 14f
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            setBackgroundResource(ripple)
            setOnClickListener { askPage() }
        }
        messageText = TextView(context).apply {
            setTextColor(onSurface)
            textSize = 16f
            gravity = Gravity.CENTER
        }
        message = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            setBackgroundColor(surface)
            visibility = View.GONE
            addView(messageText)
            messageButton = com.google.android.material.button.MaterialButton(context)
            addView(messageButton, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(16) })
        }
        downloadButton = button(R.drawable.ic_download, R.string.pdf_download) { onDownload() }
        printButton = button(R.drawable.ic_print, R.string.pdf_print) { print() }
        addView(LinearLayout(context).apply {
            setBackgroundColor(surface)
            addView(pageLabel, LayoutParams(wrap, match))
            addView(View(context), LayoutParams(0, 0, 1f))
            addView(button(R.drawable.ic_remove, R.string.zoom_out) { pdf.zoomBy(1 / ZOOM_STEP) }, LayoutParams(dp(48), match))
            addView(button(R.drawable.ic_add, R.string.zoom_in) { pdf.zoomBy(ZOOM_STEP) }, LayoutParams(dp(48), match))
            addView(printButton, LayoutParams(dp(48), match))
            addView(downloadButton, LayoutParams(dp(48), match))
        }, LayoutParams(match, dp(48)))
        addView(FrameLayout(context).apply {
            addView(pdf, FrameLayout.LayoutParams(match, match))
            addView(progress, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))
            addView(message, FrameLayout.LayoutParams(match, match))
        }, LayoutParams(match, 0, 1f))
        updateButtons()

        bound = context.bindService(Intent(context, PdfRenderService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!bound) fail(R.string.pdf_failed) else if (page.uri(context) == null) fetch()
    }

    /** PDF siteden alınır; sekme değişip geri gelindiyse süren işe bağlanılır. */
    private fun fetch() {
        val request = page.request
        if (request == null || page.url.isEmpty()) return fail(R.string.pdf_failed)
        val running = page.fetch
        val fetch = running ?: PdfFetch(context, page, request).also { page.fetch = it }
        fetch.onProgress = { percent ->
            pageLabel.text = if (percent < 0) "" else context.getString(R.string.zoom_percent, percent)
        }
        fetch.onEnded = { ok ->
            pageLabel.text = ""
            updateButtons()
            if (ok) open() else fail(R.string.pdf_load_failed, R.string.reload) {
                message.visibility = View.GONE
                progress.visibility = View.VISIBLE
                fetch()
            }
        }
        if (running == null) fetch.start()
    }

    /** İndirme ve yazdırma dosya inince açılır; zaten İndirilenler'deyse düğme gösterilmez. */
    fun updateButtons() {
        downloadButton.visibility = if (page.saved) View.GONE else View.VISIBLE
        val ready = !page.temporary || page.file != null
        for (button in arrayOf(downloadButton, printButton)) {
            button.isEnabled = ready
            button.alpha = if (ready) 1f else 0.38f
        }
    }

    /** Hem dosya hem çizim süreci hazır olunca açar; hangisi önce gelirse gelsin. */
    private fun open() {
        val service = service ?: return
        val uri = page.uri(context) ?: return
        if (opening || opened) return
        opening = true
        val app = context.applicationContext
        thread(name = "pdf-open") {
            var password = false
            var doc: PdfDocument? = null
            try {
                doc = app.contentResolver.openFileDescriptor(uri, "r")?.use { PdfDocument.open(service, it) }
                    ?: openCopy(app, uri, service)
            } catch (_: PdfDocument.PasswordException) {
                password = true
            } catch (_: Exception) {
                // Dosya silinmiş, izin yok ya da çizim süreci öldü.
            }
            Handler(Looper.getMainLooper()).post {
                val d = doc
                opening = false
                if (released) {
                    if (d != null) thread { d.close() }
                    return@post
                }
                progress.visibility = View.GONE
                when {
                    password -> fail(R.string.pdf_password)
                    d == null || d.pageCount <= 0 -> fail(R.string.pdf_failed)
                    else -> {
                        opened = true
                        message.visibility = View.GONE
                        pdf.show(d, page.position)
                    }
                }
            }
        }
    }

    /**
     * Bazı aygıtlarda yetkisiz süreç ortak depolamadaki dosyayı okuyamaz ya da
     * kaynak konumlu okumaya izin vermez: önbellekteki kopyadan denenir.
     */
    private fun openCopy(app: Context, uri: Uri, service: IBinder): PdfDocument? {
        val copy = File.createTempFile("pdf", null, app.cacheDir)
        try {
            app.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { input ->
                    FileOutputStream(copy).use { input.copyTo(it) }
                }
            } ?: return null
            return ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
                .use { PdfDocument.open(service, it) }
        } finally {
            // Açık tanıtıcı dosyayı yaşatır; ad hemen silinir, kopya artakalmaz.
            copy.delete()
        }
    }

    /** Bir kez yeniden denenir (bellek için öldürülmüş olabilir); yinelenirse dosya çizilemiyordur. */
    private fun onRendererDied() {
        service = null
        if (released || !opened) return
        savePosition()
        opened = false
        if (retried) {
            unbind()
            fail(R.string.pdf_failed)
        } else {
            // Arka plandayken ölmek dosyanın suçu değildir.
            retried = !paused
            progress.visibility = View.VISIBLE
        }
    }

    private fun showPage(page: Int, count: Int) {
        pageCount = count
        pageLabel.text = context.getString(R.string.pdf_page, page + 1, count)
        pdf.contentDescription = pageLabel.text
    }

    private fun fail(text: Int, button: Int = R.string.pdf_open_other, action: () -> Unit = ::openElsewhere) {
        progress.visibility = View.GONE
        pageLabel.text = ""
        pageCount = 0
        messageText.setText(text)
        messageButton.setText(button)
        messageButton.setOnClickListener { action() }
        message.visibility = View.VISIBLE
    }

    private fun askPage() {
        if (pageCount < 2) return
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1–$pageCount"
        }
        AlertDialog.Builder(context)
            .setTitle(R.string.pdf_go_to_page)
            .setView(FrameLayout(context).apply {
                val m = (20 * resources.displayMetrics.density).toInt()
                setPadding(m, 0, m, 0)
                addView(input)
            })
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok) { _, _ ->
                input.text.toString().toIntOrNull()?.let { pdf.goToPage(it.coerceIn(1, pageCount) - 1) }
            }
            .show()
        input.requestFocus()
    }

    /** Başka uygulamaya verilecek adres; PDF henüz inmediyse null. */
    private fun shareUri(): Uri? = page.uri(context)?.also { page.shared = true }

    fun share() {
        val uri = shareUri() ?: return
        context.startActivity(Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType(PdfPage.MIME).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), context.getString(R.string.share)))
    }

    /** Sistem yazdırma penceresi; dosya olduğu gibi verilir. */
    fun print() {
        val uri = page.uri(context) ?: return
        val manager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
        try {
            manager!!.print(page.name, PdfPrintAdapter(context.applicationContext, uri, page.name), null)
        } catch (_: Exception) {
            Toast.makeText(context, R.string.print_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun openElsewhere() {
        val uri = shareUri() ?: return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, PdfPage.MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.download_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    /** Kaldığı yeri [page]'e yazar. */
    fun savePosition() {
        if (opened) page.position = pdf.position
    }

    /** Uygulama arka plandayken bitmap'ler bırakılır. */
    fun setPaused(value: Boolean) {
        paused = value
        pdf.setPaused(value)
    }

    fun release() {
        if (released) return
        savePosition()
        released = true
        // Alma sürer; sekmeye dönülünce yeni görünüm ona bağlanır.
        page.fetch?.let { it.onProgress = null; it.onEnded = null }
        pdf.release()
        unbind()
    }

    private fun unbind() {
        if (!bound) return
        bound = false
        context.unbindService(connection)
    }

    private companion object {
        const val ZOOM_STEP = 1.25f
    }
}
