package com.autorep.app.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.autorep.app.AutorepApplication
import com.autorep.app.R
import com.autorep.app.ui.MainActivity

/**
 * 国产安卓定制系统（MIUI/HyperOS、ColorOS、OriginOS、HarmonyOS）前台常驻保活服务，
 * 防止切换到微信后悬浮窗与无障碍进程被省电策略冻结。
 */
class OverlayKeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildForegroundNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        (applicationContext as? AutorepApplication)?.overlayController?.syncVisibility()
        return START_STICKY
    }

    private fun buildForegroundNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "破冰助手常驻服务",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "保持微信侧边破冰悬浮球稳定响应"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("HR 破冰助手运行中")
            .setContentText("进入微信聊天窗口即可点击侧边「⚡ 破冰」悬浮球")
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "autorep_keep_alive"
        private const val NOTIFICATION_ID = 10086

        fun start(context: Context) {
            val intent = Intent(context, OverlayKeepAliveService::class.java)
            context.startForegroundService(intent)
        }
    }
}
