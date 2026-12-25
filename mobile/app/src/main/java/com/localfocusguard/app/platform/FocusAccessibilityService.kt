package com.localfocusguard.app.platform

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

/**
 * Chỉ nhận TYPE_WINDOW_STATE_CHANGED để biết package đang foreground.
 * `canRetrieveWindowContent=false` trong res/xml/accessibility_service_config.xml:
 * không đọc cây cửa sổ, không đọc text, không ghi phím.
 *
 * Service này là tùy chọn; nếu người dùng chưa bật, UsageStatsProbe là fallback.
 */
class FocusAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        connected = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.takeIf { it.isNotEmpty() } ?: return
        lastPackage = pkg
        lastEventMonoMs = SystemClock.elapsedRealtime()
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        connected = false
        instance = null
        lastPackage = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        connected = false
        instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var instance: FocusAccessibilityService? = null

        @Volatile
        var connected: Boolean = false
            private set

        /** Đưa về màn hình chính khi hết ân hạn (tùy chọn, chỉ dùng khi overlay không khả dụng). */
        fun goHome(): Boolean = try {
            instance?.performGlobalAction(GLOBAL_ACTION_HOME) ?: false
        } catch (_: Exception) {
            false
        }

        @Volatile
        var lastPackage: String? = null
            private set

        @Volatile
        var lastEventMonoMs: Long = 0L
            private set

        fun isConnected(): Boolean = connected
    }
}
