package com.localfocusguard.app.platform

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

data class PermissionState(
    val usageAccess: Boolean,
    val accessibility: Boolean,
    val overlay: Boolean,
    val notifications: Boolean,
) {
    /** Có ít nhất một nguồn quan sát foreground (Accessibility hoặc UsageStats). */
    val canMonitor: Boolean get() = accessibility || usageAccess
    val allGranted: Boolean get() = usageAccess && accessibility && overlay && notifications
}

/** Kiểm tra quyền không ném exception; mọi thao tác mở Settings đều an toàn khi thiếu Activity. */
object Permissions {
    fun snapshot(context: Context): PermissionState = PermissionState(
        usageAccess = hasUsageAccess(context),
        accessibility = FocusAccessibilityService.isConnected(),
        overlay = Settings.canDrawOverlays(context),
        notifications = areNotificationsEnabled(context),
    )

    fun hasUsageAccess(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        return try {
            val mode = appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            )
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    fun areNotificationsEnabled(context: Context): Boolean = try {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    } catch (_: Exception) {
        false
    }

    private fun launch(context: Context, intent: Intent, fallback: Intent? = null) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            if (fallback != null) {
                try {
                    context.startActivity(fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                    // Không có màn hình phù hợp: bỏ qua an toàn, UI vẫn hiển thị hướng dẫn thủ công.
                }
            }
        }
    }

    fun openUsageAccessSettings(context: Context) {
        val withPackage = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${context.packageName}"))
        launch(context, withPackage, Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
    }

    fun openAccessibilitySettings(context: Context) {
        launch(
            context,
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
    }

    fun openOverlaySettings(context: Context) {
        val withPackage = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        )
        launch(context, withPackage, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
    }

    fun openNotificationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        launch(context, intent, Intent(Settings.ACTION_SETTINGS))
    }

    fun openBatterySettings(context: Context) {
        val request = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}"),
        )
        launch(context, request, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    /** Các hãng OEM phổ biến có màn hình quản lý pin/autostart riêng; chỉ mở nếu tồn tại. */
    fun openOemPowerSettings(context: Context, manufacturer: String = android.os.Build.MANUFACTURER) {
        val candidates = when (manufacturer.lowercase()) {
            "xiaomi", "redmi", "poco" -> listOf(
                Intent().setComponent(
                    android.content.ComponentName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity",
                    ),
                ),
                Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
            )
            "samsung" -> listOf(
                Intent().setComponent(
                    android.content.ComponentName(
                        "com.samsung.android.lool",
                        "com.samsung.android.sm.ui.battery.BatteryActivity",
                    ),
                ),
            )
            "oppo", "realme", "oneplus" -> listOf(
                Intent().setComponent(
                    android.content.ComponentName(
                        "com.coloros.safecenter",
                        "com.coloros.safecenter.permission.startup.StartupAppListActivity",
                    ),
                ),
            )
            "vivo", "iqoo" -> listOf(
                Intent().setComponent(
                    android.content.ComponentName(
                        "com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                    ),
                ),
            )
            "huawei", "honor" -> listOf(
                Intent().setComponent(
                    android.content.ComponentName(
                        "com.huawei.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                    ),
                ),
            )
            else -> emptyList()
        }
        for (intent in candidates) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: Exception) {
                // Thử ứng viên kế tiếp; hết ứng viên thì mở màn hình pin chung.
            }
        }
        openBatterySettings(context)
    }
}
