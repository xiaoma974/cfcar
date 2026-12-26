package com.example.carwithin

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class BatteryVoltage(val second: Long, val low: Double, val high: Double, val latest: Double, val gap: Boolean, val endMs: Long = second * 1000, val startMs: Long = second * 1000)

internal data class BatteryRide(
    val start: Long, val vehicle: String, val device: String, val duration: Long = 0,
    val covered: Long = 0, val finished: Boolean = false, val samples: Int = 0,
    val firstCharge: Int? = null, val charge: Int? = null, val low: Double? = null, val high: Double? = null,
    val points: List<BatteryVoltage> = emptyList(),
    val peakAmps: Double? = null, val peakWatts: Double? = null, val maxTemperature: Double? = null,
    val maxDelta: Double? = null, val batteryId: String? = null,
) {
    fun sample(reading: BmsReading, elapsed: Long, previous: Long?): BatteryRide {
        val interval = previous?.let { elapsed - it }?.takeIf { it in 1..5000 }
        val volts = reading.volts
        val last = points.lastOrNull()
        val trend = when {
            volts == null -> points
            last != null && interval != null && elapsed / 5000 == last.second / 5 ->
                points.dropLast(1) + last.copy(low = minOf(last.low, volts), high = maxOf(last.high, volts), latest = volts, endMs = elapsed)
            else -> (points + BatteryVoltage(elapsed / 1000, volts, volts, volts, interval == null, elapsed, elapsed)).takeLast(120)
        }
        return copy(duration = elapsed, covered = covered + (interval ?: 0), samples = samples + 1,
            firstCharge = firstCharge ?: reading.percent, charge = reading.percent ?: charge,
            low = volts?.let { minOf(it, low ?: it) } ?: low, high = peak(high, volts), points = trend,
            peakAmps = peak(peakAmps, reading.amps?.let { kotlin.math.abs(it) }),
            peakWatts = peak(peakWatts, reading.watts?.toDouble()?.let { kotlin.math.abs(it) }),
            maxTemperature = peak(maxTemperature, reading.temperature), maxDelta = peak(maxDelta, reading.cellDelta))
    }

    private fun peak(before: Double?, value: Double?) = value?.let { maxOf(before ?: it, it) } ?: before

    fun voltageCsv(): String = buildString {
        append("elapsed_start_s,elapsed_end_s,minimum_voltage_v,maximum_voltage_v,latest_voltage_v,starts_segment,sample_kind\r\n")
        for (point in points) append(String.format(java.util.Locale.ROOT,
            "%.3f,%.3f,%.3f,%.3f,%.3f,%s,interval\r\n", point.startMs / 1000.0, point.endMs / 1000.0,
            point.low, point.high, point.latest, point.gap))
    }

    fun json() = JSONObject().apply {
        put("start", start)
        put("vehicle", vehicle)
        put("device", device)
        put("duration", duration)
        put("covered", covered)
        put("finished", finished)
        put("samples", samples)
        put("firstCharge", firstCharge)
        put("charge", charge)
        put("low", low)
        put("high", high)
        put("peakAmps", peakAmps)
        put("peakWatts", peakWatts)
        put("maxTemperature", maxTemperature)
        put("maxDelta", maxDelta)
        put("batteryId", batteryId)
        put("points", JSONArray().apply { points.forEach {
            put(JSONArray().put(it.second).put(it.low).put(it.high).put(it.latest).put(it.gap).put(it.endMs).put(it.startMs))
        } })
    }

    companion object {
        fun parse(data: JSONObject): BatteryRide = with(data) {
            val trend = getJSONArray("points")
            fun decimal(key: String) = optDouble(key).takeIf { it.isFinite() }
            BatteryRide(getLong("start"), optString("vehicle"), optString("device"), optLong("duration"),
                optLong("covered"), optBoolean("finished"), optInt("samples"),
                optInt("firstCharge", -1).takeIf { it >= 0 }, optInt("charge", -1).takeIf { it >= 0 },
                optDouble("low").takeIf { it.isFinite() }, optDouble("high").takeIf { it.isFinite() },
                (0 until trend.length()).map { i ->
                    val p = trend.getJSONArray(i)
                    BatteryVoltage(p.getLong(0), p.getDouble(1), p.getDouble(2), p.getDouble(3), p.getBoolean(4), p.optLong(5, p.getLong(0) * 1000), p.optLong(6, p.getLong(0) * 1000))
                }, decimal("peakAmps"), decimal("peakWatts"), decimal("maxTemperature"), decimal("maxDelta"), optString("batteryId").takeIf { it.isNotBlank() })
        }
    }
}

internal class BatteryRideHistory(context: Context) {
    private val prefs = context.getSharedPreferences("battery_ride_history", Context.MODE_PRIVATE)
    private val saved = MutableStateFlow(runCatching {
        val data = JSONArray(prefs.getString("records", "[]"))
        (0 until data.length()).mapNotNull { i -> runCatching { BatteryRide.parse(data.getJSONObject(i)) }.getOrNull() }
    }.getOrDefault(emptyList()))
    val records = saved.asStateFlow()
    private val recording = MutableStateFlow<BatteryRide?>(null)
    val active = recording.asStateFlow()
    private var deviceId = ""
    private var started = 0L
    private var previous: Long? = null
    private var lastSave = 0L

    fun start(id: String, name: String, vehicle: String) {
        if (id.isBlank() || active.value != null) return
        deviceId = id
        previous = null
        started = SystemClock.elapsedRealtime()
        lastSave = started
        recording.value = BatteryRide(System.currentTimeMillis(), vehicle, name, batteryId = id)
    }

    fun read(id: String, reading: BmsReading?) {
        val current = active.value ?: return
        if (id != deviceId || reading == null) {
            previous = null
            return
        }
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - started
        if (previous?.let { elapsed <= it } == true) return
        val updated = current.sample(reading, elapsed, previous)
        previous = elapsed
        recording.value = updated
        if (updated.samples == 1 || now - lastSave >= 10000) {
            save(updated)
            lastSave = now
        }
    }

    fun stop() {
        val current = active.value ?: return
        recording.value = null
        if (current.samples > 0) save(current.copy(finished = true, duration = SystemClock.elapsedRealtime() - started))
    }

    fun delete(id: Long) {
        if (active.value?.start != id) write(saved.value.filterNot { it.start == id })
    }

    private fun save(ride: BatteryRide) = write((listOf(ride) + saved.value.filterNot { it.start == ride.start }).take(20))

    private fun write(records: List<BatteryRide>) {
        prefs.edit().putString("records", JSONArray().apply { records.forEach { put(it.json()) } }.toString()).apply()
        saved.value = records
    }
}

