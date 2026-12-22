package com.orbit.browser.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import com.orbit.browser.R
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import kotlin.concurrent.thread

/**
 * "Sayfa kaynağını görüntüle". Android WebView `view-source:` şemasını
 * desteklemiyor; sayfa, sekmenin tarayıcı kimliği ve (gizli sekme değilse)
 * çerezleriyle yeniden indirilir ve satır numaralı düz metin olarak gösterilir.
 * Gösterilen, sunucunun gönderdiği ham HTML'dir — betiklerin değiştirdiği DOM değil.
 *
 * Görüntüleyici betiksiz ve ağa kapalı bir WebView: uzun (küçültülmüş) satırları
 * TextView'den çok daha rahat çiziyor, metin seçme/kopyalama hazır geliyor.
 */
class SourceActivity : AppCompatActivity() {

    private var web: WebView? = null
    private val main = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)
        if (url.isNullOrBlank()) { finish(); return }
        val userAgent = intent.getStringExtra(EXTRA_UA)
        val incognito = intent.getBooleanExtra(EXTRA_INCOGNITO, false)

        val toolbar = Toolbar(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                resources.getDimensionPixelSize(androidx.appcompat.R.dimen.abc_action_bar_default_height_material)
            )
        }
        val progress = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER
            )
        }
        val webView = WebView(this).apply {
            settings.javaScriptEnabled = false
            settings.blockNetworkLoads = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            visibility = View.INVISIBLE
        }
        web = webView
        val content = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(webView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(progress)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(com.google.android.material.color.MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorSurface, 0))
            addView(toolbar)
            addView(content)
        }
        setContentView(root)
        SystemBars.fitContent(this)

        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setTitle(R.string.view_source)
            subtitle = url
        }
        toolbar.setNavigationOnClickListener { finish() }

        val cookies = if (incognito) null else CookieManager.getInstance().getCookie(url)
        thread(name = "view-source", isDaemon = true) {
            val result = runCatching {
                // Kaçışlama da burada: 5 MB'lık kaynakta ana iş parçacığını kilitliyordu.
                val (text, truncated) = fetch(url, userAgent, cookies)
                render(text) to truncated
            }
            main.post {
                if (isFinishing || isDestroyed) return@post
                result.onSuccess { (html, truncated) ->
                    webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
                    webView.visibility = View.VISIBLE
                    progress.visibility = View.GONE
                    if (truncated) {
                        Toast.makeText(this, getString(R.string.source_truncated, MAX_BYTES / (1024 * 1024)), Toast.LENGTH_LONG).show()
                    }
                }.onFailure { e ->
                    Toast.makeText(this, getString(R.string.source_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
    }

    override fun onDestroy() {
        web?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        web = null
        super.onDestroy()
    }

    /** Ham yanıtı indirir; çok büyükse [MAX_BYTES]'ta keser. */
    private fun fetch(url: String, userAgent: String?, cookies: String?): Pair<String, Boolean> {
        var current = URL(url)
        var redirects = 0
        while (true) {
            val conn = current.openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                userAgent?.let { conn.setRequestProperty("User-Agent", it) }
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                // Çerezler yalnızca ilk adres içindir; başka siteye yönlenince gönderilmez.
                if (cookies != null && current.host == URL(url).host) conn.setRequestProperty("Cookie", cookies)
                val code = conn.responseCode
                if (code in 300..399 && redirects < MAX_REDIRECTS) {
                    val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("HTTP $code")
                    current = URL(current, loc)
                    redirects++
                    continue
                }
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                    ?: throw IllegalStateException("HTTP $code")
                val out = ByteArrayOutputStream()
                var truncated = false
                stream.use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        val room = MAX_BYTES - out.size()
                        if (n > room) { out.write(buf, 0, room); truncated = true; break }
                        out.write(buf, 0, n)
                    }
                }
                val bytes = out.toByteArray()
                return String(bytes, charsetOf(conn.contentType, bytes)) to truncated
            } finally {
                conn.disconnect()
            }
        }
    }

    /** Önce Content-Type, sonra belgenin başındaki `<meta charset>`; ikisi de yoksa UTF-8. */
    private fun charsetOf(contentType: String?, bytes: ByteArray): Charset {
        val fromHeader = contentType?.let { CHARSET_RE.find(it)?.groupValues?.get(1) }
        val fromMeta = fromHeader ?: CHARSET_RE.find(String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1))
            ?.groupValues?.get(1)
        return fromMeta?.let { runCatching { Charset.forName(it.trim('"', '\'', ' ')) }.getOrNull() } ?: Charsets.UTF_8
    }

    private fun render(text: String): String {
        val sb = StringBuilder(text.length + text.length / 4 + 1024)
        sb.append("<!DOCTYPE html><html><head><meta name=viewport content=\"width=device-width,initial-scale=1\">")
        sb.append("<style>")
        sb.append(":root{color-scheme:light dark}")
        sb.append("body{margin:0;font:12px/1.5 monospace;background:#fff;color:#1f1f1f}")
        sb.append(".l{display:flex}.n{flex:none;min-width:3.5em;padding:0 8px;text-align:right;color:#8a8a8a;")
        sb.append("user-select:none;-webkit-user-select:none;background:#f3f3f3}")
        sb.append(".c{flex:1;padding:0 8px;white-space:pre-wrap;word-break:break-all}")
        sb.append("@media (prefers-color-scheme:dark){body{background:#1b1b1f;color:#e3e3e3}.n{background:#24242a;color:#7a7a80}}")
        sb.append("</style></head><body>")
        var line = 1
        var start = 0
        while (start <= text.length) {
            // Dosya satır sonuyla bitiyorsa ardından boş bir satır numarası çıkmasın.
            if (start == text.length && start > 0) break
            var end = text.indexOf('\n', start)
            if (end < 0) end = text.length
            sb.append("<div class=l><span class=n>").append(line++).append("</span><span class=c>")
            escapeInto(sb, text, start, if (end > start && text[end - 1] == '\r') end - 1 else end)
            sb.append("</span></div>")
            start = end + 1
        }
        sb.append("</body></html>")
        return sb.toString()
    }

    private fun escapeInto(sb: StringBuilder, s: String, from: Int, to: Int) {
        for (i in from until to) {
            when (val c = s[i]) {
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '&' -> sb.append("&amp;")
                else -> sb.append(c)
            }
        }
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_UA = "ua"
        const val EXTRA_INCOGNITO = "incognito"
        private const val MAX_BYTES = 5 * 1024 * 1024
        private const val MAX_REDIRECTS = 5
        private val CHARSET_RE = Regex("charset\\s*=\\s*[\"']?([A-Za-z0-9_\\-:.]+)", RegexOption.IGNORE_CASE)
    }
}
