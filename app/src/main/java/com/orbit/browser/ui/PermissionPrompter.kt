package com.orbit.browser.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.orbit.browser.R
import com.orbit.browser.browser.Tab
import com.orbit.browser.data.SitePermissions
import com.orbit.browser.data.SitePermissions.Decision
import com.orbit.browser.data.SitePermissions.Kind

/**
 * Sayfaların kamera, mikrofon, konum ve korumalı içerik isteklerini
 * yönetir: kayıtlı karar varsa uygular, yoksa kullanıcıya sorar ve kararı
 * site için hatırlar; izin verilen özellik için gerekirse Android'in kendi
 * çalışma anı iznini ister.
 *
 * Etkinliğin alan başlatıcısında oluşturulmalı (izin isteği başlatıcısı
 * etkinlik başlamadan kaydedilmek zorunda).
 */
class PermissionPrompter(private val activity: ComponentActivity) {

    /** Etkinliğe bağlam bağlanmadan (alan başlatıcısında) oluşturulamaz; ilk kullanımda. */
    val store by lazy { SitePermissions(activity) }

    private var pendingOs: (() -> Unit)? = null
    private val osLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val cb = pendingOs
        pendingOs = null
        cb?.invoke()
    }

    private var dialog: AlertDialog? = null
    private var dialogFor: Any? = null

    fun onPermissionRequest(tab: Tab, request: PermissionRequest) {
        val host = request.origin?.host.orEmpty()
        val kinds = request.resources.mapNotNull(::kindOf).distinct()
        if (host.isEmpty() || kinds.isEmpty()) {
            request.deny()
            return
        }
        val decided = kinds.associateWith { store.get(host, it, tab.incognito) }
        val allowed = decided.filterValues { it == Decision.ALLOW }.keys.toList()
        val ask = decided.filterValues { it == Decision.ASK }.keys.toList()
        if (ask.isEmpty()) {
            finish(request, allowed)
            return
        }
        prompt(request, host, ask) { allow ->
            if (allow != null) for (k in ask) store.set(host, k, tab.incognito, if (allow) Decision.ALLOW else Decision.BLOCK)
            finish(request, if (allow == true) allowed + ask else allowed)
        }
    }

    fun onPermissionRequestCanceled(request: PermissionRequest) {
        if (dialogFor === request) dismiss()
    }

    fun onGeolocation(tab: Tab, origin: String, callback: GeolocationPermissions.Callback) {
        val host = Uri.parse(origin).host.orEmpty()
        val answer = { ok: Boolean -> callback.invoke(origin, ok, false) }
        when (store.get(host, Kind.LOCATION, tab.incognito)) {
            Decision.ALLOW -> ensureOs(listOf(Kind.LOCATION)) { answer(it.isNotEmpty()) }
            Decision.BLOCK -> answer(false)
            Decision.ASK -> prompt(callback, host, listOf(Kind.LOCATION)) { allow ->
                if (allow != null) store.set(host, Kind.LOCATION, tab.incognito, if (allow) Decision.ALLOW else Decision.BLOCK)
                if (allow == true) ensureOs(listOf(Kind.LOCATION)) { answer(it.isNotEmpty()) } else answer(false)
            }
        }
    }

    fun onGeolocationHidePrompt() = dismiss()

    private fun finish(request: PermissionRequest, kinds: List<Kind>) {
        if (kinds.isEmpty()) {
            request.deny()
            return
        }
        ensureOs(kinds) { granted ->
            val res = granted.flatMap(::resourcesOf).filter { it in request.resources }.toTypedArray()
            if (res.isEmpty()) request.deny() else request.grant(res)
        }
    }

    /** Android izni gereken türler için izni ister; [done] izni olan türlerle çağrılır. */
    private fun ensureOs(kinds: List<Kind>, done: (List<Kind>) -> Unit) {
        val missing = kinds.flatMap(::osPermissionsOf).distinct().filter {
            ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty() || android.os.Build.VERSION.SDK_INT < 23) {
            done(kinds)
            return
        }
        if (pendingOs != null) {
            // Başka bir istek sistem izin penceresini bekliyor.
            done(kinds.filter(::hasOs))
            return
        }
        pendingOs = { done(kinds.filter(::hasOs)) }
        osLauncher.launch(missing.toTypedArray())
    }

    private fun hasOs(kind: Kind): Boolean {
        val perms = osPermissionsOf(kind)
        if (perms.isEmpty()) return true
        // Konum: yaklaşık konum izni de yeter.
        return perms.any { ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED }
    }

    /** [result]: true izin, false engelle (ikisi de hatırlanır), null kapatıldı (hatırlanmaz). */
    private fun prompt(owner: Any, host: String, kinds: List<Kind>, result: (Boolean?) -> Unit) {
        if (dialog?.isShowing == true || activity.isFinishing) {
            result(null)
            return
        }
        var answered = false
        val names = kinds.joinToString("\n") { "•  " + activity.getString(labelOf(it)) }
        dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.perm_prompt_title, host))
            .setMessage(names)
            .setPositiveButton(R.string.perm_allow) { _, _ -> answered = true; result(true) }
            .setNegativeButton(R.string.perm_block) { _, _ -> answered = true; result(false) }
            .setOnDismissListener {
                if (!answered) {
                    answered = true
                    result(null)
                }
                dialog = null
                dialogFor = null
            }
            .show()
        dialogFor = owner
    }

    private fun dismiss() {
        dialog?.dismiss()
    }

    companion object {
        fun labelOf(kind: Kind) = when (kind) {
            Kind.CAMERA -> R.string.perm_camera
            Kind.MICROPHONE -> R.string.perm_microphone
            Kind.LOCATION -> R.string.perm_location
            Kind.PROTECTED_MEDIA -> R.string.perm_protected_media
        }

        private fun kindOf(resource: String): Kind? = when (resource) {
            PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Kind.CAMERA
            PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Kind.MICROPHONE
            PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> Kind.PROTECTED_MEDIA
            else -> null
        }

        private fun resourcesOf(kind: Kind): List<String> = when (kind) {
            Kind.CAMERA -> listOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
            Kind.MICROPHONE -> listOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
            Kind.PROTECTED_MEDIA -> listOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)
            Kind.LOCATION -> emptyList()
        }

        private fun osPermissionsOf(kind: Kind): List<String> = when (kind) {
            Kind.CAMERA -> listOf(Manifest.permission.CAMERA)
            Kind.MICROPHONE -> listOf(Manifest.permission.RECORD_AUDIO)
            Kind.LOCATION -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            Kind.PROTECTED_MEDIA -> emptyList()
        }
    }
}
