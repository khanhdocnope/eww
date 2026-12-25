package com.localfocusguard.app.sync

import android.content.Context
import com.localfocusguard.app.data.FocusRepository
import com.localfocusguard.app.domain.Ids
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Đẩy outbox LAN lên desktop hub. Một worker duy nhất; lỗi mạng → exponential backoff + jitter
 * (2s → 60s). Server dedupe theo event_id; bút toán điểm còn được bảo vệ bởi UNIQUE(source_key).
 */
object LanSync {
    private sealed class SyncOutcome {
        object NotPaired : SyncOutcome()
        data class Done(val hasMore: Boolean) : SyncOutcome()
        data class Retry(val reason: String) : SyncOutcome()
    }

    private lateinit var appContext: Context
    private lateinit var repo: FocusRepository
    private var deviceId: String = ""
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val workerLock = Any()
    private var worker: Job? = null
    private val again = AtomicBoolean(false)

    fun init(context: Context, repository: FocusRepository, deviceId: String) {
        appContext = context.applicationContext
        repo = repository
        this.deviceId = deviceId
    }

    fun isPaired(): Boolean = ::appContext.isInitialized && LanPrefs.config(appContext) != null

    fun kick() {
        if (!::appContext.isInitialized) return
        if (LanPrefs.config(appContext) == null) return
        synchronized(workerLock) {
            if (worker?.isActive == true) {
                again.set(true)
                return
            }
            again.set(false)
            worker = scope.launch { runLoop() }
        }
    }

    private suspend fun runLoop() {
        var backoffMs = 2_000L
        try {
            while (currentCoroutineContext().isActive) {
                val outcome = try {
                    syncOnce()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    SyncOutcome.Retry(e.message ?: e.javaClass.simpleName)
                }
                when (outcome) {
                    SyncOutcome.NotPaired -> return
                    is SyncOutcome.Done -> {
                        backoffMs = 2_000L
                        if (outcome.hasMore || again.getAndSet(false)) continue
                        return
                    }
                    is SyncOutcome.Retry -> {
                        if (again.getAndSet(false)) {
                            backoffMs = 2_000L
                            continue
                        }
                        delay(backoffMs + Random.nextLong(0L, 750L))
                        backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
                    }
                }
            }
        } finally {
            val restart = synchronized(workerLock) {
                worker = null
                again.getAndSet(false)
            }
            if (restart) kick()
        }
    }

    private suspend fun syncOnce(): SyncOutcome = syncMutex.withLock {
        val config = LanPrefs.config(appContext) ?: return@withLock SyncOutcome.NotPaired
        val now = System.currentTimeMillis()
        val events = try {
            repo.dueOutbox(now, 50)
        } catch (_: Exception) {
            return@withLock SyncOutcome.Retry("db_read_failed")
        }
        if (events.isEmpty()) return@withLock SyncOutcome.Done(hasMore = false)

        val jsonEvents = events.map { e ->
            JSONObject()
                .put("event_id", e.eventId)
                .put("session_id", e.sessionId)
                .put("device_id", e.deviceId)
                .put("seq", e.seq)
                .put("kind", e.kind)
                .put("occurred_at_utc_ms", e.occurredAtUtcMs)
                .put("device_monotonic_ms", e.deviceMonotonicMs)
                .put("payload", JSONObject(e.payloadJson))
        }
        val batch = LanClient.buildBatchJson(Ids.uuidV7(), deviceId, now, jsonEvents)
        when (val res = LanClient.push(config.baseUrl, config.token, batch)) {
            is PushResult.Ok -> {
                val delivered = res.accepted + res.duplicates
                try {
                    if (delivered.isNotEmpty()) repo.markOutboxDelivered(delivered, now)
                    if (res.rejected.isNotEmpty()) {
                        val ids = res.rejected.map { it.first }
                        val summary = res.rejected.joinToString(",") { it.second }.take(200)
                        repo.markOutboxFailed(ids, now + 30_000L, "rejected:$summary")
                    }
                } catch (_: Exception) {
                    return@withLock SyncOutcome.Retry("db_write_failed")
                }
                SyncOutcome.Done(hasMore = events.size >= 50 && res.rejected.isEmpty())
            }

            PushResult.Unauthorized -> SyncOutcome.Retry("unauthorized")

            is PushResult.Error -> {
                try {
                    repo.markOutboxFailed(events.map { it.eventId }, now + 5_000L, res.message)
                } catch (_: Exception) {
                    // Bỏ qua lỗi ghi outbox; worker vẫn backoff.
                }
                SyncOutcome.Retry(res.message)
            }
        }
    }

    /** Ghép đôi với desktop hub; mã 6 số dùng một lần và hết hạn sau 120 giây phía hub. */
    suspend fun pair(rawBaseUrl: String?, code: String): Result<PairInfo> = withContext(Dispatchers.IO) {
        if (!::appContext.isInitialized) {
            return@withContext Result.failure(IllegalStateException("Chưa khởi tạo dịch vụ"))
        }
        val base = rawBaseUrl?.takeIf { it.isNotBlank() }?.let { LanPrefs.normalizeBaseUrl(it) }
            ?: return@withContext Result.failure(IllegalArgumentException("Địa chỉ hub không hợp lệ"))
        val cleanCode = code.trim()
        if (cleanCode.length != 6 || cleanCode.any { !it.isDigit() }) {
            return@withContext Result.failure(IllegalArgumentException("Mã ghép đôi gồm đúng 6 chữ số"))
        }
        val name = android.os.Build.MODEL?.trim().orEmpty().ifEmpty { "Android" }
        when (val res = LanClient.pair(base, cleanCode, deviceId, name)) {
            is PairResult.Error -> Result.failure(IllegalStateException(res.message))
            is PairResult.Ok -> {
                LanPrefs.save(
                    appContext,
                    LanConfig(
                        baseUrl = base,
                        token = res.info.token,
                        hubDeviceId = res.info.hubDeviceId,
                        hubName = res.info.hubName,
                    ),
                )
                kick()
                Result.success(res.info)
            }
        }
    }

    fun unpair() {
        if (!::appContext.isInitialized) return
        LanPrefs.clear(appContext)
        again.set(false)
    }

    fun state(): LanConfig? = if (::appContext.isInitialized) LanPrefs.config(appContext) else null

    fun deviceId(): String = deviceId
}
