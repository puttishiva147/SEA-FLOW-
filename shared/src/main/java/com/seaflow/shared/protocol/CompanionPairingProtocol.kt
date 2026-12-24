package com.seaflow.shared.protocol

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.LinkedHashSet
import kotlin.random.Random

/**
 * Cryptographic helpers for SEA FLOW Phone <-> TV pairing, compact QR payloads,
 * replay protection, peer certificate pinning, and bounded reconnect backoff.
 *
 * QR payload format (compact v1 for low-density, instant-scan QR codes on TVs):
 *   seaflow://pair?v=1&h=<ip>&p=<port>&i=<id>&n=<name>&f=<16hex>&k=<nonceB64urlOrHex>&e=<expSec>
 *
 * Backward-compatible with legacy long parameter names (host, port, id, name, fp, nonce, exp).
 * Security invariant: TV is always the authority on session expiry (no phone clock-skew rejection).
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
        val bytes = ByteArray(6)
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

    /** Derives a 6-digit Short Authentication String (SAS) bound to the full pairing transcript. */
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

    /** Encodes using compact keys + Base64URL nonce so the TV QR code stays chunky and easy to scan. */
    fun encodeQrPayload(payload: PairingQrPayload): String {
        val compactNonce = runCatching {
            val raw = hexToBytes(payload.nonce.trim().lowercase())
            Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        }.getOrElse { payload.nonce.trim().lowercase() }

        val params = linkedMapOf(
            "v" to payload.version.toString(),
            "h" to payload.host.trim(),
            "p" to payload.port.toString(),
            "i" to payload.deviceId.trim(),
            "n" to payload.deviceName.trim().take(24),
            "f" to fingerprintPrefix(payload.fingerprintPrefix, 12),
            "k" to compactNonce,
            "e" to payload.expiresAtEpochSeconds.toString()
        )
        val query = params.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
        return "${CompanionConstants.QR_SCHEME}://${CompanionConstants.QR_HOST}?$query"
    }

    fun decodeQrPayload(raw: String): PairingQrPayload {
        val trimmed = raw.trim()
        val prefix = "${CompanionConstants.QR_SCHEME}://${CompanionConstants.QR_HOST}?"
        require(trimmed.startsWith(prefix, ignoreCase = true)) {
            "Not a valid SEA FLOW pairing QR code. Open SEA FLOW TV and scan its QR code."
        }
        val query = trimmed.substring(prefix.length)
        val params = mutableMapOf<String, String>()
        query.split("&").forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            if (idx <= 0) return@forEach
            val key = dec(pair.substring(0, idx)).lowercase()
            val value = dec(pair.substring(idx + 1))
            params[key] = value
        }
        val version = params["v"]?.toIntOrNull()
            ?: throw IllegalArgumentException("QR code is missing protocol version.")
        require(version == CompanionConstants.PROTOCOL_VERSION) {
            "Unsupported SEA FLOW QR version ($version). Update both apps."
        }
        val host = (params["h"] ?: params["host"])
            ?.trim()
            ?.takeIf { it.isNotBlank() && it.none(Char::isWhitespace) }
            ?: throw IllegalArgumentException("QR code is missing TV IP address.")
        val port = (params["p"] ?: params["port"])?.toIntOrNull()?.takeIf { it in 1..65535 }
            ?: throw IllegalArgumentException("QR code has an invalid port.")
        val deviceId = (params["i"] ?: params["id"])?.trim()?.takeIf { it.isNotBlank() && it.length <= 64 }
            ?: throw IllegalArgumentException("QR code is missing TV device ID.")
        val deviceName = (params["n"] ?: params["name"])?.trim()?.takeIf { it.isNotBlank() }?.take(48)
            ?: "SEA FLOW TV"
        val fp = (params["f"] ?: params["fp"])
            ?.uppercase()
            ?.filter { it in "0123456789ABCDEF" }
            ?.takeIf { it.length >= 12 }
            ?: throw IllegalArgumentException("QR code is missing certificate fingerprint.")

        val rawNonce = (params["k"] ?: params["nonce"])?.trim().orEmpty()
        val nonceHex = when {
            rawNonce.isEmpty() -> throw IllegalArgumentException("QR code is missing pairing nonce.")
            rawNonce.length >= CompanionConstants.MIN_NONCE_BYTES * 2 && rawNonce.all { it in "0123456789abcdefABCDEF" } ->
                rawNonce.lowercase()
            else -> runCatching {
                val decoded = Base64.getUrlDecoder().decode(rawNonce)
                require(decoded.size >= CompanionConstants.MIN_NONCE_BYTES) { "Nonce too short." }
                decoded.toHex()
            }.getOrElse {
                throw IllegalArgumentException("QR code has an invalid pairing nonce.")
            }
        }

        val exp = (params["e"] ?: params["exp"])?.toLongOrNull()
            ?: throw IllegalArgumentException("QR code is missing expiry timestamp.")
        return PairingQrPayload(
            version = version,
            host = host,
            port = port,
            deviceId = deviceId,
            deviceName = deviceName,
            fingerprintPrefix = fp,
            nonce = nonceHex,
            expiresAtEpochSeconds = exp
        )
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        val ab = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(ab, bb)
    }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Invalid hex length." }
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
    private fun dec(value: String): String = URLDecoder.decode(value, "UTF-8")
    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

