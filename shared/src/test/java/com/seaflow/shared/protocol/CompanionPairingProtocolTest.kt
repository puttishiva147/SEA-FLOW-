package com.seaflow.shared.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class CompanionPairingProtocolTest {
    private val sampleTvFp = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90"
    private val samplePhoneFp = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff"

    @Test
    fun qrPayloadRoundTripsWithoutSecrets() {
        val nonce = CompanionPairingProtocol.generateNonceHex()
        val payload = PairingQrPayload(
            host = "192.168.1.42",
            port = 6470,
            deviceId = "tv-abc123",
            deviceName = "Living Room TV",
            fingerprintPrefix = CompanionPairingProtocol.fingerprintPrefix(sampleTvFp, 16),
            nonce = nonce,
            expiresAtEpochSeconds = 2_000_000_000L
        )
        val encoded = CompanionPairingProtocol.encodeQrPayload(payload)
        assertTrue(encoded.startsWith("seaflow://pair?"))
        val decoded = CompanionPairingProtocol.decodeQrPayload(encoded)
        assertEquals(payload, decoded)
    }

    @Test
    fun rejectsMalformedOrWrongSchemeQrPayload() {
        assertThrows(IllegalArgumentException::class.java) {
            CompanionPairingProtocol.decodeQrPayload("https://example.com/not-seaflow")
        }
        assertThrows(IllegalArgumentException::class.java) {
            CompanionPairingProtocol.decodeQrPayload("seaflow://pair?v=2&host=1.2.3.4&port=6470")
        }
    }

    @Test
    fun sasCodeIsDeterministicAndBoundToTranscript() {
        val nonce = CompanionPairingProtocol.generateNonceHex()
        val codeA = CompanionPairingProtocol.deriveVerificationCode(1, nonce, sampleTvFp, samplePhoneFp, "tv-1", "phone-1")
        val codeB = CompanionPairingProtocol.deriveVerificationCode(1, nonce, sampleTvFp, samplePhoneFp, "tv-1", "phone-1")
        val codeTampered = CompanionPairingProtocol.deriveVerificationCode(1, nonce, sampleTvFp.replace('a', 'b'), samplePhoneFp, "tv-1", "phone-1")

        assertEquals(6, codeA.length)
        assertEquals(codeA, codeB)
        assertNotEquals(codeA, codeTampered)
        assertEquals("${codeA.substring(0, 3)} ${codeA.substring(3, 6)}", CompanionPairingProtocol.formatCodeForDisplay(codeA))
    }

    @Test
    fun fingerprintPrefixVerificationMatchesOnlyValidPrefix() {
        assertTrue(CompanionPairingProtocol.matchesFingerprintPrefix(sampleTvFp, sampleTvFp.take(16)))
        assertFalse(CompanionPairingProtocol.matchesFingerprintPrefix(sampleTvFp, "ffffffffffffffff"))
        assertFalse(CompanionPairingProtocol.matchesFingerprintPrefix(sampleTvFp, "a1b2")) // too short
    }

    @Test
    fun sessionManagerEnforcesExpirySingleAttemptAndReplayProtection() {
        var nowMs = 10_000L
        val mgr = PairingSessionManager(
            deviceId = "tv-1",
            deviceName = "TV",
            fingerprintSha256 = sampleTvFp,
            clockMs = { nowMs },
            expiryMs = 60_000L,
            rateLimitMs = 100L
        )
        val qr = mgr.createOrGetActiveSession("192.168.1.10", 6470)

        nowMs += 200L
        assertTrue(mgr.validateAndClaimAttempt(qr.nonce).isSuccess)

        // Second concurrent attempt must be rejected
        nowMs += 200L
        assertTrue(mgr.validateAndClaimAttempt(qr.nonce).isFailure)

        // Consume nonce and verify replay fails
        mgr.consumeAndRotateAfterCompletion(qr.nonce)
        val qr2 = mgr.createOrGetActiveSession("192.168.1.10", 6470)
        nowMs += 200L
        assertTrue(mgr.validateAndClaimAttempt(qr.nonce).isFailure)

        // Advance past expiry
        nowMs += 65_000L
        assertTrue(mgr.validateAndClaimAttempt(qr2.nonce).isFailure)
    }

    @Test
    fun reconnectBackoffGrowsAndRemainsBounded() {
        val backoff = ReconnectBackoff(minDelayMs = 1_000L, maxDelayMs = 10_000L, random = Random(42))
        val samples = List(8) { backoff.nextDelayMs() }
        samples.forEach { d ->
            assertTrue("Expected delay in [1000..10000], got $d", d in 1_000L..10_000L)
        }
        assertTrue(samples.last() >= samples.first())
        backoff.reset()
        assertEquals(0, backoff.currentAttempt())
    }
}
