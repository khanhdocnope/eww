package com.localfocusguard.app.guard

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service (type `specialUse`) giữ tiến trình sống và phản ánh trạng thái phiên lên
 * notification thường trực. Engine/ticker/DB nằm ở [GuardCoordinator] — service không tự đếm giờ.
 * Không giữ wake lock vô hạn.
 */
class FocusGuardService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        GuardNotifier.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        GuardCoordinator.ensureInitialized(applicationContext)
        val view = GuardState.current()
        if (!view.active) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!enterForeground(view)) {
            // Không thể chạy foreground (hiếm): dừng service an toàn; coordinator vẫn sống nếu tiến trình còn.
            stopSelf()
            return START_NOT_STICKY
        }
        GuardCoordinator.onServiceActiveChanged(true)
        if (collectJob?.isActive != true) {
            collectJob = serviceScope.launch {
                var lastKey = ""
                GuardState.view.collect { v ->
                    if (!v.active) {
                        stopForegroundCompat()
                        stopSelf()
                        return@collect
                    }
                    val key = "${v.phase.name}|${v.remainingMs / 1000L}|${v.task}|${v.guardOn}"
                    if (key != lastKey) {
                        lastKey = key
                        updateNotification(v)
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun enterForeground(view: SessionView): Boolean = try {
        startForeground(GuardNotifier.FOREGROUND_NOTIFICATION_ID, GuardNotifier.ongoing(this, view))
        true
    } catch (_: Exception) {
        false
    }

    private fun updateNotification(view: SessionView) {
        try {
            val manager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(GuardNotifier.FOREGROUND_NOTIFICATION_ID, GuardNotifier.ongoing(this, view))
        } catch (_: Exception) {
            // Bỏ qua lỗi cập nhật notification.
        }
    }

    private fun stopForegroundCompat() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
            // Bỏ qua.
        }
    }

    override fun onDestroy() {
        collectJob?.cancel()
        serviceScope.cancel()
        GuardCoordinator.onServiceActiveChanged(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        fun start(context: Context) {
            try {
                val intent = Intent(context, FocusGuardService::class.java)
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                // Android 12+ có thể chặn FGS start từ background; không crash.
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, FocusGuardService::class.java))
            } catch (_: Exception) {
                // Bỏ qua.
            }
        }
    }
}
