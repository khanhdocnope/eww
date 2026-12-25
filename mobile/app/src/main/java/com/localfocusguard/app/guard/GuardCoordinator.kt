package com.localfocusguard.app.guard

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import com.localfocusguard.app.data.AbandonInput
import com.localfocusguard.app.data.DbHelper
import com.localfocusguard.app.data.FocusRepository
import com.localfocusguard.app.data.NewSession
import com.localfocusguard.app.data.SessionRow
import com.localfocusguard.app.data.ViolationInput
import com.localfocusguard.app.domain.Effect
import com.localfocusguard.app.domain.Engine
import com.localfocusguard.app.domain.Ids
import com.localfocusguard.app.domain.Offender
import com.localfocusguard.app.domain.Phase
import com.localfocusguard.app.domain.Policy
import com.localfocusguard.app.domain.Report
import com.localfocusguard.app.domain.buildReport
import com.localfocusguard.app.platform.FocusAccessibilityService
import com.localfocusguard.app.platform.ForegroundProbe
import com.localfocusguard.app.platform.GuardOverlay
import com.localfocusguard.app.platform.IgnoreList
import com.localfocusguard.app.platform.Permissions
import com.localfocusguard.app.sync.LanSync
import com.localfocusguard.app.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive as coroutineIsActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

data class StartRequest(
    val task: String,
    val durationMinutes: Int,
    val gracePeriodSeconds: Int = 30,
    val penaltyPoints: Int? = null,
    val abandonPenaltyPoints: Int? = null,
    val allowedTargets: List<String> = emptyList(),
)

/**
 * Bộ điều phối duy nhất trong tiến trình: sở hữu Engine + ticker + ghi DB.
 * `FocusGuardService` chỉ giữ tiến trình sống bằng foreground notification và phản ánh GuardState.
 * Mọi thao tác đổi trạng thái đi qua `mutex` để không có hai ticker/ghi DB song song.
 */
object GuardCoordinator {
    const val PLATFORM = "android"
    private const val TICK_MS = 250L
    private const val ANCHOR_SAVE_INTERVAL_MS = 5_000L
    private const val SAME_BOOT_TOLERANCE_MS = 30_000L
    private const val HOME_FALLBACK_INTERVAL_MS = 2_500L
    private const val OVERLAY_RETRY_INTERVAL_MS = 1_000L

    private const val PREFS = "focus_guard_prefs"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_ACTIVE_ANCHOR = "active_anchor"

    private data class OpenSegment(val phase: String, val startedAtUtcMs: Long)

    private lateinit var appContext: Context
    private lateinit var repo: FocusRepository
    private var deviceId: String = ""

    private val initialized = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var tickerJob: Job? = null

    // Runtime chỉ được đọc/ghi khi giữ mutex (trừ các hàm thuần đọc hằng).
    private var engine: Engine? = null
    private var sessionId: String? = null
    private var task: String? = null
    private var startedAtUtcMs: Long = 0L
    private var deadlineAtUtcMs: Long = 0L
    private var revision: Long = 0L
    private var guardOn: Boolean = false
    private var phaseStartedWallMs: Long = 0L
    private var openSegment: OpenSegment? = null
    private var lastViolationPoints: Int? = null
    private var lastViolationApp: String? = null
    private var serviceActive: Boolean = false
    private var lastAnchorSaveMono: Long = 0L
    private var lastHomeFallbackMono: Long = 0L
    private var lastOverlayAttemptMono: Long = 0L
    private var ignoreCache: Set<String>? = null

    // ------------------------------------------------------------------ khởi tạo / recovery

    @Synchronized
    fun ensureInitialized(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        appContext = context.applicationContext
        repo = FocusRepository(DbHelper(appContext))
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        deviceId = if (existing.isNullOrEmpty()) {
            val id = "android-${Ids.uuidV7()}"
            prefs.edit().putString(KEY_DEVICE_ID, id).apply()
            id
        } else {
            existing
        }
        try {
            val nowWall = System.currentTimeMillis()
            val model = android.os.Build.MODEL?.trim().orEmpty().ifEmpty { "Android" }
            repo.ensureDevice(deviceId, model, PLATFORM, nowWall)
            recoverLocked(SystemClock.elapsedRealtime(), nowWall)
            publishLocked(SystemClock.elapsedRealtime(), System.currentTimeMillis())
        } catch (_: Exception) {
            // Không để lỗi DB/khởi tạo làm crash app; UI sẽ hiển thị trạng thái nghỉ.
        }
        LanSync.init(appContext, repo, deviceId)
    }

