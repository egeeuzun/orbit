package com.orbit.browser.pdf

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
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
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import com.orbit.browser.ui.SystemBars
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.concurrent.thread

/** İndirilen PDF'i Orbit içinde gösterir (bkz. [PdfRenderService]). */
class PdfActivity : AppCompatActivity() {

    private lateinit var pdf: PdfView
    private lateinit var progress: View
    private lateinit var pageLabel: TextView
    private lateinit var message: LinearLayout
    private lateinit var messageText: TextView
    private lateinit var uri: Uri

    private var bound = false
    private var opened = false
    private var retried = false
    private var position = 0f
    private var pageCount = 0

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service != null) open(service)
        }

        // Android süreci yeniden kurar ve onServiceConnected yine çağrılır.
        override fun onServiceDisconnected(name: ComponentName?) = onRendererDied()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        uri = intent.data ?: run { finish(); return }
        position = savedInstanceState?.getFloat(STATE_POSITION) ?: 0f

        val surface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface, 0)
        val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, 0)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val toolbar = Toolbar(this)
        pdf = PdfView(this).apply {
            setBackgroundColor(MaterialColors.getColor(this@PdfActivity, com.google.android.material.R.attr.colorSurfaceVariant, 0))
            onPageChanged = { page, count -> showPage(page, count) }
            onDead = ::onRendererDied
        }
        progress = ProgressBar(this)
        pageLabel = TextView(this).apply {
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
        messageText = TextView(this).apply {
            setTextColor(onSurface)
            textSize = 16f
            gravity = Gravity.CENTER
        }
        message = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            setBackgroundColor(surface)
            visibility = View.GONE
            addView(messageText)
            addView(com.google.android.material.button.MaterialButton(this@PdfActivity).apply {
                setText(R.string.pdf_open_other)
                setOnClickListener { openElsewhere() }
            } as Button, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(16) })
        }

        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val content = FrameLayout(this).apply {
            addView(pdf, FrameLayout.LayoutParams(match, match))
            addView(pageLabel, FrameLayout.LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                .apply { bottomMargin = dp(16) })
            addView(progress, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))
            addView(message, FrameLayout.LayoutParams(match, match))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
            addView(toolbar, LinearLayout.LayoutParams(match,
                resources.getDimensionPixelSize(androidx.appcompat.R.dimen.abc_action_bar_default_height_material)))
            addView(content, LinearLayout.LayoutParams(match, 0, 1f))
        })
        SystemBars.fitContent(this)

        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            title = intent.getStringExtra(EXTRA_NAME) ?: "PDF"
        }
        toolbar.setNavigationOnClickListener { finish() }

        bound = bindService(Intent(this, PdfRenderService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!bound) fail(R.string.pdf_failed)
    }

    private fun open(service: IBinder) {
        val app = applicationContext
        thread(name = "pdf-open") {
            var password = false
            var doc: PdfDocument? = null
            try {
                doc = app.contentResolver.openFileDescriptor(uri, "r")?.use { PdfDocument.open(service, it) }
                    ?: openCopy(app, service)
            } catch (_: PdfDocument.PasswordException) {
                password = true
            } catch (_: Exception) {
                // Dosya silinmiş, izin yok ya da çizim süreci öldü.
            }
            runOnUiThread {
                val d = doc
                if (isFinishing || isDestroyed) {
                    if (d != null) thread { d.close() }
                    return@runOnUiThread
                }
                progress.visibility = View.GONE
                when {
                    password -> fail(R.string.pdf_password)
                    d == null || d.pageCount <= 0 -> fail(R.string.pdf_failed)
                    else -> {
                        opened = true
                        message.visibility = View.GONE
                        pdf.show(d, position)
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
        if (isFinishing || !opened) return
        opened = false
        position = pdf.position
        if (retried) {
            unbind()
            fail(R.string.pdf_failed)
        } else {
            // Arka plandayken ölmek dosyanın suçu değildir.
            retried = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            progress.visibility = View.VISIBLE
        }
    }

    private fun showPage(page: Int, count: Int) {
        pageCount = count
        pageLabel.visibility = View.VISIBLE
        pageLabel.text = getString(R.string.pdf_page, page + 1, count)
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
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1–$pageCount"
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.pdf_go_to_page)
            .setView(FrameLayout(this).apply {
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

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, ID_SHARE, 0, R.string.share).setIcon(R.drawable.ic_share)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(0, ID_OTHER, 1, R.string.pdf_open_other).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            ID_SHARE -> startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType(MIME).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), getString(R.string.share)))
            ID_OTHER -> openElsewhere()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun openElsewhere() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.download_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::pdf.isInitialized) outState.putFloat(STATE_POSITION, if (opened) pdf.position else position)
    }

    override fun onStart() {
        super.onStart()
        if (::pdf.isInitialized) pdf.setPaused(false)
    }

    override fun onStop() {
        super.onStop()
        if (::pdf.isInitialized) pdf.setPaused(true)
    }

    override fun onDestroy() {
        if (::pdf.isInitialized) pdf.release()
        unbind()
        super.onDestroy()
    }

    private fun unbind() {
        if (!bound) return
        bound = false
        unbindService(connection)
    }

    companion object {
        const val MIME = "application/pdf"
        private const val EXTRA_NAME = "name"
        private const val STATE_POSITION = "position"
        private const val ID_SHARE = 1
        private const val ID_OTHER = 2

        fun intent(context: Context, uri: Uri, name: String): Intent =
            Intent(context, PdfActivity::class.java).setData(uri).putExtra(EXTRA_NAME, name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
