package com.localfocusguard.app.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.localfocusguard.app.domain.Ids
import com.localfocusguard.app.domain.LedgerRow
import com.localfocusguard.app.domain.OutcomeRow
import com.localfocusguard.app.domain.ReportInput
import com.localfocusguard.app.domain.SegmentRow
import com.localfocusguard.app.domain.ViolationRow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Truy cập SQLite local-first. Mirror các thao tác của `desktop/src-tauri/src/db/mod.rs`:
 * mọi chuyển trạng thái ghi `session_events` append-only + cập nhật projection trong cùng transaction.
 */
class FocusRepository(private val helper: DbHelper) {

    private val db: SQLiteDatabase
        get() = helper.writableDatabase

    // ---------------------------------------------------------------- devices/config

    fun ensureDevice(id: String, name: String, platform: String, nowUtcMs: Long) {
        val cv = ContentValues().apply {
            put("id", id)
            put("name", name)
            put("platform", platform)
            put("created_at_utc_ms", nowUtcMs)
        }
        db.insertWithOnConflict("devices", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun getConfig(key: String): String? =
        db.rawQuery("SELECT value_json FROM app_config WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    fun setConfig(key: String, value: String, nowUtcMs: Long) {
        db.execSQL(
            """INSERT INTO app_config(key, value_json, revision, updated_at_utc_ms)
               VALUES (?, ?, 1, ?)
               ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json,
                   revision = app_config.revision + 1, updated_at_utc_ms = excluded.updated_at_utc_ms""",
            arrayOf(key, value, nowUtcMs),
        )
    }

    // ---------------------------------------------------------------- sessions

    private fun cursorToSession(c: Cursor): SessionRow = SessionRow(
        id = c.getString(c.getColumnIndexOrThrow("id")),
        task = c.getString(c.getColumnIndexOrThrow("task")),
        platform = c.getString(c.getColumnIndexOrThrow("platform")),
        durationMs = c.getLong(c.getColumnIndexOrThrow("duration_ms")),
        gracePeriodMs = c.getLong(c.getColumnIndexOrThrow("grace_period_ms")),
        warningAtMs = c.getLong(c.getColumnIndexOrThrow("warning_at_ms")),
        penaltyPoints = c.getInt(c.getColumnIndexOrThrow("penalty_points")),
        abandonPenaltyPoints = c.getInt(c.getColumnIndexOrThrow("abandon_penalty_points")),
        cleanReturnMs = c.getLong(c.getColumnIndexOrThrow("clean_return_ms")),
        allowedTargetsJson = c.getString(c.getColumnIndexOrThrow("allowed_targets_json")),
        authorityDeviceId = c.getString(c.getColumnIndexOrThrow("authority_device_id")),
        fencingToken = c.getLong(c.getColumnIndexOrThrow("fencing_token")),
        revision = c.getLong(c.getColumnIndexOrThrow("revision")),
        state = c.getString(c.getColumnIndexOrThrow("state")),
        startedAtUtcMs = c.getLong(c.getColumnIndexOrThrow("started_at_utc_ms")),
        deadlineAtUtcMs = c.getLong(c.getColumnIndexOrThrow("deadline_at_utc_ms")),
        endedAtUtcMs = c.getLongOrNull("ended_at_utc_ms"),
        endReason = c.getStringOrNull("end_reason"),
        createdAtUtcMs = c.getLong(c.getColumnIndexOrThrow("created_at_utc_ms")),
    )

    private fun Cursor.getLongOrNull(name: String): Long? {
        val i = getColumnIndexOrThrow(name)
        return if (isNull(i)) null else getLong(i)
    }

    private fun Cursor.getStringOrNull(name: String): String? {
        val i = getColumnIndexOrThrow(name)
        return if (isNull(i)) null else getString(i)
    }

    private val sessionColumns = """
        id, task, platform, duration_ms, grace_period_ms, warning_at_ms, penalty_points,
        abandon_penalty_points, clean_return_ms, allowed_targets_json, authority_device_id,
        fencing_token, revision, state, started_at_utc_ms, deadline_at_utc_ms, ended_at_utc_ms,
        end_reason, created_at_utc_ms
    """.trimIndent()

    fun activeSession(): SessionRow? =
        db.rawQuery(
            "SELECT $sessionColumns FROM sessions WHERE state IN ('RUNNING','GRACE','PENALIZED') ORDER BY started_at_utc_ms DESC LIMIT 1",
            null,
        ).use { c -> if (c.moveToFirst()) cursorToSession(c) else null }

    fun sessionById(id: String): SessionRow? =
        db.rawQuery("SELECT $sessionColumns FROM sessions WHERE id = ?", arrayOf(id)).use { c ->
            if (c.moveToFirst()) cursorToSession(c) else null
        }

    fun recentSessions(limit: Int = 10): List<SessionRow> =
        db.rawQuery(
            "SELECT $sessionColumns FROM sessions ORDER BY started_at_utc_ms DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            buildList { while (c.moveToNext()) add(cursorToSession(c)) }
        }

    fun startSession(new: NewSession) {
        val d = db
        d.beginTransaction()
        try {
            val allowedJson = JSONArray(new.policy.allowedTargets).toString()
            d.execSQL(
                """INSERT INTO sessions(id, task, platform, duration_ms, grace_period_ms, warning_at_ms,
                       penalty_points, abandon_penalty_points, clean_return_ms, allowed_targets_json,
                       authority_device_id, fencing_token, revision, state, started_at_utc_ms,
                       deadline_at_utc_ms, ended_at_utc_ms, end_reason, created_at_utc_ms)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, 0, 'RUNNING', ?, ?, NULL, NULL, ?)""",
                arrayOf(
                    new.id, new.task, new.platform, new.policy.durationMs, new.policy.gracePeriodMs,
                    new.policy.warningAtMs, new.policy.penaltyPoints, new.policy.abandonPenaltyPoints,
                    new.policy.cleanReturnMs, allowedJson, new.authorityDeviceId,
                    new.startedAtUtcMs, new.deadlineAtUtcMs, new.createdAtUtcMs,
                ),
            )
            val payload = JSONObject()
                .put("platform", new.platform)
                .put("task", new.task)
                .put(
                    "config",
                    JSONObject()
                        .put("duration_ms", new.policy.durationMs)
                        .put("grace_period_ms", new.policy.gracePeriodMs)
                        .put("warning_at_ms", new.policy.warningAtMs)
                        .put("penalty_points", new.policy.penaltyPoints)
                        .put("abandon_penalty_points", new.policy.abandonPenaltyPoints)
                        .put("clean_return_ms", new.policy.cleanReturnMs)
                        .put("allowed_targets", JSONArray(new.policy.allowedTargets)),
                )
                .put("started_at_utc_ms", new.startedAtUtcMs)
                .put("deadline_at_utc_ms", new.deadlineAtUtcMs)
            appendEvent(
                d, new.id, new.authorityDeviceId, "SESSION_STARTED",
                new.startedAtUtcMs, new.startedMonoMs, payload, enqueueLan = true,
            )
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun updatePhase(
        sessionId: String,
        deviceId: String,
        newPhase: String,
        newRevision: Long,
        wallMs: Long,
        monoMs: Long,
        payload: JSONObject,
    ) {
        val d = db
        d.beginTransaction()
        try {
            val changed = d.compileStatement(
                "UPDATE sessions SET state = ?, revision = ? WHERE id = ? AND state IN ('RUNNING','GRACE','PENALIZED')",
            ).use { st ->
                st.bindString(1, newPhase)
                st.bindLong(2, newRevision)
                st.bindString(3, sessionId)
                st.executeUpdateDelete().toLong()
            }
            check(changed == 1L) { "SESSION_NOT_ACTIVE" }
            appendEvent(d, sessionId, deviceId, "PHASE_CHANGED", wallMs, monoMs, payload, enqueueLan = true)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun recordViolation(input: ViolationInput) {
        val d = db
        d.beginTransaction()
        try {
            val violationId = Ids.uuidV7()
            val sourceKey = "violation:$violationId"
            val payload = JSONObject()
                .put("violation_id", violationId)
                .put("source_key", sourceKey)
                .put("platform", input.platform)
                .put("platform_kind", "DISTRACTION")
                .put("app_id", input.appId)
                .put("app_label", input.appLabel ?: JSONObject.NULL)
                .put("window_title", input.windowTitle ?: JSONObject.NULL)
                .put("episode_started_at_utc_ms", input.episodeStartedAtUtcMs)
                .put("distraction_ms", input.distractionMs)
                .put("points", input.points)
            val eventId = appendEvent(
                d, input.sessionId, input.deviceId, "VIOLATION_RECORDED",
                input.penalizedAtUtcMs, input.eventMonoMs, payload, enqueueLan = true,
            )
            d.execSQL(
                """INSERT INTO violations(id, session_id, device_id, platform, kind, app_id, app_label,
                       window_title, episode_started_at_utc_ms, penalized_at_utc_ms, distraction_ms, points, event_id)
                   VALUES (?, ?, ?, ?, 'DISTRACTION', ?, ?, ?, ?, ?, ?, ?, ?)""",
                arrayOf(
                    violationId, input.sessionId, input.deviceId, input.platform, input.appId,
                    input.appLabel, input.windowTitle, input.episodeStartedAtUtcMs,
                    input.penalizedAtUtcMs, input.distractionMs, input.points, eventId,
                ),
            )
            d.execSQL(
                """INSERT INTO penalty_ledger(entry_id, session_id, device_id, platform, violation_id,
                       source_key, reason, points, occurred_at_utc_ms, event_id)
                   VALUES (?, ?, ?, ?, ?, ?, 'DISTRACTION', ?, ?, ?)""",
                arrayOf(
                    Ids.uuidV7(), input.sessionId, input.deviceId, input.platform, violationId,
                    sourceKey, input.points, input.penalizedAtUtcMs, eventId,
                ),
            )
            updateSessionStateOrThrow(
                d, input.sessionId, "PENALIZED", input.newRevision, null, null,
            )
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun completeSession(
        sessionId: String,
        deviceId: String,
        endedAtUtcMs: Long,
        eventMonoMs: Long,
        newRevision: Long,
    ) {
        val d = db
        d.beginTransaction()
        try {
            updateSessionStateOrThrow(d, sessionId, "COMPLETED", newRevision, endedAtUtcMs, "DEADLINE")
            appendEvent(
                d, sessionId, deviceId, "SESSION_COMPLETED", endedAtUtcMs, eventMonoMs,
                JSONObject().put("completed_at_utc_ms", endedAtUtcMs), enqueueLan = true,
            )
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun abandonSession(input: AbandonInput) {
        val d = db
        d.beginTransaction()
        try {
            updateSessionStateOrThrow(
                d, input.sessionId, "ABANDONED", input.newRevision, input.endedAtUtcMs, "EARLY_ABANDON",
            )
            val violationId = Ids.uuidV7()
            val sourceKey = "abandon:${input.sessionId}"
            val payload = JSONObject()
                .put("violation_id", violationId)
                .put("source_key", sourceKey)
                .put("platform", input.platform)
                .put("platform_kind", "ABANDON")
                .put("abandoned_at_utc_ms", input.endedAtUtcMs)
                .put("points", input.points)
            val eventId = appendEvent(
                d, input.sessionId, input.deviceId, "SESSION_ABANDONED",
                input.endedAtUtcMs, input.eventMonoMs, payload, enqueueLan = true,
            )
            val distractionMs = (input.endedAtUtcMs - input.startedAtUtcMs).coerceAtLeast(0L)
            d.execSQL(
                """INSERT INTO violations(id, session_id, device_id, platform, kind, app_id, app_label,
                       window_title, episode_started_at_utc_ms, penalized_at_utc_ms, distraction_ms, points, event_id)
                   VALUES (?, ?, ?, ?, 'ABANDON', NULL, NULL, NULL, ?, ?, ?, ?, ?)""",
                arrayOf(
                    violationId, input.sessionId, input.deviceId, input.platform,
                    input.startedAtUtcMs, input.endedAtUtcMs, distractionMs, input.points, eventId,
                ),
            )
            d.execSQL(
                """INSERT INTO penalty_ledger(entry_id, session_id, device_id, platform, violation_id,
                       source_key, reason, points, occurred_at_utc_ms, event_id)
                   VALUES (?, ?, ?, ?, ?, ?, 'EARLY_ABANDON', ?, ?, ?)""",
                arrayOf(
                    Ids.uuidV7(), input.sessionId, input.deviceId, input.platform, violationId,
                    sourceKey, input.points, input.endedAtUtcMs, eventId,
                ),
            )
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    private fun updateSessionStateOrThrow(
        d: SQLiteDatabase,
        sessionId: String,
        state: String,
        newRevision: Long,
        endedAtUtcMs: Long?,
        endReason: String?,
    ) {
        val sql = if (endedAtUtcMs != null) {
            "UPDATE sessions SET state = ?, revision = ?, ended_at_utc_ms = ?, end_reason = ? " +
                "WHERE id = ? AND state IN ('RUNNING','GRACE','PENALIZED')"
        } else {
            "UPDATE sessions SET state = ?, revision = ? " +
                "WHERE id = ? AND state IN ('RUNNING','GRACE','PENALIZED')"
        }
        val changed = d.compileStatement(sql).use { st ->
            st.bindString(1, state)
            st.bindLong(2, newRevision)
            if (endedAtUtcMs != null) {
                st.bindLong(3, endedAtUtcMs)
                st.bindString(4, endReason ?: "")
                st.bindString(5, sessionId)
            } else {
                st.bindString(3, sessionId)
            }
            st.executeUpdateDelete().toLong()
        }
        // Chỉ hợp lệ khi phiên còn active; nếu không, ném lỗi để rollback cả transaction.
        if (changed != 1L) error("SESSION_NOT_ACTIVE")
    }

    /**
     * Ghi một focus segment và event FOCUS_SEGMENT_RECORDED (có xếp hàng LAN để báo cáo desktop
     * có đủ thời gian tập trung/ân hạn/bị phạt của thiết bị).
     * Trả về true nếu đã ghi một segment (có event mới trong outbox).
     */
    fun insertSegment(
        sessionId: String,
        deviceId: String,
        platform: String,
        phase: String,
        startedAtUtcMs: Long,
        endedAtUtcMs: Long,
        eventMonoMs: Long,
    ): Boolean {
        if (endedAtUtcMs <= startedAtUtcMs) return false
        val d = db
        d.beginTransaction()
        try {
            val payload = JSONObject()
                .put("platform", platform)
                .put("phase", phase)
                .put("started_at_utc_ms", startedAtUtcMs)
                .put("ended_at_utc_ms", endedAtUtcMs)
            val eventId = appendEvent(
                d, sessionId, deviceId, "FOCUS_SEGMENT_RECORDED",
                endedAtUtcMs, eventMonoMs, payload, enqueueLan = true,
            )
            d.execSQL(
                """INSERT INTO focus_segments(segment_id, session_id, device_id, platform, phase,
                       started_at_utc_ms, ended_at_utc_ms, event_id)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
                arrayOf(
                    Ids.uuidV7(), sessionId, deviceId, platform, phase,
                    startedAtUtcMs, endedAtUtcMs, eventId,
                ),
            )
            d.setTransactionSuccessful()
            return true
        } finally {
            d.endTransaction()
        }
    }

    private fun appendEvent(
        d: SQLiteDatabase,
        sessionId: String,
        deviceId: String,
        kind: String,
        occurredAtUtcMs: Long,
        deviceMonotonicMs: Long,
        payload: JSONObject,
        enqueueLan: Boolean,
    ): String {
        val seq = d.rawQuery(
            "SELECT COALESCE(MAX(seq), 0) + 1 FROM session_events WHERE session_id = ? AND device_id = ?",
            arrayOf(sessionId, deviceId),
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else 1L }
        val eventId = Ids.uuidV7()
        d.execSQL(
            """INSERT INTO session_events(event_id, session_id, device_id, seq, kind,
                   occurred_at_utc_ms, device_monotonic_ms, payload_json)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
            arrayOf(
                eventId, sessionId, deviceId, seq, kind, occurredAtUtcMs, deviceMonotonicMs,
                payload.toString(),
            ),
        )
        if (enqueueLan) {
            d.execSQL(
                "INSERT OR IGNORE INTO sync_outbox(event_id, target, next_attempt_at_utc_ms) VALUES (?, 'lan', ?)",
                arrayOf(eventId, occurredAtUtcMs),
            )
        }
        return eventId
    }

    /**
     * Ghi nhận tiến trình bị kill/khởi động lại giữa phiên (không tự phạt theo mặc định).
     * Chỉ append event; projection giữ nguyên trạng thái phiên đang chạy.
     */
    fun recordInterrupted(
        sessionId: String,
        deviceId: String,
        atUtcMs: Long,
        monoMs: Long,
        payload: JSONObject,
    ) {
        val d = db
        d.beginTransaction()
        try {
            appendEvent(d, sessionId, deviceId, "SESSION_INTERRUPTED", atUtcMs, monoMs, payload, enqueueLan = false)
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    // ---------------------------------------------------------------- outbox

    fun dueOutbox(nowUtcMs: Long, limit: Int = 50): List<OutboxEvent> =
        db.rawQuery(
            """SELECT e.event_id, e.session_id, e.device_id, e.seq, e.kind, e.occurred_at_utc_ms,
                      e.device_monotonic_ms, e.payload_json
               FROM sync_outbox o JOIN session_events e ON e.event_id = o.event_id
               WHERE o.target = 'lan' AND o.delivered_at_utc_ms IS NULL AND o.next_attempt_at_utc_ms <= ?
               ORDER BY e.occurred_at_utc_ms ASC, e.seq ASC LIMIT ?""",
            arrayOf(nowUtcMs.toString(), limit.toString()),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        OutboxEvent(
                            eventId = c.getString(0),
                            sessionId = c.getString(1),
                            deviceId = c.getString(2),
                            seq = c.getLong(3),
                            kind = c.getString(4),
                            occurredAtUtcMs = c.getLong(5),
                            deviceMonotonicMs = c.getLong(6),
                            payloadJson = c.getString(7),
                        ),
                    )
                }
            }
        }

    fun markOutboxDelivered(eventIds: List<String>, nowUtcMs: Long) {
        if (eventIds.isEmpty()) return
        val d = db
        d.beginTransaction()
        try {
            for (id in eventIds) {
                d.execSQL(
                    "UPDATE sync_outbox SET delivered_at_utc_ms = ?, last_error = NULL WHERE event_id = ? AND target = 'lan'",
                    arrayOf(nowUtcMs, id),
                )
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun markOutboxFailed(eventIds: List<String>, nextAttemptAtUtcMs: Long, error: String) {
        if (eventIds.isEmpty()) return
        val d = db
        d.beginTransaction()
        try {
            for (id in eventIds) {
                d.execSQL(
                    """UPDATE sync_outbox SET attempts = attempts + 1, next_attempt_at_utc_ms = ?, last_error = ?
                       WHERE event_id = ? AND target = 'lan' AND delivered_at_utc_ms IS NULL""",
                    arrayOf(nextAttemptAtUtcMs, error.take(240), id),
                )
            }
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    fun pendingOutboxCount(): Long =
        db.rawQuery(
            "SELECT COUNT(*) FROM sync_outbox WHERE target = 'lan' AND delivered_at_utc_ms IS NULL",
            null,
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }

    // ---------------------------------------------------------------- report inputs

    fun reportInput(startUtcMs: Long, endUtcMs: Long): ReportInput {
        // Chỉ lấy segment của phiên đã kết thúc trong cửa sổ (khớp desktop report_store.rs và docs/06);
        // segment được kẹp theo cửa sổ khi tổng hợp trong buildSlice().
        val segments = db.rawQuery(
            """SELECT f.platform, f.phase, f.started_at_utc_ms, f.ended_at_utc_ms
               FROM focus_segments f
               JOIN sessions s ON s.id = f.session_id
               WHERE s.ended_at_utc_ms >= ? AND s.ended_at_utc_ms < ?
                 AND s.state IN ('COMPLETED','ABANDONED')""",
            arrayOf(startUtcMs.toString(), endUtcMs.toString()),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(SegmentRow(c.getString(0), c.getString(1), c.getLong(2), c.getLong(3)))
                }
            }
        }
        val ledger = db.rawQuery(
            "SELECT platform, points FROM penalty_ledger WHERE occurred_at_utc_ms >= ? AND occurred_at_utc_ms < ?",
            arrayOf(startUtcMs.toString(), endUtcMs.toString()),
        ).use { c ->
            buildList { while (c.moveToNext()) add(LedgerRow(c.getString(0), c.getLong(1))) }
        }
        val violations = db.rawQuery(
            """SELECT platform, app_id, app_label, distraction_ms, points
               FROM violations
               WHERE kind = 'DISTRACTION'
                 AND penalized_at_utc_ms >= ? AND penalized_at_utc_ms < ?""",
            arrayOf(startUtcMs.toString(), endUtcMs.toString()),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        ViolationRow(
                            platform = c.getString(0),
                            appId = c.getString(1) ?: "",
                            appLabel = if (c.isNull(2)) null else c.getString(2),
                            distractionMs = c.getLong(3),
                            points = c.getLong(4),
                        ),
                    )
                }
            }
        }
        val outcomes = db.rawQuery(
            """SELECT platform, state FROM sessions
               WHERE state IN ('COMPLETED','ABANDONED')
                 AND ended_at_utc_ms >= ? AND ended_at_utc_ms < ?""",
            arrayOf(startUtcMs.toString(), endUtcMs.toString()),
        ).use { c ->
            buildList { while (c.moveToNext()) add(OutcomeRow(c.getString(0), c.getString(1))) }
        }
        return ReportInput(segments = segments, ledger = ledger, violations = violations, outcomes = outcomes)
    }
}