    private fun readAnchor(): JSONObject? {
        val raw = try {
            repo.getConfig(KEY_ACTIVE_ANCHOR)
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            val obj = JSONObject(raw)
            if (obj.optString("session_id").isEmpty()) null else obj
        } catch (_: Exception) {
            null
        }
    }

    private fun saveAnchorLocked(nowMono: Long, nowWall: Long) {
        val eng = engine ?: return
        val sid = sessionId ?: return
        if (!eng.isActive) return
        val obj = JSONObject()
            .put("session_id", sid)
            .put("mono_ms", nowMono)
            .put("remaining_ms", eng.remainingMs(nowMono))
            .put("boot_utc_offset_ms", nowWall - nowMono)
            .put("saved_at_utc_ms", nowWall)
        try {
            repo.setConfig(KEY_ACTIVE_ANCHOR, obj.toString(), nowWall)
            lastAnchorSaveMono = nowMono
        } catch (_: Exception) {
            // Thử lại ở tick sau.
        }
    }

    private fun clearAnchorLocked() {
        try {
            repo.setConfig(KEY_ACTIVE_ANCHOR, "null", System.currentTimeMillis())
        } catch (_: Exception) {
            // Bỏ qua.
        }
    }

    /**
     * Khôi phục phiên đang chạy sau khi tiến trình bị kill:
     * - cùng lần boot (boot offset khớp): trừ đúng thời gian monotonic đã trôi qua kể từ anchor;
     * - khác lần boot/không có anchor: dùng wall deadline (chỉ còn cách ước lượng theo UTC);
     * - quá deadline: chốt COMPLETED; ngược lại ghi SESSION_INTERRUPTED (không tự phạt).
     */
    private fun recoverLocked(nowMono: Long, nowWall: Long) {
        val row: SessionRow = (try {
            repo.activeSession()
        } catch (_: Exception) {
            null
        }) ?: return
        val policy = row.policy()
        val anchor = readAnchor()
        val bootOffset = nowWall - nowMono
        val sameBoot = anchor != null &&
            anchor.optString("session_id") == row.id &&
            abs(anchor.optLong("boot_utc_offset_ms", Long.MIN_VALUE) - bootOffset) <= SAME_BOOT_TOLERANCE_MS
        val remaining = if (sameBoot && anchor != null) {
            val savedMono = anchor.optLong("mono_ms", nowMono)
            val savedRemaining = anchor.optLong("remaining_ms", 0L)
            (savedRemaining - (nowMono - savedMono).coerceAtLeast(0L)).coerceAtLeast(0L)
        } else {
            (row.deadlineAtUtcMs - nowWall).coerceAtLeast(0L)
        }
        val phase = row.phase().takeIf { it.isActive } ?: Phase.RUNNING

        try {
            repo.recordInterrupted(
                row.id,
                deviceId,
                nowWall,
                nowMono,
                JSONObject()
                    .put("recovered_phase", phase.name)
                    .put("remaining_ms_at_recovery", remaining)
                    .put("kind", if (sameBoot) "PROCESS_RESTART" else "REBOOT_OR_ANCHOR_MISSING"),
            )
        } catch (_: Exception) {
            // Không chặn recovery vì lỗi ghi log sự kiện.
        }

        if (remaining <= 0L) {
            try {
                repo.completeSession(row.id, deviceId, nowWall, nowMono, row.revision + 1)
            } catch (_: Exception) {
                // Bỏ qua.
            }
            clearAnchorLocked()
            GuardState.postNotice(
                "completed",
                "Phiên đã kết thúc",
                "Phiên \"${row.task}\" đã quá giờ trong lúc ứng dụng không chạy và được chốt COMPLETED.",
            )
            return
        }

        engine = Engine.resumePhase(policy, phase, remaining, nowMono)
        sessionId = row.id
        task = row.task
        startedAtUtcMs = row.startedAtUtcMs
        deadlineAtUtcMs = nowWall + remaining
        revision = row.revision
        guardOn = phase == Phase.PENALIZED
        phaseStartedWallMs = nowWall
        openSegment = OpenSegment(phase.name, nowWall)
        lastViolationPoints = null
        lastViolationApp = null
        saveAnchorLocked(nowMono, nowWall)
        startTickerLocked()
        if (guardOn) showGuardLocked(nowMono)
        requestServiceStart()
        GuardState.postNotice(
            "recovered",
            "Đã khôi phục phiên",
            "Tiếp tục \"${row.task}\" với ${(remaining + 999) / 1000} giây còn lại.",
        )
    }

