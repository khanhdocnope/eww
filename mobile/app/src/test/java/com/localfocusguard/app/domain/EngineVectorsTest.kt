package com.localfocusguard.app.domain

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Đọc chung `shared-schema/test-vectors/state_machine_cases.json` (test resources). */
class EngineVectorsTest {

    private fun readResource(path: String): String {
        val loader = javaClass.classLoader ?: error("no classloader")
        val stream = loader.getResourceAsStream(path) ?: error("missing test resource: $path")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    @Test
    fun engineMatchesSharedStateMachineVectors() {
        val root = JSONObject(readResource("test-vectors/state_machine_cases.json"))
        val cases = root.getJSONArray("cases")
        assertTrue("expected non-empty vectors", cases.length() > 0)

        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val name = case.optString("name", "<unnamed>")
            val p = case.getJSONObject("policy")
            val policy = Policy(
                durationMs = p.getLong("duration_ms"),
                gracePeriodMs = p.getLong("grace_period_ms"),
                warningAtMs = p.getLong("warning_at_ms"),
                penaltyPoints = p.getInt("penalty_points"),
                abandonPenaltyPoints = p.getInt("abandon_penalty_points"),
                cleanReturnMs = p.getLong("clean_return_ms"),
            )
            val engine = Engine.start(policy, 0L)
            val steps = case.getJSONArray("steps")

            for (j in 0 until steps.length()) {
                val step = steps.getJSONObject(j)
                val op = step.getString("op")
                val atMs = step.getLong("at_ms")
                val offending = if (step.isNull("offending")) {
                    null
                } else {
                    val appId = step.getString("offending")
                    Offender(appId = appId, appLabel = appId, windowTitle = null)
                }

                val effects: List<Effect> = when (op) {
                    "tick" -> engine.tick(atMs, offending)
                    "abandon" -> engine.abandon(atMs, step.optBoolean("confirmed", false))
                    else -> error("$name step $j: unknown op $op")
                }

                val expectedPhase = Phase.valueOf(step.getString("expect_phase"))
                assertEquals("$name step $j ($op@$atMs): phase mismatch", expectedPhase, engine.phase)

                val expectedJson = step.getJSONArray("expect_effects")
                val expected = (0 until expectedJson.length()).map { expectedJson.getString(it) }
                val actual = effects.map { it.kind() }
                assertEquals("$name step $j ($op@$atMs): effects mismatch", expected, actual)
            }
        }
    }
}
