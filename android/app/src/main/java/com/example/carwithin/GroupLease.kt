package com.example.carwithin

/** Never disclose or release a group merely because the phone happens to be its owner. */
internal class GroupLease {
    private var created = false
    private var name: String? = null
    private var secret: String? = null
    private var iface: String? = null

    fun created(ssid: String? = null, password: String? = null) {
        created = true
        name = ssid
        secret = password
    }

    fun confirm(ssid: String, password: String, device: String): Boolean {
        if (!created || ssid.isBlank() || password.isBlank() || device.isBlank()) return false
        if (name != null && (name != ssid || secret != password)) return false
        if (iface != null && iface != device) return false
        name = ssid
        secret = password
        iface = device
        return true
    }

    fun owns(ssid: String?, password: String?, device: String?) =
        created && name != null && name == ssid && secret == password && (iface == null || iface == device)
}
