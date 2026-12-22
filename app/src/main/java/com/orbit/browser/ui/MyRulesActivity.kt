package com.orbit.browser.ui

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import com.orbit.browser.adblock.AdblockService
import com.orbit.browser.data.Prefs
import com.orbit.browser.databinding.ActivityMyRulesBinding
import com.orbit.browser.util.UrlUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Ayarlar → "Kendi kurallarım": uBlock Origin'in "Filtrelerim" sekmesi gibi
 * tam ekran bir kural düzenleyicisi.
 *
 * Değişiklikler "Uygula" ile kaydedilir (motor o zaman yeniden derlenir).
 * Yazarken satırlar motorun kendi ayrıştırıcısıyla denetlenir; geçersiz
 * satırlar kırmızı görünür ama kaydetmeyi engellemez, motor onları atlar.
 */
class MyRulesActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMyRulesBinding
    private lateinit var prefs: Prefs
    private lateinit var adblock: AdblockService
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private var enabled = true
    private var applyItem: MenuItem? = null
    private var firstInvalid = 0

    private val text: String get() = binding.editor.text.toString()

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = confirmLeave()
    }

    private val importPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) import(uri)
    }

    private val exportPicker = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) export(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMyRulesBinding.inflate(layoutInflater)
        setContentView(binding.root)
        SystemBars.fitContent(this)
        prefs = Prefs(this)
        adblock = AdblockService.get(this)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        onBackPressedDispatcher.addCallback(this, backCallback)

        enabled = savedInstanceState?.getBoolean(STATE_ENABLED) ?: prefs.customRulesEnabled
        binding.enableRow.apply {
            rowTitle.setText(R.string.my_rules_enable)
            rowSummary.setText(R.string.my_rules_enable_sum)
            rowSwitch.isChecked = enabled
            root.setOnClickListener {
                enabled = !enabled
                rowSwitch.isChecked = enabled
                updateDirty()
            }
            ViewCompat.setAccessibilityDelegate(root, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Switch"
                    info.isCheckable = true
                    info.isChecked = enabled
                }
            })
        }
        // Klavye açıkken yer düzenleyiciye kalsın (yatay ekranda satır görünmüyordu).
        ViewCompat.setOnApplyWindowInsetsListener(binding.enableRow.root) { v, insets ->
            v.isVisible = !insets.isVisible(WindowInsetsCompat.Type.ime())
            insets
        }

        binding.editor.setText(prefs.customRules)
        binding.editor.doAfterTextChanged { onEdited() }
        binding.status.setOnClickListener { if (firstInvalid > 0) goToLine(firstInvalid) }
        onEdited()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // Büyük metin Binder sınırını aşıp uygulamayı çökertmesin.
        binding.editor.isSaveEnabled = binding.editor.length() <= MAX_SAVED_CHARS
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_ENABLED, enabled)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        worker.shutdown()
        super.onDestroy()
    }

    // ----------------------------------------------------------------- menü

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.my_rules, menu)
        applyItem = menu.findItem(R.id.myRulesApply)
        updateDirty()
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.myRulesAdd -> chooseRuleKind()
            R.id.myRulesApply -> apply()
            R.id.myRulesImport -> runCatching { importPicker.launch(arrayOf("text/*", "application/octet-stream")) }
                .onFailure { toast(R.string.my_rules_import_failed) }
            R.id.myRulesExport -> {
                val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                runCatching { exportPicker.launch("orbit-my-rules-$date.txt") }
                    .onFailure { toast(R.string.my_rules_export_failed) }
            }
            R.id.myRulesHelp -> AlertDialog.Builder(this)
                .setTitle(R.string.my_rules_help)
                .setMessage(R.string.my_rules_help_text)
                .setPositiveButton(R.string.ok, null)
                .show()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    // -------------------------------------------------------------- kaydetme

    private fun isDirty() = enabled != prefs.customRulesEnabled || text != prefs.customRules

    private fun updateDirty() {
        val dirty = isDirty()
        backCallback.isEnabled = dirty
        applyItem?.let {
            it.isEnabled = dirty
            it.icon?.mutate()?.alpha = if (dirty) 255 else 97
        }
    }

    private fun apply() {
        val before = prefs.activeCustomRules
        prefs.customRules = text
        prefs.customRulesEnabled = enabled
        updateDirty()
        val app = applicationContext
        // Motorun göreceği metin aynıysa (ör. kapalıyken düzenleme) derlemeye gerek yok.
        if (prefs.activeCustomRules == before) {
            Toast.makeText(app, R.string.my_rules_applied, Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(app, R.string.my_rules_applying, Toast.LENGTH_SHORT).show()
        adblock.rebuild { ok ->
            val message = if (ok) R.string.my_rules_applied else R.string.my_rules_apply_failed
            Toast.makeText(app, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmLeave() {
        AlertDialog.Builder(this)
            .setTitle(R.string.my_rules_unsaved)
            .setPositiveButton(R.string.my_rules_apply) { _, _ -> apply(); finish() }
            .setNegativeButton(R.string.my_rules_discard) { _, _ -> finish() }
            .setNeutralButton(R.string.cancel, null)
            .show()
    }

    // -------------------------------------------------------------- denetim

    private val check = Runnable {
        val snapshot = text
        worker.execute {
            val bad = adblock.invalidLines(snapshot)
            val count = countRules(snapshot)
            main.post { if (!isDestroyed && snapshot == text) showCheck(count, bad) }
        }
    }

    private fun onEdited() {
        updateDirty()
        main.removeCallbacks(check)
        main.postDelayed(check, CHECK_DELAY_MS)
    }

    private fun showCheck(count: Int, bad: IntArray) {
        val editable = binding.editor.text
        for (span in editable.getSpans(0, editable.length, InvalidSpan::class.java)) editable.removeSpan(span)
        val error = MaterialColors.getColor(binding.editor, androidx.appcompat.R.attr.colorError)
        // Yanlış türde bir dosya açılırsa her satır hatalıdır; binlerce span düzenleyiciyi kilitler.
        val marked = bad.take(MAX_MARKED)
        var line = 1
        var start = 0
        for (target in marked) {
            while (line < target) {
                start = editable.indexOf('\n', start) + 1
                line++
            }
            val end = editable.indexOf('\n', start).let { if (it < 0) editable.length else it }
            editable.setSpan(InvalidSpan(error), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        firstInvalid = bad.firstOrNull() ?: 0
        binding.status.apply {
            text = when {
                bad.isNotEmpty() ->
                    resources.getQuantityString(R.plurals.my_rules_invalid, bad.size, bad.size, firstInvalid)
                count == 0 -> getString(R.string.my_rules_empty)
                else -> resources.getQuantityString(R.plurals.my_rules_count, count, count)
            }
            setTextColor(
                if (bad.isNotEmpty()) error
                else MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
            )
            isClickable = bad.isNotEmpty()
        }
    }

    private class InvalidSpan(color: Int) : ForegroundColorSpan(color)

    private fun goToLine(line: Int) {
        val s = text
        var start = 0
        repeat(line - 1) {
            val next = s.indexOf('\n', start)
            if (next < 0) return
            start = next + 1
        }
        val end = s.indexOf('\n', start).let { if (it < 0) s.length else it }
        binding.editor.requestFocus()
        binding.editor.setSelection(start, end)
    }

    // ---------------------------------------------------------- kural ekleme

    private fun chooseRuleKind() {
        val kinds = arrayOf(
            getString(R.string.my_rules_add_block),
            getString(R.string.my_rules_add_hide),
            getString(R.string.my_rules_add_allow)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.my_rules_add)
            .setItems(kinds) { _, which ->
                when (which) {
                    0 -> askAddress(R.string.my_rules_add_block, "||")
                    1 -> askSelector()
                    else -> askAddress(R.string.my_rules_add_allow, "@@||")
                }
            }
            .show()
    }

    private fun askAddress(title: Int, prefix: String) {
        val address = field(R.string.my_rules_address, InputType.TYPE_TEXT_VARIATION_URI)
        askRule(title, address) {
            val host = hostOf(address.text.toString())
            if (host == null) address.error = getString(R.string.my_rules_bad_address)
            host?.let { "$prefix$it^" }
        }
    }

    private fun askSelector() {
        val site = field(R.string.my_rules_site, InputType.TYPE_TEXT_VARIATION_URI)
        val selector = field(R.string.my_rules_selector, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        askRule(R.string.my_rules_add_hide, site, selector) {
            val typed = site.text.toString()
            val host = if (typed.isBlank()) "" else hostOf(typed)
            val css = selector.text.toString().trim().removePrefix("##")
            val rule = "$host##$css"
            when {
                host == null -> { site.error = getString(R.string.my_rules_bad_address); null }
                // Tek kısa satır: ana iş parçacığında denetlemek anlık.
                css.isEmpty() || adblock.invalidLines(rule).isNotEmpty() -> {
                    selector.error = getString(R.string.my_rules_bad_selector)
                    null
                }
                else -> rule
            }
        }
    }

    /** [build] `null` dönerse pencere açık kalır (hata alanın üzerinde gösterilir). */
    private fun askRule(title: Int, vararg fields: EditText, build: () -> String?) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            for (f in fields) addView(f, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(R.string.my_rules_add, null)
            .setNegativeButton(R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val rule = build() ?: return@setOnClickListener
            dialog.dismiss()
            addRule(rule)
        }
    }

    private fun field(hint: Int, variation: Int) = EditText(this).apply {
        setHint(hint)
        inputType = InputType.TYPE_CLASS_TEXT or variation
        isSingleLine = true
    }

    /** Yapıştırılan tam adresten de yalnızca ana bilgisayar adı alınır. */
    private fun hostOf(typed: String): String? {
        val t = typed.trim()
        val host = UrlUtils.host(if (t.contains("://")) t else "https://$t").trimEnd('.')
        return host.takeIf { h ->
            h.contains('.') && !h.startsWith('.') && h.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }
        }
    }

    private fun addRule(rule: String) {
        val at = text.lineSequence().indexOfFirst { it.trim() == rule }
        if (at >= 0) {
            toast(R.string.my_rules_exists)
            goToLine(at + 1)
            return
        }
        append(rule)
    }

    private fun append(rules: String) {
        val current = binding.editor.text
        if (current.length + rules.length > MAX_CHARS) {
            toast(R.string.my_rules_too_long)
            return
        }
        val separator = if (current.isEmpty() || current.endsWith("\n")) "" else "\n"
        current.append(separator + rules.trimEnd() + "\n")
        binding.editor.requestFocus()
        binding.editor.setSelection(current.length)
    }

    // --------------------------------------------------------------- dosya

    private fun import(uri: Uri) {
        val resolver = applicationContext.contentResolver
        worker.execute {
            val result = runCatching {
                resolver.openInputStream(uri)!!.bufferedReader().use { reader ->
                    // Sınırın bir fazlası okunur ki fazlalık [append]'te anlaşılsın.
                    val buf = CharArray(MAX_CHARS + 1)
                    var n = 0
                    while (n < buf.size) {
                        val r = reader.read(buf, n, buf.size - n)
                        if (r < 0) break
                        n += r
                    }
                    String(buf, 0, n).removePrefix("\uFEFF").replace("\r\n", "\n")
                }
            }
            main.post {
                if (isDestroyed) return@post
                val rules = result.getOrNull()
                if (rules == null || rules.contains('\u0000')) toast(R.string.my_rules_import_failed)
                else if (rules.isNotBlank()) append(rules)
            }
        }
    }

    private fun export(uri: Uri) {
        val app = applicationContext
        val rules = text
        worker.execute {
            val ok = runCatching {
                // "wt": var olan daha uzun bir dosyanın sonu kalmasın.
                app.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(rules.toByteArray()) }
            }.isSuccess
            Handler(Looper.getMainLooper()).post {
                val message = if (ok) R.string.my_rules_exported else R.string.my_rules_export_failed
                Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    companion object {
        private const val STATE_ENABLED = "enabled"
        private const val CHECK_DELAY_MS = 300L
        private const val MAX_CHARS = 500_000
        private const val MAX_SAVED_CHARS = 100_000
        private const val MAX_MARKED = 200

        /** Boş satırlar ve açıklamalar (`! …`, `# …`) sayılmaz. */
        fun countRules(rules: String): Int = rules.lineSequence().count {
            val line = it.trim()
            line.isNotEmpty() && !line.startsWith('!') && !line.startsWith("# ") && !line.startsWith("[Adblock")
        }
    }
}
