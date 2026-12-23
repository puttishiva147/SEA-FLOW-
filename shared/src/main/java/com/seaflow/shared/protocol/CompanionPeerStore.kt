package com.seaflow.shared.protocol

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Persistent store for paired peer certificate fingerprints and non-secret metadata. */
class CompanionPeerStore(context: Context, prefsName: String = "seaflow_companion_peers") {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    @Synchronized
    fun listPeers(): List<PairedPeer> {
        val raw = prefs.getString(KEY_PEERS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        PairedPeer(
                            deviceId = obj.getString("deviceId"),
                            deviceName = obj.optString("deviceName", "Paired Device"),
                            fingerprintSha256 = obj.getString("fingerprintSha256").lowercase(),
                            lastHost = obj.optString("lastHost", ""),
                            lastPort = obj.optInt("lastPort", CompanionConstants.DEFAULT_PORT),
                            pairedAtMs = obj.optLong("pairedAtMs", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun savePeer(peer: PairedPeer) {
        val normalized = peer.copy(fingerprintSha256 = peer.fingerprintSha256.lowercase())
        val updated = listPeers()
            .filterNot { it.deviceId == normalized.deviceId || it.fingerprintSha256 == normalized.fingerprintSha256 }
            .toMutableList()
        updated.add(0, normalized)
        persist(updated)
    }

    @Synchronized
    fun updateEndpoint(fingerprintSha256: String, host: String, port: Int) {
        val fp = fingerprintSha256.lowercase()
        val updated = listPeers().map { peer ->
            if (peer.fingerprintSha256 == fp) peer.copy(lastHost = host, lastPort = port) else peer
        }
        persist(updated)
    }

    @Synchronized
    fun findByFingerprint(fingerprintSha256: String): PairedPeer? {
        val fp = fingerprintSha256.lowercase()
        return listPeers().firstOrNull { it.fingerprintSha256 == fp }
    }

    @Synchronized
    fun isTrustedFingerprint(fingerprintSha256: String): Boolean =
        findByFingerprint(fingerprintSha256) != null

    @Synchronized
    fun revokePeer(deviceId: String) {
        persist(listPeers().filterNot { it.deviceId == deviceId })
    }

    @Synchronized
    fun revokeByFingerprint(fingerprintSha256: String) {
        val fp = fingerprintSha256.lowercase()
        persist(listPeers().filterNot { it.fingerprintSha256 == fp })
    }

    @Synchronized
    fun clearAll() {
        prefs.edit().remove(KEY_PEERS).apply()
    }

    private fun persist(peers: List<PairedPeer>) {
        val arr = JSONArray()
        peers.forEach { peer ->
            arr.put(
                JSONObject()
                    .put("deviceId", peer.deviceId)
                    .put("deviceName", peer.deviceName)
                    .put("fingerprintSha256", peer.fingerprintSha256)
                    .put("lastHost", peer.lastHost)
                    .put("lastPort", peer.lastPort)
                    .put("pairedAtMs", peer.pairedAtMs)
            )
        }
        prefs.edit().putString(KEY_PEERS, arr.toString()).apply()
    }

    companion object {
        private const val KEY_PEERS = "peers_json"
    }
}
