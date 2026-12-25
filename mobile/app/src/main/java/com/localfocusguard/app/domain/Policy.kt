package com.localfocusguard.app.domain

data class Policy(
    val durationMs: Long,
    val gracePeriodMs: Long,
    val warningAtMs: Long,
    val penaltyPoints: Int,
    val abandonPenaltyPoints: Int,
    val cleanReturnMs: Long,
    val allowedTargets: List<String> = emptyList(),
) {
    fun validate(): String? {
        if (durationMs <= 0) return "duration_ms phải > 0"
        if (gracePeriodMs !in 0..300_000) return "grace_period_ms phải trong khoảng 0..=300000"
        if (warningAtMs < 0) return "warning_at_ms phải >= 0"
        if (penaltyPoints !in 1..10_000) return "penalty_points phải trong khoảng 1..=10000"
        if (abandonPenaltyPoints !in 1..10_000) return "abandon_penalty_points phải trong khoảng 1..=10000"
        if (cleanReturnMs < 0) return "clean_return_ms phải >= 0"
        return null
    }

    fun isAllowed(packageName: String): Boolean {
        val needle = packageName.trim().lowercase()
        return allowedTargets.any { it == needle }
    }

    companion object {
        const val DEFAULT_WARNING_MS = 10_000L
        const val DEFAULT_GRACE_MS = 30_000L
        const val DEFAULT_PENALTY_POINTS = 5
        const val DEFAULT_ABANDON_POINTS = 20
        const val DEFAULT_CLEAN_RETURN_MS = 5_000L

        fun fromRequest(
            durationMinutes: Int,
            gracePeriodSeconds: Int,
            penaltyPoints: Int?,
            abandonPenaltyPoints: Int?,
            allowedTargets: List<String>,
        ): Result<Policy> {
            if (durationMinutes !in 1..480) {
                return Result.failure(IllegalArgumentException("duration_minutes phải trong khoảng 1..=480"))
            }
            if (gracePeriodSeconds !in 0..300) {
                return Result.failure(IllegalArgumentException("grace_period_seconds phải trong khoảng 0..=300"))
            }
            val policy = Policy(
                durationMs = durationMinutes.toLong() * 60_000L,
                gracePeriodMs = gracePeriodSeconds.toLong() * 1_000L,
                warningAtMs = DEFAULT_WARNING_MS,
                penaltyPoints = penaltyPoints ?: DEFAULT_PENALTY_POINTS,
                abandonPenaltyPoints = abandonPenaltyPoints ?: DEFAULT_ABANDON_POINTS,
                cleanReturnMs = DEFAULT_CLEAN_RETURN_MS,
                allowedTargets = normalizeTargets(allowedTargets),
            )
            val error = policy.validate()
            return if (error == null) Result.success(policy) else Result.failure(IllegalArgumentException(error))
        }

        fun normalizeTargets(targets: List<String>): List<String> =
            targets.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().sorted()
    }
}
