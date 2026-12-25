package com.localfocusguard.app.domain

enum class Phase {
    IDLE, RUNNING, GRACE, PENALIZED, ABANDONED, COMPLETED;

    val isActive: Boolean
        get() = this == RUNNING || this == GRACE || this == PENALIZED

    companion object {
        fun fromDb(raw: String): Phase = when (raw) {
            "RUNNING" -> RUNNING
            "GRACE" -> GRACE
            "PENALIZED" -> PENALIZED
            "ABANDONED" -> ABANDONED
            "COMPLETED" -> COMPLETED
            else -> IDLE
        }
    }
}

data class Offender(
    val appId: String,
    val appLabel: String? = null,
    val windowTitle: String? = null,
)

sealed class Effect {
    data class Warn(val offending: Offender, val graceLeftMs: Long) : Effect()
    data class Violation(val offending: Offender, val distractionMs: Long, val points: Int) : Effect()
    data class Guard(val on: Boolean) : Effect()
    data class Minimize(val appId: String) : Effect()
    data object Completed : Effect()
    data class Abandoned(val points: Int) : Effect()

    /** Chuỗi ổn định dùng cho test vector dùng chung với Rust. */
    fun kind(): String = when (this) {
        is Warn -> "Warn"
        is Violation -> "Violation:$points"
        is Guard -> if (on) "GuardOn" else "GuardOff"
        is Minimize -> "Minimize"
        Completed -> "Completed"
        is Abandoned -> "Abandoned:$points"
    }
}

private data class Episode(
    val startedMonoMs: Long,
    var offending: Offender,
    var warned: Boolean,
)