    // ------------------------------------------------------------------ API cho UI

    suspend fun startSession(req: StartRequest): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (engine?.isActive == true) {
                return@withLock Result.failure(IllegalStateException("Đang có phiên tập trung hoạt động"))
            }
            val cleanTask = req.task.trim()
            if (cleanTask.isEmpty()) {
                return@withLock Result.failure(IllegalArgumentException("task không được rỗng"))
            }
            val policyResult = Policy.fromRequest(
                durationMinutes = req.durationMinutes,
                gracePeriodSeconds = req.gracePeriodSeconds,
                penaltyPoints = req.penaltyPoints,
                abandonPenaltyPoints = req.abandonPenaltyPoints,
                allowedTargets = req.allowedTargets,
            )
            val policy = policyResult.getOrElse { return@withLock Result.failure(it) }
            val nowMono = SystemClock.elapsedRealtime()
            val nowWall = System.currentTimeMillis()
            val id = Ids.uuidV7()
            try {
                repo.startSession(
                    NewSession(
                        id = id,
                        task = cleanTask,
                        platform = PLATFORM,
                        policy = policy,
                        authorityDeviceId = deviceId,
                        startedAtUtcMs = nowWall,
                        startedMonoMs = nowMono,
                        deadlineAtUtcMs = nowWall + policy.durationMs,
                        createdAtUtcMs = nowWall,
                    ),
                )
            } catch (e: Exception) {
                return@withLock Result.failure(e)
            }
            engine = Engine.start(policy, nowMono)
            sessionId = id
            task = cleanTask
            startedAtUtcMs = nowWall
            deadlineAtUtcMs = nowWall + policy.durationMs
            revision = 0L
            guardOn = false
            phaseStartedWallMs = nowWall
            openSegment = OpenSegment(Phase.RUNNING.name, nowWall)
            lastViolationPoints = null
            lastViolationApp = null
            lastHomeFallbackMono = 0L
            lastOverlayAttemptMono = 0L
            saveAnchorLocked(nowMono, nowWall)
            startTickerLocked()
            publishLocked(nowMono, nowWall)
            requestServiceStart()
            LanSync.kick()
            val perms = Permissions.snapshot(appContext)
            if (!perms.canMonitor) {
                GuardState.postNotice(
                    "info",
                    "Giám sát hạn chế",
                    "Chưa có Accessibility hoặc Usage Access: phiên chỉ đếm giờ, chưa phát hiện xao nhãng.",
                )
            }
            Result.success(Unit)
        }
    }

    suspend fun abandonSession(confirmed: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!confirmed) return@withLock Result.success(Unit)
            val eng = engine
            if (eng == null || !eng.isActive) {
                return@withLock Result.failure(IllegalStateException("Không có phiên đang chạy"))
            }
            val sid = sessionId ?: return@withLock Result.failure(IllegalStateException("Không có phiên đang chạy"))
            val nowMono = SystemClock.elapsedRealtime()
            val nowWall = System.currentTimeMillis()
            val oldPhase = eng.phase
            val policy = eng.policy
            val remaining = eng.remainingMs(nowMono)
            val effects = eng.abandon(nowMono, confirmed = true)
            val points = effects.filterIsInstance<Effect.Abandoned>().firstOrNull()?.points
                ?: policy.abandonPenaltyPoints

            closeOpenSegmentLocked(sid, nowWall, nowMono)
            val nextRev = revision + 1
            try {
                repo.abandonSession(
                    AbandonInput(
                        sessionId = sid,
                        deviceId = deviceId,
                        platform = PLATFORM,
                        startedAtUtcMs = startedAtUtcMs,
                        endedAtUtcMs = nowWall,
                        points = points,
                        eventMonoMs = nowMono,
                        newRevision = nextRev,
                    ),
                )
            } catch (e: Exception) {
                // DB lỗi: khôi phục engine về phase trước đó thay vì để runtime lệch DB.
                engine = Engine.resumePhase(policy, oldPhase, remaining, nowMono)
                openSegment = OpenSegment(oldPhase.name, nowWall)
                publishLocked(nowMono, nowWall)
                return@withLock Result.failure(e)
            }
            openSegment = null
            revision = nextRev
            guardOn = false
            phaseStartedWallMs = nowWall
            lastViolationPoints = null
            lastViolationApp = null
            stopTickerLocked()
            clearAnchorLocked()
            GuardOverlay.hide()
            publishLocked(nowMono, nowWall)
            GuardNotifier.alert(
                appContext,
                "Đã kết thúc sớm — trừ $points điểm",
                "Phiên \"${task ?: "tập trung"}\" đã bị đánh dấu ABANDONED.",
            )
            GuardState.postNotice(
                "abandoned",
                "Đã kết thúc sớm",
                "Bạn bị trừ $points điểm kỷ luật.",
                points = points,
            )
            requestServiceStop()
            LanSync.kick()
            Result.success(Unit)
        }
    }

    /** Gọi khi UI quay lại foreground để cập nhật quyền/outbox mới nhất. */
    suspend fun refresh() = withContext(Dispatchers.IO) {
        mutex.withLock {
            publishLocked(SystemClock.elapsedRealtime(), System.currentTimeMillis())
        }
    }

    fun onPermissionsChanged() {
        if (!initialized.get()) return
        scope.launch {
            try {
                mutex.withLock {
                    publishLocked(SystemClock.elapsedRealtime(), System.currentTimeMillis())
                }
            } catch (_: Exception) {
                // Bỏ qua.
            }
        }
    }

    fun onServiceActiveChanged(active: Boolean) {
        if (!initialized.get()) return
        scope.launch {
            try {
                mutex.withLock {
                    serviceActive = active
                    publishLocked(SystemClock.elapsedRealtime(), System.currentTimeMillis())
                }
            } catch (_: Exception) {
                // Bỏ qua.
            }
        }
    }

    suspend fun loadReport(days: Int): Report = withContext(Dispatchers.IO) {
        val safeDays = if (days == 30) 30 else 7
        // Biên ngày theo múi giờ local (xử lý DST đúng): end = đầu ngày mai, start = đầu ngày (days-1) trước.
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now(zone)
        val start = today.minusDays((safeDays - 1).toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val input = repo.reportInput(start, end)
        buildReport(safeDays, start, end, input)
    }

    suspend fun recentSessions(limit: Int = 10): List<SessionRow> = withContext(Dispatchers.IO) {
        try {
            repo.recentSessions(limit)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun deviceId(): String = deviceId

    fun pendingOutboxCount(): Long = try {
        repo.pendingOutboxCount()
    } catch (_: Exception) {
        0L
    }

    // ------------------------------------------------------------------ ticker

    private fun startTickerLocked() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            while (coroutineIsActive) {
                delay(TICK_MS)
                try {
                    tickOnce()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    GuardState.postNotice("error", "Lỗi vòng chạy", e.message ?: "Không xác định")
                }
            }
        }
    }

    private fun stopTickerLocked() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private suspend fun tickOnce() {
        mutex.withLock {
            val eng = engine ?: return@withLock
            if (!eng.isActive) return@withLock
            val sid = sessionId ?: return@withLock
            val nowMono = SystemClock.elapsedRealtime()
            val nowWall = System.currentTimeMillis()

            val rawFg = ForegroundProbe.probe(appContext, appContext.packageName, nowWall, guardOn)
            val ignored = ignoreCache ?: IgnoreList.packages(appContext).also { ignoreCache = it }
            val offending: Offender? = if (rawFg == null || rawFg in ignored || eng.policy.isAllowed(rawFg)) {
                null
            } else {
                Offender(appId = rawFg, appLabel = appLabel(rawFg), windowTitle = null)
            }

            val oldPhase = eng.phase
            val effects = eng.tick(nowMono, offending)
            val newPhase = eng.phase
            var enqueuedLan = false

            if (oldPhase != newPhase) {
                if (closeOpenSegmentLocked(sid, nowWall, nowMono)) enqueuedLan = true
                openSegment = if (newPhase.isActive) OpenSegment(newPhase.name, nowWall) else null
                phaseStartedWallMs = nowWall
                if (newPhase == Phase.GRACE || newPhase == Phase.RUNNING) {
                    val nextRev = revision + 1
                    try {
                        repo.updatePhase(
                            sessionId = sid,
                            deviceId = deviceId,
                            newPhase = newPhase.name,
                            newRevision = nextRev,
                            wallMs = nowWall,
                            monoMs = nowMono,
                            payload = JSONObject()
                                .put("from", oldPhase.name)
                                .put("to", newPhase.name)
                                .put("at_utc_ms", nowWall),
                        )
                        revision = nextRev
                        enqueuedLan = true
                    } catch (e: Exception) {
                        postDbErrorLocked("Không ghi được chuyển pha", e)
                    }
                }
            }

            for (effect in effects) {
                when (effect) {
                    is Effect.Warn -> {
                        val secs = (effect.graceLeftMs + 999) / 1000
                        val title = "Sắp hết ân hạn — còn ${secs}s"
                        val message = "Quay lại ứng dụng được phép để không bị trừ điểm."
                        GuardNotifier.alert(appContext, title, message)
                        GuardState.postNotice("warn", title, message, appId = effect.offending.appId)
                    }

                    is Effect.Violation -> {
                        val nextRev = revision + 1
                        val episodeStarted = (nowWall - effect.distractionMs).coerceAtLeast(startedAtUtcMs)
                        try {
                            repo.recordViolation(
                                ViolationInput(
                                    sessionId = sid,
                                    deviceId = deviceId,
                                    platform = PLATFORM,
                                    appId = effect.offending.appId,
                                    appLabel = effect.offending.appLabel,
                                    windowTitle = effect.offending.windowTitle,
                                    episodeStartedAtUtcMs = episodeStarted,
                                    penalizedAtUtcMs = nowWall,
                                    distractionMs = effect.distractionMs,
                                    points = effect.points,
                                    eventMonoMs = nowMono,
                                    newRevision = nextRev,
                                ),
                            )
                            revision = nextRev
                            enqueuedLan = true
                        } catch (e: Exception) {
                            postDbErrorLocked("Không ghi được vi phạm", e)
                        }
                        lastViolationPoints = effect.points
                        lastViolationApp = effect.offending.appId
                        if (guardOn) showGuardLocked(nowMono)
                        val title = "Đã trừ ${effect.points} điểm"
                        val message = "Xao nhãng: ${effect.offending.appLabel ?: effect.offending.appId}. Quay lại phiên học!"
                        GuardNotifier.alert(appContext, title, message)
                        GuardState.postNotice(
                            "violation",
                            title,
                            message,
                            points = effect.points,
                            appId = effect.offending.appId,
                        )
                    }

                    is Effect.Guard -> {
                        guardOn = effect.on
                        // GuardOn luôn đi kèm Violation (trong cùng tick) hoặc được khôi phục từ PENALIZED;
                        // overlay được hiện sau khi đã có điểm/ứng dụng vi phạm để tiêu đề chính xác.
                        if (!effect.on) GuardOverlay.hide()
                    }

                    is Effect.Minimize -> minimizeOffenderLocked(nowMono)

                    Effect.Completed -> {
                        completeLocked(sid, nowWall, nowMono)
                        enqueuedLan = true
                    }

                    is Effect.Abandoned -> Unit // chỉ đến từ abandonSession()
                }
            }

            if (oldPhase != newPhase) {
                saveAnchorLocked(nowMono, nowWall)
            } else if (nowMono - lastAnchorSaveMono >= ANCHOR_SAVE_INTERVAL_MS) {
                saveAnchorLocked(nowMono, nowWall)
            }

            if (!eng.isActive) {
                stopTickerLocked()
                clearAnchorLocked()
                GuardOverlay.hide()
                guardOn = false
                publishLocked(nowMono, nowWall)
                requestServiceStop()
            } else {
                publishLocked(nowMono, nowWall)
            }
            if (enqueuedLan) LanSync.kick()
        }
    }

    private fun completeLocked(sid: String, nowWall: Long, nowMono: Long) {
        val nextRev = revision + 1
        try {
            repo.completeSession(sid, deviceId, nowWall, nowMono, nextRev)
            revision = nextRev
        } catch (e: Exception) {
            postDbErrorLocked("Không chốt được phiên", e)
        }
        val title = "Hoàn thành phiên tập trung"
        val message = "Bạn đã hoàn thành \"${task ?: "phiên tập trung"}\"."
        GuardNotifier.alert(appContext, title, message)
        GuardState.postNotice("completed", title, message)
    }

    private fun postDbErrorLocked(title: String, e: Exception) {
        GuardState.postNotice("error", title, e.message ?: "Lỗi cơ sở dữ liệu")
    }

    /** Trả về true nếu một segment đã được ghi (và event của nó đã vào outbox LAN). */
    private fun closeOpenSegmentLocked(sid: String, nowWall: Long, nowMono: Long): Boolean {
        val open = openSegment ?: return false
        openSegment = null
        return try {
            repo.insertSegment(
                sessionId = sid,
                deviceId = deviceId,
                platform = PLATFORM,
                phase = open.phase,
                startedAtUtcMs = open.startedAtUtcMs,
                endedAtUtcMs = nowWall,
                eventMonoMs = nowMono,
            )
        } catch (e: Exception) {
            postDbErrorLocked("Không ghi được segment", e)
            false
        }
    }

    // ------------------------------------------------------------------ guard/overlay/home

    private fun showGuardLocked(nowMono: Long) {
        lastOverlayAttemptMono = nowMono
        val points = lastViolationPoints
        val title = if (points != null) "Đã trừ $points điểm" else "Quay lại phiên tập trung"
        val cleanSec = ((engine?.policy?.cleanReturnMs ?: 5_000L) / 1000L).coerceAtLeast(1L)
        val message = buildString {
            append(task ?: "Phiên tập trung")
            lastViolationApp?.let { app ->
                append(" • Xao nhãng: ")
                append(appLabel(app))
            }
            append("\nQuay lại ứng dụng được phép và giữ tập trung ${cleanSec}s để tắt cảnh báo.")
        }
        GuardOverlay.show(appContext, title, message) { openGuardApp() }
    }

    private fun minimizeOffenderLocked(nowMono: Long) {
        // Android không cho ứng dụng thường tự minimize app khác.
        // Có quyền overlay → giữ overlay Guard hiện trên màn hình.
        // Không có quyền overlay → fallback Accessibility GLOBAL_ACTION_HOME (có throttle),
        // nếu Accessibility cũng tắt thì chỉ còn notification + âm thanh cảnh báo.
        val canOverlay = try {
            Settings.canDrawOverlays(appContext)
        } catch (_: Exception) {
            false
        }
        if (!canOverlay) {
            if (nowMono - lastHomeFallbackMono >= HOME_FALLBACK_INTERVAL_MS) {
                lastHomeFallbackMono = nowMono
                FocusAccessibilityService.goHome()
            }
            return
        }
        if (!GuardOverlay.isShowing && nowMono - lastOverlayAttemptMono >= OVERLAY_RETRY_INTERVAL_MS) {
            showGuardLocked(nowMono)
        }
    }

    private fun openGuardApp() {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        try {
            appContext.startActivity(intent)
        } catch (_: Exception) {
            // Background activity start có thể bị chặn; thử đưa về Home nếu Accessibility bật.
            FocusAccessibilityService.goHome()
        }
    }

    // ------------------------------------------------------------------ publish

    private fun appLabel(pkg: String): String = try {
        val pm = appContext.packageManager
        val info = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(info).toString().take(80).ifEmpty { pkg }
    } catch (_: Exception) {
        pkg
    }

    private fun monitoringMode(perms: com.localfocusguard.app.platform.PermissionState): MonitoringMode = when {
        perms.accessibility -> MonitoringMode.ACCESSIBILITY
        perms.usageAccess -> MonitoringMode.USAGE_STATS
        else -> MonitoringMode.NONE
    }

    private fun publishLocked(nowMono: Long, nowWall: Long) {
        val perms = Permissions.snapshot(appContext)
        val pending = try {
            repo.pendingOutboxCount()
        } catch (_: Exception) {
            0L
        }
        val eng = engine
        if (eng == null) {
            GuardState.update(
                SessionView(
                    monitoring = monitoringMode(perms),
                    pendingOutbox = pending,
                ),
            )
            return
        }
        val policy = eng.policy
        val active = eng.isActive
        val remaining = if (active) eng.remainingMs(nowMono) else 0L
        GuardState.update(
            SessionView(
                active = active,
                phase = eng.phase,
                sessionId = sessionId,
                task = task,
                remainingMs = remaining,
                elapsedMs = (policy.durationMs - remaining).coerceIn(0L, policy.durationMs),
                durationMs = policy.durationMs,
                gracePeriodMs = policy.gracePeriodMs,
                warningAtMs = policy.warningAtMs,
                penaltyPoints = policy.penaltyPoints,
                abandonPenaltyPoints = policy.abandonPenaltyPoints,
                cleanReturnMs = policy.cleanReturnMs,
                allowedTargets = policy.allowedTargets,
                guardOn = guardOn,
                guardActive = serviceActive,
                revision = revision,
                startedAtUtcMs = startedAtUtcMs,
                deadlineAtUtcMs = deadlineAtUtcMs,
                monitoring = monitoringMode(perms),
                pendingOutbox = pending,
            ),
        )
    }

    private fun requestServiceStart() {
        FocusGuardService.start(appContext)
    }

    private fun requestServiceStop() {
        FocusGuardService.stop(appContext)
    }
}