/**
 * Tracks active pairing session expiry, nonce replay protection, single active attempt,
 * and basic rate limiting on the TV companion server. Uses monotonic [clockMs] so TV
 * wall-clock changes/NTP sync never invalidate an active pairing session.
 */
class PairingSessionManager(
    private val deviceId: String,
    private val deviceName: String,
    private val fingerprintSha256: String,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val wallClockSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    private val expiryMs: Long = CompanionConstants.PAIRING_EXPIRY_MS,
    private val rateLimitMs: Long = CompanionConstants.PAIRING_RATE_LIMIT_MS
) {
    @Volatile private var activeNonce: String? = null
    @Volatile private var expiresAtMonoMs: Long = 0L
    @Volatile private var expiresAtWallSec: Long = 0L
    @Volatile private var activeAttemptInFlight: Boolean = false
    @Volatile private var lastAttemptAtMs: Long = 0L
    private val consumedNonces = LinkedHashSet<String>()

    @Synchronized
    fun createOrGetActiveSession(host: String, port: Int, forceRotate: Boolean = false): PairingQrPayload {
        val now = clockMs()
        val current = activeNonce
        if (!forceRotate && current != null && now < expiresAtMonoMs) {
            return buildPayload(host, port, current, expiresAtWallSec)
        }
        val nonce = CompanionPairingProtocol.generateNonceHex()
        activeNonce = nonce
        expiresAtMonoMs = now + expiryMs
        expiresAtWallSec = wallClockSeconds() + (expiryMs / 1000L)
        activeAttemptInFlight = false
        return buildPayload(host, port, nonce, expiresAtWallSec)
    }

    @Synchronized
    fun currentSessionRemainingSeconds(): Long =
        ((expiresAtMonoMs - clockMs()) / 1000L).coerceAtLeast(0L)

    @Synchronized
    fun activeNonceOrNull(): String? = activeNonce?.takeIf { clockMs() < expiresAtMonoMs }

    @Synchronized
    fun validateAndClaimAttempt(nonce: String, allowManualSession: Boolean = false): Result<String> {
        val now = clockMs()
        if (lastAttemptAtMs > 0L && now - lastAttemptAtMs < rateLimitMs) {
            return Result.failure(IllegalStateException("Too many attempts. Wait a moment and retry."))
        }
        lastAttemptAtMs = now

        val current = activeNonce
            ?: return Result.failure(IllegalStateException("No active pairing session on this TV. Refresh the QR code."))
        if (now >= expiresAtMonoMs) {
            activeNonce = null
            activeAttemptInFlight = false
            return Result.failure(IllegalStateException("Pairing session expired. Refresh the QR code on your TV."))
        }
        if (activeAttemptInFlight) {
            return Result.failure(IllegalStateException("Another pairing request is already awaiting confirmation."))
        }
        val normalized = nonce.trim().lowercase()
        if (!allowManualSession && consumedNonces.contains(normalized)) {
            return Result.failure(IllegalStateException("This QR code was already used. Refresh the QR code on your TV."))
        }
        if (!allowManualSession && !CompanionPairingProtocol.constantTimeEquals(current, normalized)) {
            return Result.failure(IllegalArgumentException("QR code expired or does not match this TV's active session. Refresh QR."))
        }
        activeAttemptInFlight = true
        return Result.success(current)
    }

    @Synchronized
    fun consumeAndRotateAfterCompletion(nonce: String) {
        rememberConsumed(nonce.trim().lowercase())
        activeNonce?.let { rememberConsumed(it) }
        activeNonce = null
        expiresAtMonoMs = 0L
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
            } else break
        }
    }

    private fun buildPayload(host: String, port: Int, nonce: String, expSec: Long): PairingQrPayload =
        PairingQrPayload(
            version = CompanionConstants.PROTOCOL_VERSION,
            host = host,
            port = port,
            deviceId = deviceId,
            deviceName = deviceName,
            fingerprintPrefix = CompanionPairingProtocol.fingerprintPrefix(fingerprintSha256, 12),
            nonce = nonce,
            expiresAtEpochSeconds = expSec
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

    fun reset() { attempt = 0 }
    fun currentAttempt(): Int = attempt
}
