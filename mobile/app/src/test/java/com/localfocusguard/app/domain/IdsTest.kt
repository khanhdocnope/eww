package com.localfocusguard.app.domain

import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdsTest {

    private val uuidV7 = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")

    @Test
    fun uuidV7HasCorrectVersionAndVariant() {
        val a = Ids.uuidV7()
        val b = Ids.uuidV7()
        assertTrue("unexpected format: $a", uuidV7.matches(a))
        assertTrue("unexpected format: $b", uuidV7.matches(b))
        assertNotEquals(a, b)
    }
}
