package com.localfocusguard.app.guard

import com.localfocusguard.app.domain.Phase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class MonitoringMode { ACCESSIBILITY, USAGE_STATS, NONE }

/** Snapshot read-only cho UI và notification; logic đếm giờ nằm trong Engine/Coordinator. */
data class SessionView(
    val active: Boolean = false,
    val phase: Phase = Phase.IDLE,
    val sessionId: String? = null,
    val task: String? = null,
    val remainingMs: Long = 0L,
    val elapsedMs: Long = 0L,
    val durationMs: Long = 0L,
    val gracePeriodMs: Long = 30_000L,
    val warningAtMs: Long = 10_000L,
    val penaltyPoints: Int = 5,
    val abandonPenaltyPoints: Int = 20,
    val cleanReturnMs: Long = 5_000L,
    val allowedTargets: List<String> = emptyList(),
    val guardOn: Boolean = false,
    val guardActive: Boolean = false,
    val revision: Long = 0L,
    val startedAtUtcMs: Long? = null,
    val deadlineAtUtcMs: Long? = null,
    val monitoring: MonitoringMode = MonitoringMode.NONE,
    val pendingOutbox: Long = 0L,
)

data class GuardNotice(
    val id: Long,
    val kind: String,
    val title: String,
    val message: String,
    val points: Int? = null,
    val appId: String? = null,
)

/** State công khai trong tiến trình cho Compose/Service quan sát. */
object GuardState {
    private val _view = MutableStateFlow(SessionView())
    val view: StateFlow<SessionView> = _view.asStateFlow()

    private val _notice = MutableStateFlow<GuardNotice?>(null)
    val notice: StateFlow<GuardNotice?> = _notice.asStateFlow()

    private val _permissionsTick = MutableStateFlow(0)
    val permissionsTick: StateFlow<Int> = _permissionsTick.asStateFlow()

    private val _serviceRequest = MutableStateFlow(0L)
    /** Tăng mỗi khi cần service bật/tắt foreground (UI/MainActivity quan sát nếu cần). */
    val serviceRequest: StateFlow<Long> = _serviceRequest.asStateFlow()

    private var noticeSeq = 0L

    fun update(view: SessionView) {
        _view.value = view
    }

    fun current(): SessionView = _view.value

    fun postNotice(kind: String, title: String, message: String, points: Int? = null, appId: String? = null) {
        noticeSeq += 1
        _notice.value = GuardNotice(noticeSeq, kind, title, message, points, appId)
    }

    fun bumpPermissions() {
        _permissionsTick.value = _permissionsTick.value + 1
    }

    fun requestServiceSync() {
        _serviceRequest.value = _serviceRequest.value + 1
    }
}
