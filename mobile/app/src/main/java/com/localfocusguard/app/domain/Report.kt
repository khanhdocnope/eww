package com.localfocusguard.app.domain

data class ReportWindow(
    val days: Int,
    val startUtcMs: Long,
    val endUtcMs: Long,
)

data class OffenderRow(
    val platform: String,
    val appId: String,
    val appLabel: String?,
    val count: Long,
    val penaltyPoints: Long,
    val distractionMs: Long,
)

data class ReportSlice(
    val focusMs: Long,
    val graceMs: Long,
    val penalizedMs: Long,
    val focusRate: Double?,
    val completionRate: Double?,
    val penaltyPoints: Long,
    val completed: Long,
    val abandoned: Long,
    val topOffenders: List<OffenderRow>,
)

data class Report(
    val schemaVersion: Int = 1,
    val window: ReportWindow,
    val desktop: ReportSlice,
    val android: ReportSlice,
    val overall: ReportSlice,
)

data class SegmentRow(
    val platform: String,
    val phase: String,
    val startedAtUtcMs: Long,
    val endedAtUtcMs: Long,
)

data class LedgerRow(
    val platform: String,
    val points: Long,
)

data class ViolationRow(
    val platform: String,
    val appId: String,
    val appLabel: String?,
    val distractionMs: Long,
    val points: Long,
)

data class OutcomeRow(
    val platform: String,
    val state: String,
)

data class ReportInput(
    val segments: List<SegmentRow> = emptyList(),
    val ledger: List<LedgerRow> = emptyList(),
    val violations: List<ViolationRow> = emptyList(),
    val outcomes: List<OutcomeRow> = emptyList(),
)

fun buildSlice(
    platform: String?,
    startUtcMs: Long,
    endUtcMs: Long,
    input: ReportInput,
): ReportSlice {
    fun matches(p: String): Boolean = platform == null || platform == p

    var focusMs = 0L
    var graceMs = 0L
    var penalizedMs = 0L
    for (seg in input.segments) {
        if (!matches(seg.platform)) continue
        val a = maxOf(seg.startedAtUtcMs, startUtcMs)
        val b = minOf(seg.endedAtUtcMs, endUtcMs)
        val ms = (b - a).coerceAtLeast(0L)
        when (seg.phase) {
            "RUNNING" -> focusMs += ms
            "GRACE" -> graceMs += ms
            "PENALIZED" -> penalizedMs += ms
        }
    }
    val active = focusMs + graceMs + penalizedMs
    val focusRate = if (active > 0L) focusMs.toDouble() / active.toDouble() else null

    val penaltyPoints = input.ledger.filter { matches(it.platform) }.sumOf { it.points }

    var completed = 0L
    var abandoned = 0L
    for (row in input.outcomes) {
        if (!matches(row.platform)) continue
        when (row.state) {
            "COMPLETED" -> completed += 1
            "ABANDONED" -> abandoned += 1
        }
    }
    val totalOutcomes = completed + abandoned
    val completionRate = if (totalOutcomes > 0L) completed.toDouble() / totalOutcomes.toDouble() else null

    data class MutableOffender(
        val platform: String,
        val appId: String,
        var appLabel: String?,
        var count: Long = 0,
        var penaltyPoints: Long = 0,
        var distractionMs: Long = 0,
    )

    val grouped = LinkedHashMap<Pair<String, String>, MutableOffender>()
    for (v in input.violations) {
        if (!matches(v.platform)) continue
        if (v.appId.isEmpty()) continue
        val key = v.platform to v.appId
        val entry = grouped.getOrPut(key) {
            MutableOffender(v.platform, v.appId, v.appLabel)
        }
        entry.count += 1
        entry.penaltyPoints += v.points
        entry.distractionMs += v.distractionMs
        if (entry.appLabel.isNullOrEmpty() && !v.appLabel.isNullOrEmpty()) {
            entry.appLabel = v.appLabel
        }
    }

    val top = grouped.values
        .map {
            OffenderRow(
                platform = it.platform,
                appId = it.appId,
                appLabel = it.appLabel,
                count = it.count,
                penaltyPoints = it.penaltyPoints,
                distractionMs = it.distractionMs,
            )
        }
        .sortedWith(
            compareByDescending<OffenderRow> { it.penaltyPoints }
                .thenByDescending { it.count }
                .thenByDescending { it.distractionMs }
                .thenBy { it.appLabel?.takeIf { label -> label.isNotEmpty() } ?: it.appId }
                .thenBy { it.platform }
                .thenBy { it.appId },
        )
        .take(10)

    return ReportSlice(
        focusMs = focusMs,
        graceMs = graceMs,
        penalizedMs = penalizedMs,
        focusRate = focusRate,
        completionRate = completionRate,
        penaltyPoints = penaltyPoints,
        completed = completed,
        abandoned = abandoned,
        topOffenders = top,
    )
}

fun buildReport(days: Int, startUtcMs: Long, endUtcMs: Long, input: ReportInput): Report = Report(
    schemaVersion = 1,
    window = ReportWindow(days, startUtcMs, endUtcMs),
    desktop = buildSlice("windows", startUtcMs, endUtcMs, input),
    android = buildSlice("android", startUtcMs, endUtcMs, input),
    overall = buildSlice(null, startUtcMs, endUtcMs, input),
)
