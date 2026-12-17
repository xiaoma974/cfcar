package com.example.carwithin

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class XiaohaReading(val identity: String, val percent: Int, val at: Long)
internal data class XiaohaState(
    val scanning: Boolean = false,
    val selected: String? = null,
    val readings: List<XiaohaReading> = emptyList(),
    val message: String = "",
)

@SuppressLint("MissingPermission")
internal class XiaohaBattery(context: Context, private val draw: (BmsReading?) -> Unit) {
    private val prefs = context.getSharedPreferences("xiaoha_battery", Context.MODE_PRIVATE)
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())
    private val mutableState = MutableStateFlow(XiaohaState(selected = prefs.getString("device", null)))
    val state = mutableState.asStateFlow()
    private var callback: ScanCallback? = null
    private val expiry = Runnable { refreshCard() }

    fun start() {
        if (callback != null) return
        val scanner = runCatching { adapter?.bluetoothLeScanner }.getOrNull()
        if (scanner == null) {
            mutableState.value = state.value.copy(message = "请先开启蓝牙并允许扫描")
            return
        }
        val next = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: return
                val parsed = xiaohaAdvertisement(name) ?: return
                main.post {
                    if (callback !== this) return@post
                    val reading = XiaohaReading(parsed.first, parsed.second, SystemClock.elapsedRealtime())
                    val updated = (listOf(reading) + state.value.readings.filterNot { it.identity == reading.identity }).take(20)
                    mutableState.value = state.value.copy(readings = updated)
                    refreshCard()
                }
            }

            override fun onScanFailed(errorCode: Int) {
                main.post {
                    if (callback === this) {
                        stop()
                        mutableState.value = state.value.copy(message = "小哈扫描失败（$errorCode）")
                    }
                }
            }
        }
        callback = next
        mutableState.value = state.value.copy(scanning = true, readings = emptyList(), message = "等待小哈电量广播")
        if (runCatching { scanner.startScan(next) }.isFailure) {
            stop()
            mutableState.value = state.value.copy(message = "无法扫描，请检查蓝牙权限")
        }
    }

    fun select(identity: String) {
        if (state.value.readings.none { it.identity == identity }) return
        prefs.edit().putString("device", identity).apply()
        mutableState.value = state.value.copy(selected = identity)
        refreshCard()
    }

    fun stop(clearResults: Boolean = true) {
        val current = callback
        callback = null
        if (current != null) runCatching { adapter?.bluetoothLeScanner?.stopScan(current) }
        main.removeCallbacks(expiry)
        mutableState.value = state.value.copy(scanning = false, readings = if (clearResults) emptyList() else state.value.readings, message = "")
        draw(null)
    }

    private fun refreshCard() {
        main.removeCallbacks(expiry)
        val selected = state.value.selected
        val reading = state.value.readings.firstOrNull { it.identity == selected }
        val remaining = (reading?.at ?: -STALE_MS) + STALE_MS - SystemClock.elapsedRealtime()
        if (state.value.scanning && reading != null && remaining > 0) {
            draw(BmsReading(reading.percent, null, null, null, null))
            main.postDelayed(expiry, remaining)
        } else draw(null)
    }

    private companion object { const val STALE_MS = 5_000L }
}

private val xiaohaPattern = Regex("^(HBB[0-9]+)SOC([0-9]{3})$", RegexOption.IGNORE_CASE)

internal fun xiaohaAdvertisement(name: String): Pair<String, Int>? {
    val match = xiaohaPattern.matchEntire(name.trim()) ?: return null
    val value = match.groupValues[2].toInt()
    return if (value <= 100) match.groupValues[1].uppercase() to value else null
}
