package com.localfocusguard.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyTest {

    @Test
    fun fromRequestAppliesDocumentedDefaults() {
        val policy = Policy.fromRequest(
            durationMinutes = 25,
            gracePeriodSeconds = 30,
            penaltyPoints = null,
            abandonPenaltyPoints = null,
            allowedTargets = listOf(" Com.App ", "com.app", "", "com.Notes"),
        ).getOrThrow()

        assertEquals(1_500_000L, policy.durationMs)
        assertEquals(30_000L, policy.gracePeriodMs)
        assertEquals(10_000L, policy.warningAtMs)
        assertEquals(5, policy.penaltyPoints)
        assertEquals(20, policy.abandonPenaltyPoints)
        assertEquals(5_000L, policy.cleanReturnMs)
        assertEquals(listOf("com.app", "com.notes"), policy.allowedTargets)
        assertTrue(policy.isAllowed("COM.APP"))
        assertFalse(policy.isAllowed("com.google.android.youtube"))
        assertEquals(null, policy.validate())
    }

    @Test
    fun fromRequestRejectsOutOfRangeValues() {
        assertTrue(Policy.fromRequest(0, 30, null, null, emptyList()).isFailure)
        assertTrue(Policy.fromRequest(481, 30, null, null, emptyList()).isFailure)
        assertTrue(Policy.fromRequest(25, -1, null, null, emptyList()).isFailure)
        assertTrue(Policy.fromRequest(25, 301, null, null, emptyList()).isFailure)
        assertTrue(Policy.fromRequest(25, 30, 0, null, emptyList()).isFailure)
        assertTrue(Policy.fromRequest(25, 30, null, 10_001, emptyList()).isFailure)
        assertTrue(Policy.fromRequest(25, 0, 100, 50, emptyList()).isSuccess)
    }

    @Test
    fun zeroGraceIsAllowed() {
        val policy = Policy.fromRequest(1, 0, null, null, emptyList()).getOrThrow()
        assertEquals(0L, policy.gracePeriodMs)
        assertEquals(60_000L, policy.durationMs)
    }
}
