package com.example.carwithin

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address

// WifiManager.UNKNOWN_SSID is public from API 30. Earlier Android versions return the same sentinel.
private const val UNKNOWN_NETWORK = "<unknown ssid>"

internal data class Hotspot(
    val route: P2pController.Route,
    val ssid: String?,
    val bssid: String?,
    val gateway: String,
) {
    val label get() = "${ssid ?: "名称不可见"} · 网关 $gateway"
    // Never remember an AP by a common gateway, SSID prefix or interface alone.
    val identity get() = hotspotIdentity(ssid, bssid, gateway)
}

internal fun hotspotIdentity(ssid: String?, bssid: String?, gateway: String): String? {
    if (ssid.isNullOrBlank() || ssid == UNKNOWN_NETWORK || gateway.isBlank()) return null
    if (bssid.isNullOrBlank()) return null
    return runCatching { Target(ssid, bssid) }.getOrNull()?.let { "$ssid/${it.mac()}/$gateway" }
}

internal fun InstrumentModel.acceptsHotspot(ssid: String?, gateway: String, requested: String?): Boolean =
    supportsAp && (!usesNamedAp || matches(ssid)) && gateway.isNotBlank() &&
        (if (usesManualGateway) !requested.isNullOrBlank() && gateway == requested
         else apGateway == null || gateway == apGateway)

@Suppress("DEPRECATION")
internal fun Context.currentHotspot(model: InstrumentModel): Hotspot? {
    if (!model.supportsAp) return null
    val cm = getSystemService(ConnectivityManager::class.java)
    val wifi = cm.allNetworks.mapNotNull { network ->
        val caps = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_WIFI_P2P)) return@mapNotNull null
        val link = cm.getLinkProperties(network) ?: return@mapNotNull null
        val iface = link.interfaceName ?: return@mapNotNull null
        if (iface.contains("p2p", ignoreCase = true)) return@mapNotNull null
        Triple(network, caps, link)
    }
    // A global WifiInfo cannot identify one of several simultaneous station networks.
    val (network, caps, link) = wifi.singleOrNull() ?: return null
    val gateway = link.routes.firstNotNullOfOrNull { if (it.isDefaultRoute) it.gateway as? Inet4Address else null } ?: return null
    val local = link.linkAddresses.firstNotNullOfOrNull { it.address as? Inet4Address } ?: return null
    if (!gateway.isSiteLocalAddress || !local.isSiteLocalAddress || gateway == local) return null
    val info = if (Build.VERSION.SDK_INT >= 29) caps.transportInfo as? WifiInfo else null
    val visible = if (info?.ssid != null && info.ssid != UNKNOWN_NETWORK) info else
        runCatching { applicationContext.getSystemService(WifiManager::class.java).connectionInfo }.getOrNull()
            ?.takeIf { wifiInfo ->
                // Do not attribute a different station's connectionInfo to this Network.
                local.address.withIndex().all { (index, byte) ->
                    ((wifiInfo.ipAddress ushr (index * 8)) and 255) == (byte.toInt() and 255)
                }
            }
    val ssid = visible?.ssid?.removeSurrounding("\"")?.takeUnless { it == UNKNOWN_NETWORK || it.isBlank() }
    val bssid = visible?.bssid
    val address = gateway.hostAddress ?: return null
    val peer = if (hotspotIdentity(ssid, bssid, address) != null) Target(ssid, bssid) else null
    // ThinkerRide discovers the display via BLE. Zeeho verifies HUName against the selected SSID.
    val route = P2pController.Route(peer, link.interfaceName, local, if (model.usesThinkerRide) null else gateway, network)
    return Hotspot(route, ssid, bssid, address)
}
