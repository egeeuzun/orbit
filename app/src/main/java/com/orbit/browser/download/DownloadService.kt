package com.orbit.browser.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.format.Formatter
import android.util.Log
import androidx.core.app.NotificationCompat
import com.orbit.browser.R
import com.orbit.browser.ui.DownloadsActivity
import java.util.concurrent.atomic.AtomicInteger

/**
 * İndirme sürerken süreci ön planda tutar (ROM'ların arka plan
 * kısıtlamaları indirmeyi öldürmesin) ve ilerleme bildirimini gösterir.
 */
class DownloadService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE_ALL) {
            Downloads.pauseAll()
            return START_NOT_STICKY
        }
        pendingStarts.decrementAndGet()
        DownloadNotifier.ensureChannels(this)
        val n = DownloadNotifier.buildProgress(this)
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(DownloadNotifier.PROGRESS_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(DownloadNotifier.PROGRESS_ID, n)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Ön plan başlatılamadı: ${t.message}")
        }
        if (Downloads.activeCount == 0 && pendingStarts.get() == 0) stopSelf()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15: dataSync günlük süresi doldu; indirmeler duraklatılır.
        Downloads.pauseAll()
        stopSelf()
    }

    companion object {
        private const val TAG = "DownloadService"
        const val ACTION_PAUSE_ALL = "com.orbit.browser.download.PAUSE_ALL"

        /**
         * Başlatılmış ama [onStartCommand]'e henüz ulaşmamış istekler. Bu
         * arada `stopService` çağrılırsa Android 8+ "startForeground
         * çağrılmadı" diye uygulamayı çökertir (anında başarısız olan indirme).
         */
        private val pendingStarts = AtomicInteger(0)
        private val main = Handler(Looper.getMainLooper())

        fun start(context: Context) {
            val i = Intent(context, DownloadService::class.java)
            pendingStarts.incrementAndGet()
            try {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
            } catch (t: Throwable) {
                // Uygulama tamamen arka plandayken reddedilebilir; indirme yine de sürer.
                pendingStarts.decrementAndGet()
                Log.w(TAG, "İndirme hizmeti başlatılamadı: ${t.message}")
            }
        }

        fun stop(context: Context) {
            // Bekleyen başlatma varsa hizmet, ön plana geçince kendini kapatır.
            main.post {
                if (pendingStarts.get() == 0 && Downloads.activeCount == 0) {
                    context.stopService(Intent(context, DownloadService::class.java))
                }
            }
        }
    }
}

/** İlerleme ve tamamlanma bildirimleri. */
object DownloadNotifier {

    const val PROGRESS_ID = 4312
    private const val CH_PROGRESS = "orbit_downloads"
    private const val CH_DONE = "orbit_downloads_done"
    @Volatile private var lastPost = 0L

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager) ?: return
        if (nm.getNotificationChannel(CH_PROGRESS) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_PROGRESS, context.getString(R.string.downloads_channel), NotificationManager.IMPORTANCE_LOW)
                    .apply { setShowBadge(false); setSound(null, null) }
            )
        }
        if (nm.getNotificationChannel(CH_DONE) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CH_DONE, context.getString(R.string.downloads_done_channel), NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { setSound(null, null) }
            )
        }
    }

    private fun flags() = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)

    private fun openList(context: Context) = PendingIntent.getActivity(
        context, 0, Intent(context, DownloadsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags()
    )

    fun buildProgress(context: Context): Notification {
        val items = Downloads.activeItems()
        val total = items.sumOf { if (it.total > 0) it.total else 0 }
        val done = items.sumOf { it.downloaded }
        val speed = items.sumOf { it.speed }
        val title = when (items.size) {
            0 -> context.getString(R.string.downloads_title)
            1 -> items[0].fileName
            else -> context.resources.getQuantityString(R.plurals.downloads_active, items.size, items.size)
        }
        val text = buildString {
            append(Formatter.formatShortFileSize(context, done))
            if (total > 0) append(" / ").append(Formatter.formatShortFileSize(context, total))
            if (speed > 0) append(" · ").append(Formatter.formatShortFileSize(context, speed)).append("/s")
        }
        val pauseAll = PendingIntent.getService(
            context, 1, Intent(context, DownloadService::class.java).setAction(DownloadService.ACTION_PAUSE_ALL), flags()
        )
        return NotificationCompat.Builder(context, CH_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openList(context))
            .setProgress(100, if (total > 0) (done * 100 / total).toInt() else 0, total <= 0)
            .addAction(0, context.getString(R.string.download_pause_all), pauseAll)
            .build()
    }

    /** İlerleme bildirimini en çok saniyede bir yeniler. */
    fun progress(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastPost < 1000) return
        lastPost = now
        if (Downloads.activeCount == 0) return
        runCatching {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.notify(PROGRESS_ID, buildProgress(context))
        }
    }

    fun ended(context: Context, item: DownloadItem) {
        ensureChannels(context)
        val nm = (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager) ?: return
        val id = doneId(item.id)
        val builder = NotificationCompat.Builder(context, CH_DONE)
            .setAutoCancel(true)
            .setContentTitle(item.fileName)
        when (item.state) {
            DownloadItem.State.DONE -> {
                val view = Downloads.viewIntent(context, item)
                builder.setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentText(
                        context.getString(R.string.download_complete) + " · " +
                            Formatter.formatShortFileSize(context, item.total)
                    )
                    .setContentIntent(
                        if (view != null) PendingIntent.getActivity(context, id, view, flags()) else openList(context)
                    )
            }
            DownloadItem.State.FAILED -> builder.setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentText(context.getString(R.string.download_failed) + (item.error?.let { ": $it" } ?: ""))
                .setContentIntent(openList(context))
            else -> {
                // Duraklatma / iptal: kullanıcı kendisi yaptı, bildirim gerekmez.
                if (Downloads.activeCount == 0) nm.cancel(PROGRESS_ID)
                return
            }
        }
        runCatching { nm.notify(id, builder.build()) }
        if (Downloads.activeCount == 0) nm.cancel(PROGRESS_ID)
    }

    fun cancelDone(context: Context, id: Long) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(doneId(id))
    }

    private fun doneId(id: Long) = (id % 1_000_000).toInt() + 10_000
}
