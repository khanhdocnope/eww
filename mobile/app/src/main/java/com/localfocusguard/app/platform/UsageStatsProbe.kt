package com.localfocusguard.app.platform

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context

/**
 * Fallback khi Accessibility chưa bật. Dùng `queryEvents` cửa sổ ngắn và nhớ package
 * ACTIVITY_RESUMED gần nhất giữa các lần poll (nếu không, ở trong một app > 10 giây
 * sẽ không còn event mới và bị coi nhầm là "không xao nhãng").
 */
object UsageStatsProbe {
    private const val LOOKBACK_FIRST_MS = 10_000L
    private const val OVERLAP_MS = 1_500L

    private var lastQueryEndWallMs = 0L
    private var lastPackage: String? = null

    @Synchronized
    fun poll(context: Context, nowWallMs: Long): String? {
        if (!Permissions.hasUsageAccess(context)) {
            lastPackage = null
            lastQueryEndWallMs = 0L
            return null
        }
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val recentQuery = lastQueryEndWallMs > 0L &&
            nowWallMs >= lastQueryEndWallMs &&
            nowWallMs - lastQueryEndWallMs <= 60_000L
        val from = if (recentQuery) lastQueryEndWallMs - OVERLAP_MS else nowWallMs - LOOKBACK_FIRST_MS
        return try {
            val events = usm.queryEvents(from, nowWallMs + 1L)
            if (events != null) {
                val event = UsageEvents.Event()
                var found: String? = null
                while (events.hasNextEvent()) {
                    events.getNextEvent(event)
                    if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                        val pkg = event.packageName
                        if (!pkg.isNullOrEmpty()) found = pkg
                    }
                }
                if (found != null) lastPackage = found
            }
            lastQueryEndWallMs = nowWallMs + 1L
            lastPackage
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun reset() {
        lastQueryEndWallMs = 0L
        lastPackage = null
    }
}
