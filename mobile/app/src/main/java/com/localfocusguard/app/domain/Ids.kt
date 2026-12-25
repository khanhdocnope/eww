package com.localfocusguard.app.domain

import java.security.SecureRandom
import java.util.Locale

/** Sinh UUIDv7 offline (48-bit Unix ms + version 7 + variant RFC 4122). */
object Ids {
    private val random = SecureRandom()

    @Synchronized
    fun uuidV7(): String {
        val ts = System.currentTimeMillis() and 0xFFFF_FFFF_FFFFL
        val randA = random.nextInt(0x1000).toLong()
        val randB = random.nextLong() and 0x3FFF_FFFF_FFFF_FFFFL
        val msb = (ts shl 16) or (0x7L shl 12) or randA
        val lsb = Long.MIN_VALUE or randB // variant 10xx...
        val hex = String.format(Locale.US, "%016x%016x", msb, lsb)
        return buildString(36) {
            append(hex, 0, 8); append('-')
            append(hex, 8, 12); append('-')
            append(hex, 12, 16); append('-')
            append(hex, 16, 20); append('-')
            append(hex, 20, 32)
        }
    }
}