/** State machine thuần, mirror 1-1 với desktop/src-tauri/src/domain/engine.rs. */
class Engine private constructor(
    var phase: Phase,
    val policy: Policy,
    val startedMonoMs: Long,
    val deadlineMonoMs: Long,
    var phaseStartedMonoMs: Long,
    private var episode: Episode?,
    private var compliantSinceMonoMs: Long?,
) {
    val isActive: Boolean
        get() = phase.isActive

    fun remainingMs(nowMonoMs: Long): Long = (deadlineMonoMs - nowMonoMs).coerceAtLeast(0L)

    fun activeOffender(): Offender? = episode?.offending

    fun tick(nowMonoMs: Long, offending: Offender?): List<Effect> {
        val effects = mutableListOf<Effect>()
        if (!phase.isActive) return effects

        // Hết giờ luôn thắng mọi trạng thái xao nhãng đang dở.
        if (nowMonoMs >= deadlineMonoMs) {
            phase = Phase.COMPLETED
            episode = null
            effects += Effect.Guard(false)
            effects += Effect.Completed
            return effects
        }

        when (phase) {
            Phase.RUNNING -> {
                if (offending != null) {
                    if (policy.gracePeriodMs == 0L) {
                        phase = Phase.PENALIZED
                        phaseStartedMonoMs = nowMonoMs
                        episode = null
                        compliantSinceMonoMs = null
                        effects += Effect.Guard(true)
                        effects += Effect.Violation(offending, 0L, policy.penaltyPoints)
                    } else {
                        val warnNow = policy.gracePeriodMs < policy.warningAtMs
                        phase = Phase.GRACE
                        phaseStartedMonoMs = nowMonoMs
                        compliantSinceMonoMs = null
                        episode = Episode(
                            startedMonoMs = nowMonoMs,
                            offending = offending,
                            warned = warnNow,
                        )
                        if (warnNow) {
                            effects += Effect.Warn(offending, policy.gracePeriodMs)
                        }
                    }
                }
            }

            Phase.GRACE -> {
                if (offending == null) {
                    phase = Phase.RUNNING
                    phaseStartedMonoMs = nowMonoMs
                    episode = null
                    compliantSinceMonoMs = nowMonoMs
                    return effects
                }

                val elapsed = (nowMonoMs - phaseStartedMonoMs).coerceAtLeast(0L)
                val warnAt = minOf(policy.warningAtMs, policy.gracePeriodMs)
                var warnEffect: Effect.Warn? = null
                var violation: Effect.Violation? = null

                val ep = episode ?: Episode(
                    startedMonoMs = phaseStartedMonoMs,
                    offending = offending,
                    warned = false,
                ).also { episode = it }
                ep.offending = offending

                if (!ep.warned && elapsed >= warnAt) {
                    ep.warned = true
                    warnEffect = Effect.Warn(
                        offending = offending,
                        graceLeftMs = (policy.gracePeriodMs - elapsed).coerceAtLeast(0L),
                    )
                }

                if (elapsed >= policy.gracePeriodMs) {
                    violation = Effect.Violation(
                        offending = ep.offending,
                        distractionMs = (nowMonoMs - ep.startedMonoMs).coerceAtLeast(0L),
                        points = policy.penaltyPoints,
                    )
                }

                warnEffect?.let { effects += it }
                violation?.let { v ->
                    phase = Phase.PENALIZED
                    phaseStartedMonoMs = nowMonoMs
                    episode = null
                    compliantSinceMonoMs = null
                    effects += Effect.Guard(true)
                    effects += v
                }
            }

            Phase.PENALIZED -> {
                if (offending != null) {
                    compliantSinceMonoMs = null
                    // Android không minimize app khác; runner dùng overlay/Guard.
                    effects += Effect.Minimize(offending.appId)
                } else {
                    val since = compliantSinceMonoMs ?: nowMonoMs.also { compliantSinceMonoMs = it }
                    if (nowMonoMs - since >= policy.cleanReturnMs) {
                        phase = Phase.RUNNING
                        phaseStartedMonoMs = nowMonoMs
                        compliantSinceMonoMs = nowMonoMs
                        effects += Effect.Guard(false)
                    }
                }
            }

            Phase.IDLE, Phase.ABANDONED, Phase.COMPLETED -> Unit
        }
        return effects
    }

    fun abandon(nowMonoMs: Long, confirmed: Boolean): List<Effect> {
        if (!confirmed || !phase.isActive) return emptyList()
        phase = Phase.ABANDONED
        phaseStartedMonoMs = nowMonoMs
        episode = null
        return listOf(
            Effect.Guard(false),
            Effect.Abandoned(policy.abandonPenaltyPoints),
        )
    }

    companion object {
        fun start(policy: Policy, nowMonoMs: Long): Engine = Engine(
            phase = Phase.RUNNING,
            policy = policy,
            startedMonoMs = nowMonoMs,
            deadlineMonoMs = nowMonoMs + policy.durationMs,
            phaseStartedMonoMs = nowMonoMs,
            episode = null,
            compliantSinceMonoMs = nowMonoMs,
        )

        fun resumeRunning(policy: Policy, remainingMs: Long, nowMonoMs: Long): Engine =
            resumePhase(policy, Phase.RUNNING, remainingMs, nowMonoMs)

        /** Khôi phục phiên với phase đã lưu; episode dở dang không khôi phục (bắt đầu lại ân hạn). */
        fun resumePhase(policy: Policy, phase: Phase, remainingMs: Long, nowMonoMs: Long): Engine {
            val safePhase = if (phase.isActive) phase else Phase.RUNNING
            val remaining = remainingMs.coerceAtLeast(0L)
            val elapsed = (policy.durationMs - remaining).coerceAtLeast(0L)
            return Engine(
                phase = safePhase,
                policy = policy,
                startedMonoMs = (nowMonoMs - elapsed).coerceAtLeast(0L),
                deadlineMonoMs = nowMonoMs + remaining,
                phaseStartedMonoMs = nowMonoMs,
                episode = null,
                compliantSinceMonoMs = if (safePhase == Phase.PENALIZED) null else nowMonoMs,
            )
        }
    }
}
