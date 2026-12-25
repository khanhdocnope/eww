package com.localfocusguard.app.sync

import android.content.Context

data class LanConfig(
    val baseUrl: String,
    val token: String,
    val hubDeviceId: String,
    val hubName: String,
)

/** Lưu cấu hình LAN trong SharedPreferences riêng của app (không backup: allowBackup=false). */
object LanPrefs {
    private const val PREFS = "focus_guard_lan"
    private const val KEY_BASE_URL = "base_url"
    private const val KEY_TOKEN = "token"
    private const val KEY_HUB_ID = "hub_device_id"
    private const val KEY_HUB_NAME = "hub_name"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun config(context: Context): LanConfig? {
        val p = prefs(context)
        val base = p.getString(KEY_BASE_URL, null)?.takeIf { it.isNotBlank() } ?: return null
        val token = p.getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() } ?: return null
        return LanConfig(
            baseUrl = base,
            token = token,
            hubDeviceId = p.getString(KEY_HUB_ID, "") ?: "",
            hubName = p.getString(KEY_HUB_NAME, "") ?: "",
        )
    }

    fun save(context: Context, config: LanConfig) {
        prefs(context).edit()
            .putString(KEY_BASE_URL, config.baseUrl)
            .putString(KEY_TOKEN, config.token)
            .putString(KEY_HUB_ID, config.hubDeviceId)
            .putString(KEY_HUB_NAME, config.hubName)
            .apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }

    /** Chuẩn hoá địa chỉ hub: thêm http:// nếu thiếu scheme, bỏ dấu / cuối. */
    fun normalizeBaseUrl(raw: String): String? {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
        return withScheme.takeIf { it.length <= 200 }
    }
}
