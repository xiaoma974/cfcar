package com.example.carwithin

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun BatteryOverlay(frame: BatteryCardFrame, modifier: Modifier = Modifier) {
    if (!frame.visible) return
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    Canvas(modifier.semantics {
        contentDescription = frame.reading?.let { reading ->
            frame.name + " " + frame.config.fieldsFor(reading).joinToString("，") { "${it.title} ${it.value(reading)}" }
        } ?: "${frame.name}未同步"
    }) {
        drawIntoCanvas { drawBatteryCard(it.nativeCanvas, paint, frame, 0f, 0f, size.width, size.height) }
    }
}

@Composable
internal fun BatteryCardSettings(config: BatteryCardConfig, live: BmsReading?, update: (BatteryCardConfig) -> Unit) {
    val latest by rememberUpdatedState(config)
    val save by rememberUpdatedState(update)
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("显示电池卡片", Modifier.weight(1f))
            Switch(checked = config.enabled, onCheckedChange = { update(config.copy(enabled = it)) })
        }
        if (!config.enabled) return@Column
        Text(if (live == null) "样例预览 · 拖动调整位置" else "实时预览 · 拖动调整位置",
            style = MaterialTheme.typography.bodySmall)
        val sample = live ?: BmsReading(78, 76.32, -6.5, 27.4, 35.0,
            cells = listOf(3.816, 3.807), temperature = 31.0)
        BatteryOverlay(BatteryCardFrame(config, sample, "BMS"), Modifier.fillMaxWidth().aspectRatio(1.9f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .pointerInput(Unit) {
                var x = 0f
                var y = 0f
                detectDragGestures(onDragStart = {
                    val current = latest
                    x = current.anchorX ?: if (current.position < 2) 1f else 0f
                    y = current.anchorY ?: if (current.position % 2 == 0) 0f else 1f
                }) { change, movement ->
                    change.consume()
                    x = (x + 1.6f * movement.x / size.width).coerceIn(0f, 1f)
                    y = (y + 1.3f * movement.y / size.height).coerceIn(0f, 1f)
                    save(latest.copy(anchorX = x, anchorY = y))
                }
            })
        CardOption("显示模式", listOf("自动推荐", "自定义"), if (config.automatic) 0 else 1) {
            update(config.copy(automatic = it == 0))
        }
        CardOption("应用场景", BatteryScene.entries.map { it.title }, -1) {
            update(config.copy(automatic = false, fields = BatteryScene.entries[it].fields, prominent = true))
        }
        CardOption("卡片样式", listOf("经典两行", "大字卡片"), if (config.prominent) 1 else 0) {
            update(config.copy(prominent = it == 1))
        }
        CardOption("大小", listOf("小", "中", "大"), config.size) { update(config.copy(size = it)) }
        CardOption("位置", listOf("右上角", "右下角", "左上角", "左下角"),
            if (config.anchorX != null && config.anchorY != null) -1 else config.position,
            empty = "自定义") { update(config.copy(position = it, anchorX = null, anchorY = null)) }
        CardOption("背景", listOf("轻透", "标准", "不透明"), config.background) { update(config.copy(background = it)) }
        CardOption("失联时", listOf("紧凑提示", "隐藏卡片", "连接状态"), config.loss) { update(config.copy(loss = it)) }
        if (!config.automatic) {
            Text("显示项目", style = MaterialTheme.typography.titleSmall)
            val fields = config.fields
            (fields + BatteryField.entries.filterNot(fields::contains)).forEach { field ->
                val index = fields.indexOf(field)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = index >= 0, enabled = index < 0 || fields.size > 1,
                        onCheckedChange = { enabled ->
                            update(config.copy(fields = if (enabled) fields + field else fields - field))
                        })
                    Text(field.title, Modifier.weight(1f))
                    if (index >= 0) {
                        TextButton(enabled = index > 0, onClick = {
                            val ordered = fields.toMutableList()
                            ordered.removeAt(index)
                            ordered.add(index - 1, field)
                            update(config.copy(fields = ordered))
                        }) { Text("上移") }
                    }
                }
            }
        }
    }
}

