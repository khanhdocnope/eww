package com.localfocusguard.app.sync

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

data class PairInfo(
    val token: String,
    val hubDeviceId: String,
    val hubName: String,
    val serverTimeUtcMs: Long,
)

sealed class PairResult {
    data class Ok(val info: PairInfo) : PairResult()
    data class Error(val message: String) : PairResult()
}

sealed class PushResult {
    data class Ok(
        val accepted: List<String>,
        val duplicates: List<String>,
        val rejected: List<Pair<String, String>>,
    ) : PushResult()
    object Unauthorized : PushResult()
    data class Error(val message: String) : PushResult()
}

/** HTTP client tối giản cho LAN hub của desktop (axum, cổng 47820). Không dùng thêm thư viện mạng. */
object LanClient {
    private const val TIMEOUT_MS = 6_000

    private data class RawResponse(val code: Int, val body: String)

    private fun request(method: String, url: String, token: String?, body: String?): RawResponse {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) {
                OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream == null) {
                ""
            } else {
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }
            }
            return RawResponse(code, text)
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(body: String, fallback: String): String = try {
        val obj = JSONObject(body)
        obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() } ?: fallback
    } catch (_: Exception) {
        fallback
    }

    fun pair(baseUrl: String, code: String, deviceId: String, deviceName: String): PairResult {
        return try {
            val payload = JSONObject()
                .put("code", code.trim())
                .put(
                    "device",
                    JSONObject()
                        .put("id", deviceId)
                        .put("name", deviceName)
                        .put("platform", "android"),
                )
                .toString()
            val res = request("POST", "$baseUrl/v1/pair", null, payload)
            if (res.code != 200) {
                return PairResult.Error(errorMessage(res.body, "Ghép đôi thất bại (HTTP ${res.code})"))
            }
            val obj = JSONObject(res.body)
            val token = obj.optString("device_token")
            if (token.isBlank()) {
                return PairResult.Error("Hub không trả device_token")
            }
            PairResult.Ok(
                PairInfo(
                    token = token,
                    hubDeviceId = obj.optString("hub_device_id"),
                    hubName = obj.optString("hub_name"),
                    serverTimeUtcMs = obj.optLong("server_time_utc_ms", 0L),
                ),
            )
        } catch (e: Exception) {
            PairResult.Error("Không kết nối được hub: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun buildBatchJson(batchId: String, senderDeviceId: String, sentAtUtcMs: Long, events: List<JSONObject>): String {
        val arr = JSONArray()
        events.forEach { arr.put(it) }
        return JSONObject()
            .put("schema_version", 1)
            .put("batch_id", batchId)
            .put("sender_device_id", senderDeviceId)
            .put("sent_at_utc_ms", sentAtUtcMs)
            .put("events", arr)
            .toString()
    }

    fun push(baseUrl: String, token: String, batchJson: String): PushResult {
        return try {
            val res = request("POST", "$baseUrl/v1/sync/push", token, batchJson)
            when (res.code) {
                401, 403 -> PushResult.Unauthorized
                200 -> {
                    val obj = JSONObject(res.body)
                    val accepted = obj.optJSONArray("accepted").toStringList()
                    val duplicates = obj.optJSONArray("duplicates").toStringList()
                    val rejected = mutableListOf<Pair<String, String>>()
                    obj.optJSONArray("rejected")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val item = arr.optJSONObject(i) ?: continue
                            val id = item.optString("event_id")
                            if (id.isNotEmpty()) {
                                rejected += id to item.optString("code", "REJECTED")
                            }
                        }
                    }
                    PushResult.Ok(accepted, duplicates, rejected)
                }
                else -> PushResult.Error(errorMessage(res.body, "Hub trả HTTP ${res.code}"))
            }
        } catch (e: Exception) {
            PushResult.Error("Không kết nối được hub: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val out = ArrayList<String>(length())
        for (i in 0 until length()) {
            val s = optString(i, "")
            if (s.isNotEmpty()) out += s
        }
        return out
    }
}
