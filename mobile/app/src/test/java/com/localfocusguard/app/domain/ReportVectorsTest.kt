package com.localfocusguard.app.domain

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Đọc chung `shared-schema/test-vectors/report_cases.json` (test resources). */
class ReportVectorsTest {

    private fun readResource(path: String): String {
        val loader = javaClass.classLoader ?: error("no classloader")
        val stream = loader.getResourceAsStream(path) ?: error("missing test resource: $path")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun parseInput(input: JSONObject): ReportInput {
        val segments = mutableListOf<SegmentRow>()
        input.optJSONArray("segments")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                segments += SegmentRow(
                    platform = o.getString("platform"),
                    phase = o.getString("phase"),
                    startedAtUtcMs = o.getLong("started_at_utc_ms"),
                    endedAtUtcMs = o.getLong("ended_at_utc_ms"),
                )
            }
        }
        val ledger = mutableListOf<LedgerRow>()
        input.optJSONArray("ledger")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                ledger += LedgerRow(platform = o.getString("platform"), points = o.getLong("points"))
            }
        }
        val violations = mutableListOf<ViolationRow>()
        input.optJSONArray("violations")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                violations += ViolationRow(
                    platform = o.getString("platform"),
                    appId = o.getString("app_id"),
                    appLabel = if (o.isNull("app_label")) null else o.getString("app_label"),
                    distractionMs = o.getLong("distraction_ms"),
                    points = o.getLong("points"),
                )
            }
        }
        val outcomes = mutableListOf<OutcomeRow>()
        input.optJSONArray("outcomes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                outcomes += OutcomeRow(platform = o.getString("platform"), state = o.getString("state"))
            }
        }
        return ReportInput(segments, ledger, violations, outcomes)
    }

    private fun assertRate(actual: Double?, expected: JSONObject, key: String, label: String) {
        if (expected.isNull(key)) {
            assertNull("$label.$key must be null", actual)
            return
        }
        val e = expected.getDouble(key)
        val a = actual ?: error("$label.$key: expected $e but was null")
        assertEquals("$label.$key", e, a, 1e-9)
    }

    private fun assertSlice(actual: ReportSlice, expected: JSONObject, label: String) {
        assertEquals("$label.focus_ms", expected.getLong("focus_ms"), actual.focusMs)
        assertEquals("$label.grace_ms", expected.getLong("grace_ms"), actual.graceMs)
        assertEquals("$label.penalized_ms", expected.getLong("penalized_ms"), actual.penalizedMs)
        assertRate(actual.focusRate, expected, "focus_rate", label)
        assertRate(actual.completionRate, expected, "completion_rate", label)
        assertEquals("$label.penalty_points", expected.getLong("penalty_points"), actual.penaltyPoints)
        assertEquals("$label.completed", expected.getLong("completed"), actual.completed)
        assertEquals("$label.abandoned", expected.getLong("abandoned"), actual.abandoned)

        val expOffenders: JSONArray = expected.getJSONArray("top_offenders")
        assertEquals("$label.top_offenders.size", expOffenders.length(), actual.topOffenders.size)
        for (i in 0 until expOffenders.length()) {
            val e = expOffenders.getJSONObject(i)
            val a = actual.topOffenders[i]
            assertEquals("$label.top_offenders[$i].platform", e.getString("platform"), a.platform)
            assertEquals("$label.top_offenders[$i].app_id", e.getString("app_id"), a.appId)
            val expLabel = if (e.isNull("app_label")) null else e.getString("app_label")
            assertEquals("$label.top_offenders[$i].app_label", expLabel, a.appLabel)
            assertEquals("$label.top_offenders[$i].count", e.getLong("count"), a.count)
            assertEquals("$label.top_offenders[$i].penalty_points", e.getLong("penalty_points"), a.penaltyPoints)
            assertEquals("$label.top_offenders[$i].distraction_ms", e.getLong("distraction_ms"), a.distractionMs)
        }
    }

    @Test
    fun reportMatchesSharedVectors() {
        val root = JSONObject(readResource("test-vectors/report_cases.json"))
        val cases = root.getJSONArray("cases")
        assertTrue("expected non-empty vectors", cases.length() > 0)

        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val name = case.optString("name", "<unnamed>")
            val days = case.getInt("days")
            val start = case.getLong("start_utc_ms")
            val end = case.getLong("end_utc_ms")
            val input = parseInput(case.getJSONObject("input"))
            val actual = buildReport(days, start, end, input)
            val expected = case.getJSONObject("expected")

            assertEquals("$name.schema_version", expected.getInt("schema_version"), actual.schemaVersion)
            val window = expected.getJSONObject("window")
            assertEquals("$name.window.days", window.getInt("days"), actual.window.days)
            assertEquals("$name.window.start_utc_ms", window.getLong("start_utc_ms"), actual.window.startUtcMs)
            assertEquals("$name.window.end_utc_ms", window.getLong("end_utc_ms"), actual.window.endUtcMs)

            assertSlice(actual.desktop, expected.getJSONObject("desktop"), "$name.desktop")
            assertSlice(actual.android, expected.getJSONObject("android"), "$name.android")
            assertSlice(actual.overall, expected.getJSONObject("overall"), "$name.overall")
        }
    }
}
