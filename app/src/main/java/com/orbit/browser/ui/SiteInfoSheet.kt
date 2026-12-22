package com.orbit.browser.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.http.SslCertificate
import android.net.http.SslError
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import com.orbit.browser.R
import java.text.DateFormat

/**
 * Site bilgileri: bağlantının güvenli olup olmadığı, sertifika ayrıntıları
 * ve (varsa) sertifika hatasının anlaşılır açıklaması. Adres çubuğundaki
 * kilit simgesinden ya da ana belgenin sertifika hatasında kendiliğinden
 * açılır.
 */
class SiteInfoSheet(
    private val context: Context,
    private val host: String,
    private val state: Security,
    private val certificate: SslCertificate?,
    private val error: SslError?,
    private val onShield: (() -> Unit)?,
    /** Doluysa "İzinler" bölümü gösterilir (kamera, mikrofon, konum...). */
    private val permissions: com.orbit.browser.data.SitePermissions? = null,
    private val incognito: Boolean = false,
    /** Doluysa "Çerezler ve site verileri" bölümü gösterilir. */
    private val siteData: SiteDataActions? = null,
    /** Sertifika hatasında "Geri dön" / "Yine de devam et" düğmeleri. */
    private val certActions: CertActions? = null,
    /** Kullanıcının devam ettiği sayfada istisnayı kaldırır. */
    private val onRevoke: (() -> Unit)? = null
) {

    /** [CERT_ERROR]: sayfa açılmadı. [CERT_EXCEPTION]: kullanıcı yine de devam etti. */
    enum class Security { SECURE, NOT_SECURE, CERT_ERROR, CERT_EXCEPTION }

    class CertActions(val onBack: () -> Unit, val onProceed: () -> Unit)

    class SiteDataActions(
        val cookieCount: Int,
        val onClear: () -> Unit,
        /** Çerez listesini açar; kalan sayı değişince [update] çağrılır. */
        val onView: (update: (Int) -> Unit) -> Unit
    )

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    fun show(): android.app.Dialog {
        val dialog = BottomSheetDialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(16))
            addSheetHandle()
        }
        val onSurface = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurface)
        val onVariant = MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val primary = MaterialColors.getColor(root, androidx.appcompat.R.attr.colorPrimary)

        // Başlık: durum simgesi + site adı.
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(context).apply {
            setImageResource(iconFor(state))
            imageTintList = ColorStateList.valueOf(colorFor(state))
        }, LinearLayout.LayoutParams(dp(28), dp(28)))
        header.addView(text(
            if (state == Security.CERT_ERROR) context.getString(R.string.ssl_err_title, host) else host,
            18f, onSurface, bold = true
        ).apply { setPadding(dp(14), 0, 0, 0) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        // Durum ve açıklama.
        val (title, sub) = when (state) {
            Security.SECURE -> R.string.conn_secure to context.getString(R.string.conn_secure_sub)
            Security.NOT_SECURE -> R.string.conn_not_secure to context.getString(R.string.conn_not_secure_sub)
            Security.CERT_ERROR -> R.string.conn_cert_error to
                errorText(context, error) + "\n\n" + context.getString(R.string.ssl_err_footer)
            Security.CERT_EXCEPTION -> R.string.conn_cert_exception to
                (error?.let { errorText(context, it) + "\n\n" } ?: "") + context.getString(R.string.conn_cert_exception_sub)
        }
        root.addView(text(context.getString(title), 16f, colorFor(state), bold = true).apply {
            setPadding(0, dp(18), 0, 0)
        })
        root.addView(text(sub, 14f, onVariant).apply { setPadding(0, dp(6), 0, 0) })
        if (state == Security.CERT_ERROR && com.orbit.browser.util.LocalHosts.isLocal(host)) {
            root.addView(text(context.getString(R.string.ssl_err_local), 14f, onSurface).apply {
                setPadding(0, dp(12), 0, 0)
            })
        }

        // Sertifika ayrıntıları: düğmeyle açılır.
        val cert = certificate ?: error?.certificate
        if (cert != null) {
            val details = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(0, dp(4), 0, 0)
            }
            fun row(label: Int, value: String) {
                if (value.isBlank()) return
                details.addView(text(context.getString(label), 12f, onVariant).apply { setPadding(0, dp(10), 0, 0) })
                details.addView(text(value, 14f, onSurface).apply { setTextIsSelectable(true) })
            }
            row(R.string.cert_issued_to, name(cert.issuedTo))
            row(R.string.cert_issued_by, name(cert.issuedBy))
            val fmt = DateFormat.getDateInstance(DateFormat.MEDIUM)
            val from = cert.validNotBeforeDate
            val to = cert.validNotAfterDate
            if (from != null && to != null) {
                row(R.string.cert_validity, context.getString(R.string.cert_validity_range, fmt.format(from), fmt.format(to)))
            }
            com.orbit.browser.browser.SslExceptions.fingerprint(cert)?.let { fp ->
                row(R.string.cert_sha256, fp)
                (details.getChildAt(details.childCount - 1) as TextView).typeface = Typeface.MONOSPACE
            }
            val toggle = text(context.getString(R.string.cert_show), 15f, primary, bold = true).apply {
                setPadding(0, dp(12), 0, dp(12))
                background = selectable()
                setOnClickListener {
                    val open = details.visibility != View.VISIBLE
                    details.visibility = if (open) View.VISIBLE else View.GONE
                    setText(if (open) R.string.cert_hide else R.string.cert_show)
                }
            }
            root.addView(toggle, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            root.addView(details)
        } else if (state != Security.NOT_SECURE) {
            root.addView(text(context.getString(R.string.cert_none), 14f, onVariant).apply { setPadding(0, dp(12), 0, 0) })
        }

        certActions?.let { addCertActions(root, dialog, it, cert) }
        if (onRevoke != null) {
            root.addView(text(context.getString(R.string.ssl_revoke), 15f, primary, bold = true).apply {
                setPadding(0, dp(12), 0, dp(12))
                background = selectable()
                setOnClickListener { dialog.dismiss(); onRevoke.invoke() }
            })
        }

        if (permissions != null && host.isNotEmpty()) addPermissions(root, permissions, onSurface, onVariant, primary)
        siteData?.let { addSiteData(root, dialog, it, onSurface, onVariant, primary) }

        if (onShield != null) {
            root.addView(text(context.getString(R.string.shield_title), 15f, primary, bold = true).apply {
                setPadding(0, dp(12), 0, dp(12))
                background = selectable()
                setOnClickListener { dialog.dismiss(); onShield.invoke() }
            })
        }

        dialog.setContentView(ScrollView(context).apply { addView(root) })
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
        return dialog
    }

    /**
     * Güvenli seçenek öne çıkar, devam etmek ikincildir. Parmak izi
     * okunamayan sertifikada devam seçeneği hiç sunulmaz: istisna tek bir
     * sertifikaya bağlanamazdı.
     */
    private fun addCertActions(root: LinearLayout, dialog: BottomSheetDialog, actions: CertActions, cert: SslCertificate?) {
        fun add(style: Int, label: Int, onClick: () -> Unit) = com.google.android.material.button.MaterialButton(
            context, null, style
        ).apply {
            setText(label)
            setOnClickListener { dialog.dismiss(); onClick() }
            root.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        root.addView(View(context), LinearLayout.LayoutParams(0, dp(12)))
        add(com.google.android.material.R.attr.materialButtonStyle, R.string.ssl_go_back, actions.onBack)
        if (com.orbit.browser.browser.SslExceptions.fingerprint(cert) == null) return
        // Metin düğmesi `borderlessButtonStyle`: çerçevesiz ve soluk.
        add(androidx.appcompat.R.attr.borderlessButtonStyle, R.string.ssl_proceed, actions.onProceed)
            .setTextColor(MaterialColors.getColor(root, com.google.android.material.R.attr.colorOnSurfaceVariant))
    }

    /**
     * İzin satırları: dokunmak Sor → İzin verildi → Engellendi arasında
     * dolaşır. Karar bir sonraki istekte (çoğunlukla sayfa yenilenince)
     * geçerli olur.
     */
    private fun addPermissions(
        root: LinearLayout,
        store: com.orbit.browser.data.SitePermissions,
        onSurface: Int,
        onVariant: Int,
        primary: Int
    ) {
        root.addView(text(context.getString(R.string.perm_section), 12f, onVariant, bold = true).apply {
            setPadding(0, dp(18), 0, dp(2))
        })
        val hint = text(context.getString(R.string.perm_changed_reload), 12f, onVariant).apply {
            visibility = View.GONE
        }
        val reset = text(context.getString(R.string.perm_reset), 15f, primary, bold = true).apply {
            setPadding(0, dp(12), 0, dp(12))
            background = selectable()
        }
        val refreshers = ArrayList<() -> Unit>()
        fun refreshReset() {
            reset.visibility = if (store.hasAny(host, incognito)) View.VISIBLE else View.GONE
        }
        for (kind in com.orbit.browser.data.SitePermissions.Kind.values()) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
                background = selectable()
            }
            row.addView(text(context.getString(PermissionPrompter.labelOf(kind)), 15f, onSurface),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val state = text("", 14f, onVariant)
            row.addView(state)
            val show = {
                val d = store.get(host, kind, incognito)
                state.setText(when (d) {
                    com.orbit.browser.data.SitePermissions.Decision.ASK -> R.string.perm_state_ask
                    com.orbit.browser.data.SitePermissions.Decision.ALLOW -> R.string.perm_state_allow
                    com.orbit.browser.data.SitePermissions.Decision.BLOCK -> R.string.perm_state_block
                })
                state.setTextColor(when (d) {
                    com.orbit.browser.data.SitePermissions.Decision.ASK -> onVariant
                    com.orbit.browser.data.SitePermissions.Decision.ALLOW -> colorFor(Security.SECURE)
                    com.orbit.browser.data.SitePermissions.Decision.BLOCK -> colorFor(Security.CERT_ERROR)
                })
            }
            show()
            refreshers.add(show)
            row.setOnClickListener {
                val next = when (store.get(host, kind, incognito)) {
                    com.orbit.browser.data.SitePermissions.Decision.ASK -> com.orbit.browser.data.SitePermissions.Decision.ALLOW
                    com.orbit.browser.data.SitePermissions.Decision.ALLOW -> com.orbit.browser.data.SitePermissions.Decision.BLOCK
                    com.orbit.browser.data.SitePermissions.Decision.BLOCK -> com.orbit.browser.data.SitePermissions.Decision.ASK
                }
                store.set(host, kind, incognito, next)
                show()
                refreshReset()
                hint.visibility = View.VISIBLE
            }
            root.addView(row)
        }
        reset.setOnClickListener {
            store.reset(host, incognito)
            refreshers.forEach { it() }
            refreshReset()
            hint.visibility = View.VISIBLE
        }
        refreshReset()
        root.addView(hint)
        root.addView(reset)
    }

    /**
     * Çerezler ve site verileri (Chrome/Firefox'ta da kilidin altında):
     * çerez sayısı, listeyi açan "Görüntüle" ve "Temizle".
     */
    private fun addSiteData(
        root: LinearLayout,
        dialog: BottomSheetDialog,
        data: SiteDataActions,
        onSurface: Int,
        onVariant: Int,
        primary: Int
    ) {
        root.addView(text(context.getString(R.string.site_data_title), 12f, onVariant, bold = true).apply {
            setPadding(0, dp(18), 0, dp(2))
        })
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val count = text("", 15f, onSurface).apply { setPadding(0, dp(8), 0, dp(8)) }
        fun showCount(n: Int) {
            val label = context.resources.getQuantityString(R.plurals.site_data_cookies, n, n)
            if (n == 0) {
                count.text = label
                count.setOnClickListener(null)
                count.isClickable = false
                count.background = null
                return
            }
            val view = context.getString(R.string.cookies_view)
            count.text = android.text.SpannableString("$label · $view").apply {
                setSpan(
                    android.text.style.ForegroundColorSpan(primary),
                    length - view.length, length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            count.background = selectable()
            count.setOnClickListener { data.onView(::showCount) }
        }
        showCount(data.cookieCount)
        row.addView(count, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(com.google.android.material.button.MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            setText(R.string.site_data_clear)
            setOnClickListener {
                // Chrome gibi onay: girişler ve site ayarları silinir, geri alınamaz.
                OrbitDialog(context, danger = true)
                    .setTitle(context.getString(R.string.site_data_clear_title, com.orbit.browser.util.UrlUtils.site(host)))
                    .setMessage(R.string.site_data_clear_message)
                    .setPositiveButton(R.string.site_data_clear) { _, _ ->
                        dialog.dismiss()
                        data.onClear()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(12)
        })
        root.addView(row)
    }

    private fun text(s: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun selectable() = TypedValue().let { tv ->
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        androidx.core.content.ContextCompat.getDrawable(context, tv.resourceId)
    }

    companion object {
        fun iconFor(state: Security) = when (state) {
            Security.SECURE -> R.drawable.ic_lock
            Security.NOT_SECURE -> R.drawable.ic_info_outline
            Security.CERT_ERROR, Security.CERT_EXCEPTION -> R.drawable.ic_warning
        }

        fun colorFor(state: Security) = when (state) {
            Security.SECURE -> Color.parseColor("#16A34A")
            Security.NOT_SECURE -> Color.parseColor("#EA580C")
            Security.CERT_ERROR, Security.CERT_EXCEPTION -> Color.parseColor("#DC2626")
        }

        /** "Ortak ad (Kuruluş)"; boş alanlar atlanır. */
        fun name(dn: SslCertificate.DName?): String {
            if (dn == null) return ""
            val cn = dn.cName.orEmpty()
            val o = dn.oName.orEmpty()
            return when {
                cn.isNotEmpty() && o.isNotEmpty() && o != cn -> "$cn\n$o"
                cn.isNotEmpty() -> cn
                else -> o
            }
        }

        /**
         * Sertifika hatasının kullanıcıya anlatılması. Birden çok hata varsa
         * en açıklayıcısı seçilir (tarih > alan adı > güvenilmeyen kök).
         */
        fun errorText(context: Context, error: SslError?): String {
            val cert = error?.certificate
            val fmt = DateFormat.getDateInstance(DateFormat.MEDIUM)
            // WebView (Chromium) süresi dolmuş sertifikayı da yalnızca
            // SSL_DATE_INVALID olarak bildiriyor; hangisi olduğu sertifikanın
            // tarihlerinden çıkarılır.
            val now = java.util.Date()
            val notAfter = cert?.validNotAfterDate
            val notBefore = cert?.validNotBeforeDate
            val dateBad = error != null &&
                (error.hasError(SslError.SSL_DATE_INVALID) || error.hasError(SslError.SSL_EXPIRED) ||
                    error.hasError(SslError.SSL_NOTYETVALID))
            val reason = when {
                error == null -> context.getString(R.string.ssl_err_invalid)
                dateBad && notAfter != null && now.after(notAfter) ->
                    context.getString(R.string.ssl_err_expired, fmt.format(notAfter))
                dateBad && notBefore != null && now.before(notBefore) ->
                    context.getString(R.string.ssl_err_not_yet, fmt.format(notBefore))
                dateBad -> context.getString(R.string.ssl_err_date)
                error.hasError(SslError.SSL_IDMISMATCH) ->
                    context.getString(R.string.ssl_err_mismatch, cert?.issuedTo?.cName?.ifEmpty { null } ?: "?")
                error.hasError(SslError.SSL_UNTRUSTED) ->
                    context.getString(R.string.ssl_err_untrusted) +
                        if (android.os.Build.VERSION.SDK_INT < 25) "\n" + context.getString(R.string.ssl_error_old_android) else ""
                else -> context.getString(R.string.ssl_err_invalid)
            }
            return reason
        }
    }
}
