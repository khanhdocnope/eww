package com.localfocusguard.app.guard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.localfocusguard.app.R
import com.localfocusguard.app.ui.MainActivity

object GuardNotifier {
    const val CHANNEL_SESSION = "focus_session"
    const val CHANNEL_ALERTS = "focus_alerts"
    const val FOREGROUND_NOTIFICATION_ID = 1001
    private const val ALERT_NOTIFICATION_BASE = 2000

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val session = NotificationChannel(
            CHANNEL_SESSION,
            "Phiên tập trung",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Thông báo thường trực hiển thị thời gian còn lại của phiên."
            setShowBadge(false)
        }
        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            "Cảnh báo xao nhãng",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Cảnh báo sắp hết ân hạn, trừ điểm, hoàn thành phiên."
        }
        manager.createNotificationChannel(session)
        manager.createNotificationChannel(alerts)
    }

    private fun contentIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun ongoing(context: Context, view: SessionView): Notification {
        val minutes = view.remainingMs / 60_000
        val seconds = (view.remainingMs % 60_000) / 1000
        val phaseLabel = when (view.phase) {
            com.localfocusguard.app.domain.Phase.RUNNING -> "Đang tập trung"
            com.localfocusguard.app.domain.Phase.GRACE -> "Ân hạn — quay lại ngay"
            com.localfocusguard.app.domain.Phase.PENALIZED -> "Đã bị trừ điểm"
            else -> "Đang chạy"
        }
        return NotificationCompat.Builder(context, CHANNEL_SESSION)
            .setSmallIcon(R.drawable.ic_focus_guard)
            .setContentTitle("Local Focus Guard — $phaseLabel")
            .setContentText(
                "Còn %02d:%02d • %s".format(minutes, seconds, view.task ?: "Phiên tập trung"),
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentIntent(context))
            .build()
    }

    fun alert(context: Context, title: String, message: String) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_focus_guard)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentIntent(context))
            .build()
        try {
            val id = ALERT_NOTIFICATION_BASE + ((System.currentTimeMillis() / 1000L) % 1000L).toInt()
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // Người dùng chưa cấp POST_NOTIFICATIONS (Android 13+): bỏ qua, không crash.
        } catch (_: Exception) {
            // Bỏ qua lỗi notification để không làm gián đoạn phiên.
        }
    }

    fun cancelAlerts(context: Context) {
        // Không cần hủy từng alert; autoCancel khi người dùng bấm. Giữ hàm cho tương lai.
    }
}
