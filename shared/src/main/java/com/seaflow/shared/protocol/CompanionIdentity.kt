package com.seaflow.shared.protocol

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.os.Build
import java.math.BigInteger
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * Forces JSSE/TLS to always present the exact requested AndroidKeyStore alias,
 * with safe fallback chain resolution across OEM Conscrypt implementations.
 */
class SingleAliasX509KeyManager(
    private val delegate: X509ExtendedKeyManager,
    private val forcedAlias: String,
    private val fallbackCert: X509Certificate? = null
) : X509ExtendedKeyManager() {
    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> =
        arrayOf(forcedAlias)

    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?
    ): String = forcedAlias

    override fun chooseEngineClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?
    ): String = forcedAlias

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> =
        arrayOf(forcedAlias)

    override fun chooseServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        socket: Socket?
    ): String = forcedAlias

    override fun chooseEngineServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?
    ): String = forcedAlias

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? {
        val chain = runCatching { delegate.getCertificateChain(forcedAlias) }.getOrNull()
        if (!chain.isNullOrEmpty()) return chain
        return fallbackCert?.let { arrayOf(it) }
    }

    override fun getPrivateKey(alias: String?): PrivateKey? =
        runCatching { delegate.getPrivateKey(forcedAlias) }.getOrNull()

    companion object {
        fun wrapForAlias(keyStore: KeyStore, alias: String): Array<KeyManager> {
            val fallback = runCatching { keyStore.getCertificate(alias) as? X509Certificate }.getOrNull()
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore, null)
            }
            return kmf.keyManagers.map { km ->
                if (km is X509ExtendedKeyManager) SingleAliasX509KeyManager(km, alias, fallback) else km
            }.toTypedArray()
        }

        /**
         * Configures mutual-TLS protocol reliably across Android phones and Android TV ROMs.
         * Prefers TLSv1.2 to avoid Conscrypt's well-known AndroidKeyStore RSA-PSS TLSv1.3
         * "SSLHandshakeException: Connection closed by peer" failures on many TV chipsets.
         */
        fun configureCompatibleTls(socket: SSLSocket) {
            val supported = socket.supportedProtocols.toSet()
            socket.enabledProtocols = when {
                "TLSv1.2" in supported -> arrayOf("TLSv1.2")
                "TLSv1.3" in supported -> arrayOf("TLSv1.3")
                else -> socket.supportedProtocols
            }
        }

        fun configureCompatibleTls(serverSocket: SSLServerSocket) {
            val supported = serverSocket.supportedProtocols.toSet()
            serverSocket.enabledProtocols = when {
                "TLSv1.2" in supported -> arrayOf("TLSv1.2")
                "TLSv1.3" in supported -> arrayOf("TLSv1.3")
                else -> serverSocket.supportedProtocols
            }
        }
    }
}

/**
 * Persistent device identity backed by AndroidKeyStore (RSA-2048).
 * Private keys never leave AndroidKeyStore; only the X.509 certificate
 * SHA-256 fingerprint is shared and pinned across paired peers.
 */
class CompanionIdentity(
    context: Context,
    private val alias: String = "seaflow-companion-identity"
) {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val prefs = context.applicationContext.getSharedPreferences("seaflow_identity", Context.MODE_PRIVATE)

    val deviceId: String = prefs.getString("device_id", null) ?: CompanionPairingProtocol.generateDeviceId(
        if (alias.contains("tv")) "tv" else "phone"
    ).also { prefs.edit().putString("device_id", it).apply() }

    val deviceName: String = prefs.getString("device_name", null)
        ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}".trim().take(40)

    init {
        if (!store.containsAlias(alias) || runCatching { store.getCertificate(alias) == null }.getOrDefault(true)) {
            runCatching { store.deleteEntry(alias) }
            createIdentity()
        }
    }

    fun updateDeviceName(name: String) {
        val cleaned = name.trim().take(40)
        if (cleaned.isNotEmpty()) {
            prefs.edit().putString("device_name", cleaned).apply()
        }
    }

    val certificate: X509Certificate
        get() = store.getCertificate(alias) as X509Certificate

    val fingerprintSha256: String
        get() = CompanionPairingProtocol.certificateFingerprint(certificate)

    fun createKeyManagers(): Array<KeyManager> =
        SingleAliasX509KeyManager.wrapForAlias(store, alias)

    fun createPairingSslContext(
        capturedPeerCertificate: AtomicReference<X509Certificate?>,
        expectedFingerprintPrefix: String? = null
    ): SSLContext {
        val trustManager = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                require(chain.isNotEmpty()) { "Peer did not present a client certificate." }
                capturedPeerCertificate.set(chain[0])
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                require(chain.isNotEmpty()) { "TV did not present a server certificate." }
                val cert = chain[0]
                if (!expectedFingerprintPrefix.isNullOrBlank()) {
                    val actual = CompanionPairingProtocol.certificateFingerprint(cert)
                    require(CompanionPairingProtocol.matchesFingerprintPrefix(actual, expectedFingerprintPrefix)) {
                        "TV certificate fingerprint does not match the scanned QR code."
                    }
                }
                capturedPeerCertificate.set(cert)
            }
        }
        return SSLContext.getInstance("TLSv1.2").apply {
            init(createKeyManagers(), arrayOf(trustManager), SecureRandom())
        }
    }

    fun createPinnedSslContext(
        capturedPeerFingerprint: AtomicReference<String?>,
        isFingerprintAllowed: (String) -> Boolean
    ): SSLContext {
        val trustManager = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                verify(chain, "Client")
            }

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                verify(chain, "TV")
            }

            private fun verify(chain: Array<X509Certificate>, role: String) {
                require(chain.isNotEmpty()) { "$role did not present a TLS certificate." }
                val fp = CompanionPairingProtocol.certificateFingerprint(chain[0])
                require(isFingerprintAllowed(fp)) {
                    "$role certificate is not paired or has been revoked. Pair again to reconnect."
                }
                capturedPeerFingerprint.set(fp)
            }
        }
        return SSLContext.getInstance("TLSv1.2").apply {
            init(createKeyManagers(), arrayOf(trustManager), SecureRandom())
        }
    }

    private fun createIdentity() {
        val start = Calendar.getInstance()
        val end = Calendar.getInstance().apply { add(Calendar.YEAR, 10) }
        val subject = X500Principal("CN=SEAFLOW-${UUID.randomUUID()}")
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY or KeyProperties.PURPOSE_DECRYPT
        )
            .setKeySize(2048)
            .setCertificateSubject(subject)
            .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
            .setCertificateNotBefore(start.time)
            .setCertificateNotAfter(end.time)
            .setDigests(
                KeyProperties.DIGEST_NONE,
                KeyProperties.DIGEST_SHA1,
                KeyProperties.DIGEST_SHA256,
                KeyProperties.DIGEST_SHA384,
                KeyProperties.DIGEST_SHA512
            )
            .setSignaturePaddings(
                KeyProperties.SIGNATURE_PADDING_RSA_PKCS1,
                KeyProperties.SIGNATURE_PADDING_RSA_PSS
            )
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
            .build()

        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
            initialize(spec)
            generateKeyPair()
        }
    }
}
