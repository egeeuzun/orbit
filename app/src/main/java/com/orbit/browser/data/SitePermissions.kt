package com.orbit.browser.data

import android.content.Context
import androidx.core.content.edit

/**
 * Site başına izin kararları (kamera, mikrofon, konum, korumalı içerik).
 * Normal sekmelerde kalıcı; gizli sekmelerde yalnızca bellekte tutulur ve
 * gizli oturum bitince silinir.
 */
class SitePermissions(context: Context) {

    enum class Kind(val key: String) {
        CAMERA("camera"),
        MICROPHONE("mic"),
        LOCATION("location"),
        PROTECTED_MEDIA("drm")
    }

    enum class Decision { ASK, ALLOW, BLOCK }

    private val sp = context.applicationContext
        .getSharedPreferences("orbit_site_permissions", Context.MODE_PRIVATE)

    fun get(host: String, kind: Kind, incognito: Boolean): Decision {
        if (host.isEmpty()) return Decision.ASK
        val key = "$host|${kind.key}"
        val v = if (incognito) memory[key] else sp.getString(key, null)
        return when (v) {
            "allow" -> Decision.ALLOW
            "block" -> Decision.BLOCK
            else -> Decision.ASK
        }
    }

    fun set(host: String, kind: Kind, incognito: Boolean, decision: Decision) {
        if (host.isEmpty()) return
        val key = "$host|${kind.key}"
        val v = when (decision) {
            Decision.ALLOW -> "allow"
            Decision.BLOCK -> "block"
            Decision.ASK -> null
        }
        if (incognito) {
            if (v == null) memory.remove(key) else memory[key] = v
        } else {
            sp.edit { if (v == null) remove(key) else putString(key, v) }
        }
    }

    /** Sitenin kayıtlı kararlarını siler (hepsi yeniden sorulur). */
    fun reset(host: String, incognito: Boolean) {
        for (k in Kind.values()) set(host, k, incognito, Decision.ASK)
    }

    fun hasAny(host: String, incognito: Boolean): Boolean =
        Kind.values().any { get(host, it, incognito) != Decision.ASK }

    companion object {
        /** Gizli sekmelerin kararları; süreç ömrünce, oturum bitince silinir. */
        private val memory = java.util.concurrent.ConcurrentHashMap<String, String>()

        fun clearIncognito() = memory.clear()
    }
}
