package com.orbit.browser.pdf

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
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
 * kurulur; [release] ile çizim süreci de kapanır.
 */
@SuppressLint("ViewConstructor")
class PdfPane(context: Context, val page: PdfPage) : FrameLayout(context) {

    private val pdf: PdfView
    private val progress: View
    private val pageLabel: TextView
    private val message: LinearLayout
    private val messageText: TextView

    private var bound = false
    private var opened = false
    private var retried = false
    private var released = false
    private var paused = false
    private var pageCount = 0

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service != null && !released) open(service)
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

        // Alttaki web sayfası görünmesin ve dokunma almasın.
        setBackgroundColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceVariant, 0))
        isClickable = true

        pdf = PdfView(context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            onPageChanged = { page, count -> showPage(page, count) }
            onDead = ::onRendererDied
        }
        progress = ProgressBar(context)
        pageLabel = TextView(context).apply {
            setTextColor(android.graphics.Color.WHITE)
            textSize = 13f
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0xB0202124.toInt())
            }
            visibility = View.GONE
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
            addView(com.google.android.material.button.MaterialButton(context).apply {
                setText(R.string.pdf_open_other)
                setOnClickListener { openElsewhere() }
            } as Button, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(16) })
        }
        addView(pdf, LayoutParams(match, match))
        addView(pageLabel, LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { bottomMargin = dp(16) })
        addView(progress, LayoutParams(wrap, wrap, Gravity.CENTER))
        addView(message, LayoutParams(match, match))

        bound = context.bindService(Intent(context, PdfRenderService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!bound) fail(R.string.pdf_failed)
    }

    private fun open(service: IBinder) {
        val app = context.applicationContext
        thread(name = "pdf-open") {
            var password = false
            var doc: PdfDocument? = null
            try {
                doc = app.contentResolver.openFileDescriptor(page.uri, "r")?.use { PdfDocument.open(service, it) }
                    ?: openCopy(app, service)
            } catch (_: PdfDocument.PasswordException) {
                password = true
            } catch (_: Exception) {
                // Dosya silinmiş, izin yok ya da çizim süreci öldü.
            }
            Handler(Looper.getMainLooper()).post {
                val d = doc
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
    private fun openCopy(app: Context, service: IBinder): PdfDocument? {
        val copy = File.createTempFile("pdf", null, app.cacheDir)
        try {
            app.contentResolver.openFileDescriptor(page.uri, "r")?.use { pfd ->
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
        pageLabel.visibility = View.VISIBLE
        pageLabel.text = context.getString(R.string.pdf_page, page + 1, count)
        pdf.contentDescription = pageLabel.text
    }

    private fun fail(text: Int) {
        progress.visibility = View.GONE
        pageLabel.visibility = View.GONE
        messageText.setText(text)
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

    fun share() = context.startActivity(Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType(PdfPage.MIME).putExtra(Intent.EXTRA_STREAM, page.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), context.getString(R.string.share)))

    fun openElsewhere() {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(page.uri, PdfPage.MIME)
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
        pdf.release()
        unbind()
    }

    private fun unbind() {
        if (!bound) return
        bound = false
        context.unbindService(connection)
    }
}
