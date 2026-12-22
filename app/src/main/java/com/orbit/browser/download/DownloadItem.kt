package com.orbit.browser.download

import org.json.JSONArray
import org.json.JSONObject

/**
 * Bir indirmenin kalıcı durumu. Parçalar ([Segment]) dosyanın bayt
 * aralıklarıdır; her biri ayrı bir HTTP bağlantısıyla indirilir ve
 * kaldığı yerden sürdürülebilir.
 */
class DownloadItem(
    val id: Long,
    val url: String,
    var fileName: String,
    var mimeType: String?,
    val userAgent: String?,
    val cookie: String?,
    val referer: String?,
    val createdAt: Long,
) {
    enum class State { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELED }

    /** Dosyanın bayt aralığı; [end] dahil. [end] < 0: boyut bilinmiyor (tek akış). */
    class Segment(val start: Long, @Volatile var end: Long, @Volatile var done: Long = 0) {
        val remaining: Long get() = if (end < 0) -1 else end - start + 1 - done
        fun toJson() = JSONObject().put("s", start).put("e", end).put("d", done)

        companion object {
            fun fromJson(o: JSONObject) = Segment(o.getLong("s"), o.getLong("e"), o.getLong("d"))
        }
    }

    @Volatile var state: State = State.QUEUED
    /** Toplam boyut; bilinmiyorsa -1. */
    @Volatile var total: Long = -1
    @Volatile var error: String? = null
    /** Hedef: Android 10+'da MediaStore içerik adresi, eskilerde dosya yolu. */
    @Volatile var target: String? = null
    /** Yönlendirmelerden sonraki gerçek adres (parçalar buraya istenir). */
    @Volatile var resolvedUrl: String? = null
    /** Sunucu parça isteğini (Range) destekliyor mu; değilse yeniden başlatılır. */
    @Volatile var resumable: Boolean = false
    @Volatile var etag: String? = null
    @Volatile var lastModified: String? = null
    @Volatile var completedAt: Long = 0
    val segments: MutableList<Segment> = ArrayList()

    // Yalnızca bellekte: arayüz için anlık hız (bayt/sn) ve etkin bağlantı sayısı.
    @Volatile var speed: Long = 0
    @Volatile var activeConnections: Int = 0

    val downloaded: Long
        get() = if (state == State.DONE && total >= 0) total
        else synchronized(segments) { segments.sumOf { it.done } }

    /** `blob:` / `data:`: kaynak sayfayla birlikte yok olur, yeniden indirilemez. */
    val isLocal: Boolean get() = LocalDownloads.handles(url)

    val isActive: Boolean get() = state == State.QUEUED || state == State.RUNNING

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("url", url); put("name", fileName)
        put("mime", mimeType); put("ref", referer)
        put("created", createdAt); put("state", state.name); put("total", total)
        put("error", error); put("target", target)
        put("completed", completedAt)
        // Biten indirme sürdürülmez: bağlantı bilgisi (oturum çerezi dahil) ve
        // parça listesi diskte tutulmaz.
        if (state == State.DONE) return@apply
        put("ua", userAgent); put("cookie", cookie); put("resolved", resolvedUrl)
        put("resumable", resumable); put("etag", etag); put("lm", lastModified)
        put("segs", JSONArray().apply { synchronized(segments) { segments.forEach { put(it.toJson()) } } })
    }

    companion object {
        private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k)

        fun fromJson(o: JSONObject): DownloadItem = DownloadItem(
            id = o.getLong("id"),
            url = o.getString("url"),
            fileName = o.getString("name"),
            mimeType = o.str("mime"),
            userAgent = o.str("ua"),
            cookie = o.str("cookie"),
            referer = o.str("ref"),
            createdAt = o.optLong("created"),
        ).apply {
            state = runCatching { State.valueOf(o.getString("state")) }.getOrDefault(State.FAILED)
            total = o.optLong("total", -1)
            error = o.str("error")
            target = o.str("target")
            resolvedUrl = o.str("resolved")
            resumable = o.optBoolean("resumable")
            etag = o.str("etag")
            lastModified = o.str("lm")
            completedAt = o.optLong("completed")
            val arr = o.optJSONArray("segs")
            if (arr != null) for (i in 0 until arr.length()) segments.add(Segment.fromJson(arr.getJSONObject(i)))
        }
    }
}
