package com.example.boxplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Dịch vụ nền: chỉ giữ cho app (và bộ phát nhạc trong MainActivity) không bị hệ thống tắt
 * khi chuyển sang app khác hoặc tắt màn hình. Hiện thông báo có nút Trước / Phát-Dừng / Sau.
 */
class PlaybackService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Gọi sớm để chắc chắn không vi phạm quy định "phải startForeground trong 5 giây"
        startForeground(NOTIF_ID, build(this, "Music-VOV", false))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val t = intent?.getStringExtra(EXTRA_TITLE) ?: "Music-VOV"
        val p = intent?.getBooleanExtra(EXTRA_PLAYING, false) ?: false
        startForeground(NOTIF_ID, build(this, t, p))
        return START_NOT_STICKY
    }

    companion object {
        const val NOTIF_ID = 7
        const val CHANNEL = "bg_play"
        const val EXTRA_TITLE = "t"
        const val EXTRA_PLAYING = "p"
        const val ACT_PREV = "com.example.musicbox.vov.PREV"
        const val ACT_TOGGLE = "com.example.musicbox.vov.TOGGLE"
        const val ACT_NEXT = "com.example.musicbox.vov.NEXT"

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL) == null) {
                    val ch = NotificationChannel(CHANNEL, "Phát nền", NotificationManager.IMPORTANCE_LOW)
                    ch.setShowBadge(false)
                    nm.createNotificationChannel(ch)
                }
            }
        }

        private fun action(ctx: Context, act: String, icon: Int, label: String, req: Int): NotificationCompat.Action {
            val i = Intent(act).setPackage(ctx.packageName)
            val pi = PendingIntent.getBroadcast(ctx, req, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Action.Builder(icon, label, pi).build()
        }

        fun build(ctx: Context, title: String, playing: Boolean): Notification {
            ensureChannel(ctx)
            val open = Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val openPi = PendingIntent.getActivity(ctx, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_music)
                .setContentTitle(title)
                .setContentText(if (playing) "Đang phát" else "Đã tạm dừng")
                .setContentIntent(openPi)
                .addAction(action(ctx, ACT_PREV, R.drawable.ic_prev, "Trước", 1))
                .addAction(action(ctx, ACT_TOGGLE, if (playing) R.drawable.ic_pause else R.drawable.ic_play, if (playing) "Dừng" else "Phát", 2))
                .addAction(action(ctx, ACT_NEXT, R.drawable.ic_next, "Sau", 3))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()
        }

        // Cập nhật nội dung thông báo khi service đang chạy
        fun update(ctx: Context, title: String, playing: Boolean) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, build(ctx, title, playing))
        }
    }
}
