package com.localfocusguard.app.data

import com.localfocusguard.app.domain.Phase
import com.localfocusguard.app.domain.Policy

data class SessionRow(
    val id: String,
    val task: String,
    val platform: String,
    val durationMs: Long,
    val gracePeriodMs: Long,
    val warningAtMs: Long,
    val penaltyPoints: Int,
    val abandonPenaltyPoints: Int,
    val cleanReturnMs: Long,
    val allowedTargetsJson: String,
    val authorityDeviceId: String,
    val fencingToken: Long,
    val revision: Long,
    val state: String,
    val startedAtUtcMs: Long,
    val deadlineAtUtcMs: Long,
    val endedAtUtcMs: Long?,
    val endReason: String?,
    val createdAtUtcMs: Long,
) {
    fun policy(): Policy = Policy(
        durationMs = durationMs.coerceAtLeast(1L),
        gracePeriodMs = gracePeriodMs.coerceAtLeast(0L),
        warningAtMs = warningAtMs.coerceAtLeast(0L),
        penaltyPoints = penaltyPoints.coerceAtLeast(1),
        abandonPenaltyPoints = abandonPenaltyPoints.coerceAtLeast(1),
        cleanReturnMs = cleanReturnMs.coerceAtLeast(0L),
        allowedTargets = parseTargets(allowedTargetsJson),
    )

    fun phase(): Phase = Phase.fromDb(state)

    private fun parseTargets(raw: String): List<String> = try {
        val arr = org.json.JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim().lowercase()
                if (s.isNotEmpty()) add(s)
            }
        }
    } catch (_: Exception) {
        emptyList()
    }
}

data class NewSession(
    val id: String,
    val task: String,
    val platform: String,
    val policy: Policy,
    val authorityDeviceId: String,
    val startedAtUtcMs: Long,
    val startedMonoMs: Long,
    val deadlineAtUtcMs: Long,
    val createdAtUtcMs: Long,
)

data class ViolationInput(
    val sessionId: String,
    val deviceId: String,
    val platform: String,
    val appId: String,
    val appLabel: String?,
    val windowTitle: String?,
    val episodeStartedAtUtcMs: Long,
    val penalizedAtUtcMs: Long,
    val distractionMs: Long,
    val points: Int,
    val eventMonoMs: Long,
    val newRevision: Long,
)

data class AbandonInput(
    val sessionId: String,
    val deviceId: String,
    val platform: String,
    val startedAtUtcMs: Long,
    val endedAtUtcMs: Long,
    val points: Int,
    val eventMonoMs: Long,
    val newRevision: Long,
)

data class OutboxEvent(
    val eventId: String,
    val sessionId: String,
    val deviceId: String,
    val seq: Long,
    val kind: String,
    val occurredAtUtcMs: Long,
    val deviceMonotonicMs: Long,
    val payloadJson: String,
)
