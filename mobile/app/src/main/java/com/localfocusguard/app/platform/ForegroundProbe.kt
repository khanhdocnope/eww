package com.localfocusguard.app.platform

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager

/** Cờ UI Guard đang thực sự hiển thị (MainActivity resumed), không tính overlay. */
object AppVisibility {
    @Volatile
    var isVisible: Boolean = false
}

/** Xác định package foreground từ Accessibility (ưu tiên) hoặc UsageStats; không bao giờ ném lỗi. */
object ForegroundProbe {
    @Volatile
    private var lastNonOwn: String? = null

    fun probe(
        context: Context,
        ownPackage: String,
        nowWallMs: Long,
        guardOn: Boolean,
    ): String? {
        try {
            val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (power != null && !power.isInteractive) return null
            val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (keyguard != null && keyguard.isKeyguardLocked) return null

            val fromAccessibility = if (FocusAccessibilityService.isConnected()) {
                FocusAccessibilityService.lastPackage
            } else {
                null
            }
            val raw = fromAccessibility ?: UsageStatsProbe.poll(context, nowWallMs) ?: return null
            if (raw == ownPackage) {
                if (AppVisibility.isVisible) return ownPackage
                // Overlay của Guard có thể bị báo là cửa sổ foreground của chính app này.
                // Khi đang guard, giữ app trước đó để không vô tình "hợp lệ hoá" kẻ xao nhãng.
                if (guardOn) return lastNonOwn ?: ownPackage
                return ownPackage
            }
            lastNonOwn = raw
            return raw
        } catch (_: Exception) {
            return null
        }
    }

    fun reset() {
        lastNonOwn = null
    }
}

/** Danh sách package hệ thống/không tính là xao nhãng. Không ignore ứng dụng thường. */
object IgnoreList {
    fun packages(context: Context): Set<String> {
        val result = linkedSetOf(
            context.packageName,
            "com.android.systemui",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
        )
        try {
            val pm = context.packageManager
            val homeIntent = android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_HOME)
            for (ri in pm.queryIntentActivities(homeIntent, 0)) {
                result += ri.activityInfo.packageName
            }
            val resolved = pm.resolveActivity(homeIntent, 0)
            if (resolved != null) result += resolved.activityInfo.packageName
        } catch (_: Exception) {
            // Bỏ qua: vẫn còn các package mặc định ở trên.
        }
        try {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.enabledInputMethodList?.forEach { result += it.packageName }
        } catch (_: Exception) {
            // Không bắt buộc.
        }
        try {
            val defaultIme = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            defaultIme?.substringBefore('/')?.takeIf { it.isNotEmpty() }?.let { result += it }
        } catch (_: Exception) {
            // Không bắt buộc.
        }
        return result
    }
}
