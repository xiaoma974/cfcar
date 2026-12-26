package com.example.carwithin

/** Main-thread only. Only sustained responses from the active transport restore its retry budget. */
internal class TransportRecovery {
    private var failures = 0
    private var first: Long? = null
    private var last: Long? = null

    fun reset() {
        failures = 0
        beginTransport()
    }

    fun beginTransport() {
        first = null
        last = null
    }

    fun acknowledged(now: Long) {
        if (last?.let { now - it in 0L..4000L } != true) first = now
        last = now
        if (now - (first ?: now) >= 15_000) failures = 0
    }

    fun nextDelay(sameRouteRetry: Boolean = false): Long? {
        // Retry an established TCP session once without rebuilding the Wi-Fi route.
        if (sameRouteRetry) {
            if (failures != 0) return null
            failures++
            return 300L
        }
        if (failures >= 5) return null
        return (1000L shl failures++).coerceAtMost(8000L)
    }
}
