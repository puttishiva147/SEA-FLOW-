package com.seaflow.shared.protocol

import java.net.Inet4Address
import java.net.NetworkInterface

/** Local network IPv4 address helper for TV pairing QR generation and diagnostics. */
object NetworkUtils {
    fun getLocalIpv4Addresses(): List<String> {
        val preferred = mutableListOf<String>()
        val others = mutableListOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val ifaceName = iface.name.lowercase()
                val isWifiOrEth = ifaceName.startsWith("wlan") || ifaceName.startsWith("eth") || ifaceName.startsWith("en")
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (isWifiOrEth) preferred += ip else others += ip
                    }
                }
            }
        } catch (_: Exception) {
            // Return whatever we gathered so far.
        }
        return (preferred + others).distinct()
    }

    fun getPrimaryLocalIp(): String? = getLocalIpv4Addresses().firstOrNull()
}
