package com.seaflow.shared.protocol

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.LinkedHashSet
import kotlin.math.min
import kotlin.random.Random

/**
 * Cryptographic helpers for SEA FLOW Phone <-> TV pairing, QR payload handling,
 * replay protection, peer certificate pinning, and bounded reconnect backoff.
 *
 * Security invariants:
 * - QR payloads carry NO reusable secrets; only a short-lived one-time nonce,
 *   device endpoint, and certificate fingerprint prefix.
 * - Both sides verify the same 6-digit Short Authentication String (SAS)
 *   derived from protocol version, nonce, both cert fingerprints, and device IDs.
 * - Replay attempts, expired nonces, and mismatched fingerprints are rejected.
 */
object CompanionPairingProtocol {
    private val secureRandom = SecureRandom()

    fun generateNonceHex(numBytes: Int = CompanionConstants.MIN_NONCE_BYTES): String {
        require(numBytes >= CompanionConstants.MIN_NONCE_BYTES) {
            "Nonce must be at least ${CompanionConstants.MIN_NONCE_BYTES} bytes."
        }
        val bytes = ByteArray(numBytes)
        secureRandom.nextBytes(bytes)
        return bytes.toHex()
    }

    fun generateDeviceId(prefix: String): String {
        val bytes = ByteArray(8)
        secureRandom.nextBytes(bytes)
        return "${prefix}-${bytes.toHex()}"
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    fun certificateFingerprint(certificate: X509Certificate): String =
        sha256Hex(certificate.encoded)

    fun fingerprintPrefix(fullSha256Hex: String, length: Int = 16): String =
        fullSha256Hex.uppercase().filter { it in "0123456789ABCDEF" }.take(length)

    fun matchesFingerprintPrefix(fullSha256Hex: String, prefix: String): Boolean {
        val cleanFull = fullSha256Hex.uppercase().filter { it in "0123456789ABCDEF" }
        val cleanPrefix = prefix.uppercase().filter { it in "0123456789ABCDEF" }
        return cleanPrefix.length >= 12 && cleanFull.startsWith(cleanPrefix)
    }

    /**
     * Derives a 6-digit human-readable Short Authentication String (SAS) bound to
     * the full pairing transcript so a MITM cannot substitute keys or endpoints.
     */
    fun deriveVerificationCode(
        protocolVersion: Int,
        nonceHex: String,
        tvFingerprintHex: String,
        phoneFingerprintHex: String,
        tvDeviceId: String,
        phoneDeviceId: String
    ): String {
        val transcript = listOf(
            "SEAFLOW-PAIR-V$protocolVersion",
            nonceHex.trim().lowercase(),
            tvFingerprintHex.trim().lowercase(),
            phoneFingerprintHex.trim().lowercase(),
            tvDeviceId.trim(),
            phoneDeviceId.trim()
        ).joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(transcript.toByteArray(Charsets.UTF_8))
        val value = ((digest[0].toInt() and 0x7F) shl 24) or
            ((digest[1].toInt() and 0xFF) shl 16) or
            ((digest[2].toInt() and 0xFF) shl 8) or
            (digest[3].toInt() and 0xFF)
        return (value % 1_000_000).toString().padStart(6, '0')
    }

    fun formatCodeForDisplay(code: String): String {
        val digits = code.filter(Char::isDigit)
        return if (digits.length == 6) "${digits.substring(0, 3)} ${digits.substring(3, 6)}" else code
    }

    fun encodeQrPayload(payload: PairingQrPayload): String {
        val params = linkedMapOf(
            "v" to payload.version.toString(),
            "host" to payload.host.trim(),
            "port" to payload.port.toString(),
            "id" to payload.deviceId.trim(),
            "name" to payload.deviceName.trim().take(48),
            "fp" to fingerprintPrefix(payload.fingerprintPrefix, 16),
            "nonce" to payload.nonce.trim().lowercase(),
            "exp" to payload.expiresAtEpochSeconds.toString()
        )
        val query = params.entries.joinToString("&") { (k, v) ->
            "${enc(k)}=${enc(v)}"
        }
        return "${CompanionConstants.QR_SCHEME}://${CompanionConstants.QR_HOST}?$query"
    }

    fun decodeQrPayload(raw: String): PairingQrPayload {
        val trimmed = raw.trim()
        val prefix = "${CompanionConstants.QR_SCHEME}://${CompanionConstants.QR_HOST}?"
        require(trimmed.startsWith(prefix, ignoreCase = true)) {
            "Not a valid SEA FLOW pairing QR code."
        }
        val query = trimmed.substring(prefix.length)
        val params = mutableMapOf<String, String>()
        query.split("&").forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            if (idx <= 0) return@forEach
            val key = dec(pair.substring(0, idx))
            val value = dec(pair.substring(idx + 1))
            params[key] = value
        }
        val version = params["v"]?.toIntOrNull()
            ?: throw IllegalArgumentException("QR code missing protocol version.")
        require(version == CompanionConstants.PROTOCOL_VERSION) {
            "Unsupported pairing QR version: $version"
        }
        val host = params["host"]?.takeIf { it.isNotBlank() && it.none(Char::isWhitespace) }
            ?: throw IllegalArgumentException("QR code missing TV host.")
        val port = params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("QR code has invalid port.")
        val deviceId = params["id"]?.takeIf { it.isNotBlank() && it.length <= 64 }
            ?: throw IllegalArgumentException("QR code missing TV device ID.")
        val deviceName = params["name"]?.takeIf { it.isNotBlank() }?.take(48) ?: "SEA FLOW TV"
        val fp = params["fp"]?.uppercase()?.filter { it in "0123456789ABCDEF" }
            ?.takeIf { it.length >= 12 }
            ?: throw IllegalArgumentException("QR code missing valid certificate fingerprint.")
        val nonce = params["nonce"]?.lowercase()?.filter { it in "0123456789abcdef" }
            ?.takeIf { it.length >= CompanionConstants.MIN_NONCE_BYTES * 2 }
            ?: throw IllegalArgumentException("QR code missing valid pairing nonce.")
        val exp = params["exp"]?.toLongOrNull()
            ?: throw IllegalArgumentException("QR code missing expiry timestamp.")
        return PairingQrPayload(
            version = version,
            host = host,
            port = port,
            deviceId = deviceId,
            deviceName = deviceName,
            fingerprintPrefix = fp,
            nonce = nonce,
            expiresAtEpochSeconds = exp
        )
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        val ab = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(ab, bb)
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
    private fun dec(value: String): String = URLDecoder.decode(value, "UTF-8")

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

/**
 * Tracks active pairing session expiry, nonce replay protection, single active attempt,
 * and basic rate limiting on the TV companion server.
 */
class PairingSessionManager(
    private val deviceId: String,
    private val deviceName: String,
    private val fingerprintSha256: String,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val expiryMs: Long = CompanionConstants.PAIRING_EXPIRY_MS,
    private val rateLimitMs: Long = CompanionConstants.PAIRING_RATE_LIMIT_MS
) {
    @Volatile
    private var activeNonce: String? = null

    @Volatile
    private var expiresAtMs: Long = 0L

    @Volatile
    private var activeAttemptInFlight: Boolean = false

    @Volatile
    private var lastAttemptAtMs: Long = 0L

    private val consumedNonces = LinkedHashSet<String>()

    @Synchronized
    fun createOrGetActiveSession(host: String, port: Int, forceRotate: Boolean = false): PairingQrPayload {
        val now = clockMs()
        val current = activeNonce
        if (!forceRotate && current != null && now < expiresAtMs) {
            return buildPayload(host, port, current, expiresAtMs)
        }
        val nonce = CompanionPairingProtocol.generateNonceHex()
        activeNonce = nonce
        expiresAtMs = now + expiryMs
        activeAttemptInFlight = false
        return buildPayload(host, port, nonce, expiresAtMs)
    }

    @Synchronized
    fun currentSessionRemainingSeconds(): Long {
        val remaining = (expiresAtMs - clockMs()) / 1000L
        return remaining.coerceAtLeast(0L)
    }

    @Synchronized
    fun activeNonceOrNull(): String? = activeNonce?.takeIf { clockMs() < expiresAtMs }

    @Synchronized
    fun validateAndClaimAttempt(nonce: String, allowManualSession: Boolean = false): Result<String> {
        val now = clockMs()
        if (now - lastAttemptAtMs < rateLimitMs) {
            return Result.failure(IllegalStateException("Too many pairing attempts. Wait a moment and retry."))
        }
        lastAttemptAtMs = now

        val current = activeNonce
            ?: return Result.failure(IllegalStateException("No active pairing session on this TV."))
        if (now >= expiresAtMs) {
            activeNonce = null
            activeAttemptInFlight = false
            return Result.failure(IllegalStateException("Pairing session expired. Refresh the QR code on your TV."))
        }
        if (activeAttemptInFlight) {
            return Result.failure(IllegalStateException("Another pairing request is already awaiting confirmation."))
        }
        val normalized = nonce.trim().lowercase()
        if (consumedNonces.contains(normalized)) {
            return Result.failure(IllegalStateException("This pairing session nonce was already used."))
        }
        if (!allowManualSession && !CompanionPairingProtocol.constantTimeEquals(current, normalized)) {
            return Result.failure(IllegalArgumentException("Pairing nonce does not match the active TV QR session."))
        }
        activeAttemptInFlight = true
        return Result.success(current)
    }

    @Synchronized
    fun consumeAndRotateAfterCompletion(nonce: String) {
        rememberConsumed(nonce.trim().lowercase())
        activeNonce?.let { rememberConsumed(it) }
        activeNonce = null
        expiresAtMs = 0L
        activeAttemptInFlight = false
    }

    @Synchronized
    fun releaseAttempt() {
        activeAttemptInFlight = false
    }

    private fun rememberConsumed(nonce: String) {
        consumedNonces.add(nonce)
        while (consumedNonces.size > CompanionConstants.MAX_CONSUMED_NONCES) {
            val iterator = consumedNonces.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            } else {
                break
            }
        }
    }

    private fun buildPayload(host: String, port: Int, nonce: String, expMs: Long): PairingQrPayload =
        PairingQrPayload(
            version = CompanionConstants.PROTOCOL_VERSION,
            host = host,
            port = port,
            deviceId = deviceId,
            deviceName = deviceName,
            fingerprintPrefix = CompanionPairingProtocol.fingerprintPrefix(fingerprintSha256, 16),
            nonce = nonce,
            expiresAtEpochSeconds = expMs / 1000L
        )
}

/** Bounded exponential backoff with jitter for reconnect loops. */
class ReconnectBackoff(
    private val minDelayMs: Long = CompanionConstants.MIN_RECONNECT_MS,
    private val maxDelayMs: Long = CompanionConstants.MAX_RECONNECT_MS,
    private val random: Random = Random.Default
) {
    private var attempt = 0

    fun nextDelayMs(): Long {
        val exp = (1L shl attempt.coerceAtMost(10))
        val raw = (minDelayMs * exp).coerceAtMost(maxDelayMs)
        attempt++
        val jitterBound = (raw / 4L).coerceAtLeast(1L)
        val jitter = random.nextLong(-jitterBound, jitterBound + 1L)
        return (raw + jitter).coerceIn(minDelayMs, maxDelayMs)
    }

    fun reset() {
        attempt = 0
    }

    fun currentAttempt(): Int = attempt
}
