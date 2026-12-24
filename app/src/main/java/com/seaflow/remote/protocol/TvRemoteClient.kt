package com.seaflow.remote.protocol

import android.content.Context
import com.seaflow.shared.protocol.SingleAliasX509KeyManager
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Android TV Remote v2 client (:6466) with:
 * - Explicit AndroidKeyStore alias selection (never collides with Companion identity)
 * - Dedicated background sendExecutor (eliminates NetworkOnMainThreadException!)
 * - Clean async result callbacks and connection-state visibility
 */
internal class TvRemoteClient(
    context: Context,
    host: String,
    pairedCertificateDer: ByteArray,
    private val onStatus: (String) -> Unit
) : AutoCloseable {
    private val certificate = CertificateFactory.getInstance("X.509")
        .generateCertificate(pairedCertificateDer.inputStream()) as X509Certificate
    private val socket: SSLSocket
    private val connected = AtomicBoolean(false)
    private val writeLock = Any()
    private val sendExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "seaflow-atv-send").apply { isDaemon = true }
    }
    private var supportedFeatures = 0L
    @Volatile private var imeCounter = 0L
    @Volatile private var imeFieldCounter = 0L

    init {
        TvClientIdentity(context.applicationContext)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val keyManagers = SingleAliasX509KeyManager.wrapForAlias(store, TvClientIdentity.ALIAS)
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf(certificate)
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                require(chain.isNotEmpty() && chain[0].encoded.contentEquals(certificate.encoded)) {
                    "The TV certificate changed. Pair this TV again to protect the connection."
                }
            }
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(keyManagers, arrayOf(trust), null) }
        socket = ssl.socketFactory.createSocket() as SSLSocket
        try {
            socket.connect(InetSocketAddress(host, REMOTE_PORT), 8_000)
            socket.soTimeout = 15_000
            val supported = socket.supportedProtocols.toSet()
            socket.enabledProtocols = listOf("TLSv1.3", "TLSv1.2").filter { it in supported }.toTypedArray()
            socket.startHandshake()
            configure()
        } catch (error: Exception) {
            try { socket.close() } catch (_: Exception) { }
            sendExecutor.shutdownNow()
            throw error
        }
        connected.set(true)
        socket.soTimeout = 0
        Thread({ readLoop() }, "seaflow-tv-reader").apply { isDaemon = true; start() }
    }

    fun isConnected(): Boolean = connected.get() && !socket.isClosed

    private fun configure() {
        val first = ProtoWire.fields(ProtoWire.readDelimited(socket.inputStream))
        val config = first.firstOrNull { it.number == 1 }?.data
            ?: throw IllegalStateException(
                "TV did not send its remote configuration. Received protocol fields: " +
                    first.joinToString { it.number.toString() } + "."
            )
        val configFields = ProtoWire.fields(config)
        supportedFeatures = configFields.firstOrNull { it.number == 1 }?.integer ?: 0L
        val deviceInfo = ProtoWire.string(4, "1") +
            ProtoWire.uint(3, 1) +
            ProtoWire.string(5, "com.seaflow.remote") +
            ProtoWire.string(6, "1.0.0")
        writeBlocking(ProtoWire.uint(1, supportedFeatures) + ProtoWire.message(2, deviceInfo))

        val deadline = System.nanoTime() + CONFIGURE_TIMEOUT_NS
        var activated = false
        while (!activated && System.nanoTime() < deadline) {
            val frame = ProtoWire.fields(ProtoWire.readDelimited(socket.inputStream))
            val ping = frame.firstOrNull { it.number == 8 }?.data
            if (ping != null) {
                val value = ProtoWire.fields(ping).firstOrNull { it.number == 1 }?.integer ?: 0L
                writeBlocking(ProtoWire.message(9, ProtoWire.uint(1, value)))
                continue
            }
            if (frame.any { it.number == 2 }) {
                activated = true
                continue
            }
            val status = frame.firstOrNull { it.number == 2 }?.integer
            throw IllegalStateException(
                "TV did not activate the remote session. Received protocol fields: " +
                    frame.joinToString { it.number.toString() } +
                    (status?.let { "; status=$it" } ?: "") + ". Check that Android TV Remote service is enabled on the TV."
            )
        }
        check(activated) { "Timed out waiting for the TV to activate the remote session." }
        writeBlocking(ProtoWire.message(2, ProtoWire.uint(1, supportedFeatures)))
        onStatus("Connected · " + featureSummary(supportedFeatures))
    }

    fun press(
        keyCode: Int,
        longPress: Boolean = false,
        onComplete: ((Boolean, String?) -> Unit)? = null
    ) {
        val direction = if (longPress) 1L else 3L
        val payload = ProtoWire.uint(1, keyCode.toLong()) + ProtoWire.uint(2, direction)
        enqueueWrite(ProtoWire.message(10, payload), onComplete)
    }

    fun launchAppLink(
        uri: String,
        onComplete: ((Boolean, String?) -> Unit)? = null
    ) {
        if (!(uri.startsWith("https://") || uri.startsWith("http://") || uri.startsWith("intent://"))) {
            onComplete?.invoke(false, "Only web or Android intent links can be launched.")
            return
        }
        enqueueWrite(ProtoWire.message(90, ProtoWire.string(1, uri)), onComplete)
    }

    fun sendText(
        text: String,
        onComplete: ((Boolean, String?) -> Unit)? = null
    ) {
        if (text.isEmpty() || text.length > 500) {
            onComplete?.invoke(false, "Text must contain 1 to 500 characters.")
            return
        }
        val imeObject = ProtoWire.uint(1, text.length.toLong()) +
            ProtoWire.uint(2, text.length.toLong()) +
            ProtoWire.string(3, text)
        val editInfo = ProtoWire.uint(1, 1) + ProtoWire.message(2, imeObject)
        val batch = ProtoWire.uint(1, imeCounter) +
            ProtoWire.uint(2, imeFieldCounter) +
            ProtoWire.message(3, editInfo)
        enqueueWrite(ProtoWire.message(21, batch), onComplete)
    }

    private fun enqueueWrite(message: ByteArray, onComplete: ((Boolean, String?) -> Unit)?) {
        if (!isConnected()) {
            onComplete?.invoke(false, "TV remote is disconnected.")
            return
        }
        sendExecutor.execute {
            try {
                check(isConnected()) { "TV connection is closed." }
                writeBlocking(message)
                onComplete?.invoke(true, null)
            } catch (error: Exception) {
                val msg = error.localizedMessage ?: "Command send failed."
                if (socket.isClosed) {
                    connected.set(false)
                    onStatus("Disconnected: $msg")
                }
                onComplete?.invoke(false, msg)
            }
        }
    }

    private fun readLoop() {
        try {
            while (connected.get() && !socket.isClosed) {
                val fields = ProtoWire.fields(ProtoWire.readDelimited(socket.inputStream))
                val ping = fields.firstOrNull { it.number == 8 }?.data
                if (ping != null) {
                    val value = ProtoWire.fields(ping).firstOrNull { it.number == 1 }?.integer ?: 0L
                    enqueueWrite(ProtoWire.message(9, ProtoWire.uint(1, value)), null)
                }
                val ime = fields.firstOrNull { it.number == 20 }?.data
                if (ime != null) {
                    val imeFields = ProtoWire.fields(ime)
                    val appInfo = imeFields.firstOrNull { it.number == 1 }?.data?.let(ProtoWire::fields).orEmpty()
                    val textStatus = imeFields.firstOrNull { it.number == 2 }?.data?.let(ProtoWire::fields).orEmpty()
                    imeCounter = appInfo.firstOrNull { it.number == 1 }?.integer ?: imeCounter
                    imeFieldCounter = textStatus.firstOrNull { it.number == 1 }?.integer ?: imeFieldCounter
                }
                val imeShow = fields.firstOrNull { it.number == 22 }?.data
                if (imeShow != null) {
                    val status = ProtoWire.fields(imeShow).firstOrNull { it.number == 2 }?.data?.let(ProtoWire::fields).orEmpty()
                    imeFieldCounter = status.firstOrNull { it.number == 1 }?.integer ?: imeFieldCounter
                }
            }
        } catch (error: Exception) {
            if (connected.get()) onStatus("Disconnected: " + (error.localizedMessage ?: "connection lost"))
            connected.set(false)
        }
    }

    private fun writeBlocking(message: ByteArray) {
        synchronized(writeLock) {
            check(!socket.isClosed) { "TV connection is closed." }
            ProtoWire.writeDelimited(socket.outputStream, message)
        }
    }

    private fun featureSummary(features: Long): String = buildList {
        if (features and (1L shl 1) != 0L) add("nav")
        if (features and (1L shl 5) != 0L) add("power")
        if (features and (1L shl 6) != 0L) add("volume")
        if (features and (1L shl 9) != 0L) add("apps")
    }.joinToString(" · ").ifBlank { "basic" }

    override fun close() {
        connected.set(false)
        try { socket.close() } catch (_: Exception) { }
        sendExecutor.shutdownNow()
    }

    companion object {
        private const val REMOTE_PORT = 6466
        private const val CONFIGURE_TIMEOUT_NS = 15_000_000_000L
    }
}