@Composable
private fun CardOption(title: String, values: List<String>, selected: Int, empty: String = "选择",
                       set: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        Box {
            TextButton(onClick = { open = true }) { Text(values.getOrNull(selected) ?: empty) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                values.forEachIndexed { i, value ->
                    DropdownMenuItem(text = { Text(if (i == selected) "$value ✓" else value) },
                        onClick = { open = false; set(i) })
                }
            }
        }
    }
}


@Composable
internal fun BatteryRideSettings(history: BatteryRideHistory, id: String?, device: String?, vehicle: String) {
    val current by history.active.collectAsState()
    val records by history.records.collectAsState()
    var selected by remember { mutableStateOf<Long?>(null) }
    var deleting by remember { mutableStateOf<Long?>(null) }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            if (current != null) history.stop()
            else if (id != null && device != null) history.start(id, device, vehicle)
        }, enabled = current != null || id != null, modifier = Modifier.fillMaxWidth()) {
            Text(if (current != null) "结束记录" else "开始记录")
        }
        if (id == null && current == null) Text("连接保护板或电量计后可记录。", style = MaterialTheme.typography.bodySmall)
        current?.let { RideSummary(it) }
        records.filterNot { it.start == current?.start }.forEach { ride ->
            val timestamp = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                .format(java.util.Date(ride.start))
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { selected = if (selected == ride.start) null else ride.start },
                    modifier = Modifier.weight(1f)) {
                    Text("${ride.vehicle.ifBlank { ride.device }} · $timestamp")
                }
                Text(if (ride.finished) "已结束" else "已保存片段", style = MaterialTheme.typography.bodySmall)
            }
            if (ride.start == selected) {
                RideSummary(ride)
                TextButton(onClick = { deleting = ride.start }) { Text("删除记录") }
            }
        }
    }
    deleting?.let { key ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除这条骑行记录？") },
            confirmButton = { TextButton(onClick = { history.delete(key); deleting = null; selected = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
    }
}

@Composable
private fun RideSummary(ride: BatteryRide) {
    val minutes = ride.duration / 60000
    val seconds = ride.duration / 1000 % 60
    val coverage = if (ride.duration == 0L) 0 else (100 * ride.covered / ride.duration).coerceIn(0, 100)
    Text("${ride.device} · ${minutes}分${seconds}秒 · 数据覆盖 $coverage%")
    ride.firstCharge?.let { Text("电量  $it% → ${ride.charge}%") }
    val peaks = listOfNotNull(
        ride.peakAmps?.let { String.format(java.util.Locale.ROOT, "峰值 %.1f A", it) },
        ride.peakWatts?.let { String.format(java.util.Locale.ROOT, "%.0f W", it) },
        ride.maxTemperature?.let { String.format(java.util.Locale.ROOT, "最高 %.0f °C", it) },
        ride.maxDelta?.let { String.format(java.util.Locale.ROOT, "最大压差 %.0f mV", it * 1000) },
    )
    if (peaks.isNotEmpty()) Text(peaks.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
    val low = ride.low ?: return
    val high = ride.high ?: return
    Text(String.format(java.util.Locale.ROOT, "总压  %.2f–%.2f V", low, high))
    if (ride.points.isEmpty()) return
    val line = MaterialTheme.colorScheme.primary
    val background = MaterialTheme.colorScheme.surfaceVariant
    Canvas(Modifier.fillMaxWidth().height(112.dp).background(background).padding(8.dp)) {
        val start = ride.points.first().second
        val span = (ride.points.last().second - start).coerceAtLeast(1)
        val range = (high - low).coerceAtLeast(0.25)
        fun coordinate(point: BatteryVoltage, voltage: Double) = androidx.compose.ui.geometry.Offset(
            if (ride.points.size == 1) size.width / 2 else (point.second - start) * size.width / span,
            (0.5f + ((low + high) / 2 - voltage).toFloat() / range.toFloat()) * size.height)
        var previous: androidx.compose.ui.geometry.Offset? = null
        ride.points.forEach { point ->
            val next = coordinate(point, point.latest)
            drawLine(line.copy(alpha = 0.4f), coordinate(point, point.low), coordinate(point, point.high), 3.dp.toPx())
            if (!point.gap) previous?.let { drawLine(line, it, next, 1.5.dp.toPx()) }
            drawCircle(line, 1.6.dp.toPx(), next)
            previous = next
        }
    }
}

