package com.example.carwithin

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun UpdateInstallDialog(update: AndroidUpdates.Update, install: Boolean, resumed: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var attempt by remember(update) { mutableStateOf(1) }
    var progress by remember(update) { mutableStateOf(0) }
    var file by remember(update) { mutableStateOf<File?>(null) }
    var error by remember(update) { mutableStateOf<String?>(null) }
    var installRequested by remember(update) { mutableStateOf(false) }
    var waitingForPermission by remember(update) { mutableStateOf(false) }
    var saving by remember(update) { mutableStateOf(false) }
    var saved by remember(update) { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
        val verified = file
        if (uri != null && verified != null) scope.launch {
            saving = true
            error = null
            saved = false
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri)) { "无法打开保存位置" }.use { output ->
                        verified.inputStream().use { it.copyTo(output) }
                    }
                }
                saved = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "无法保存 APK"
            } finally {
                saving = false
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        waitingForPermission = false
        if (context.packageManager.canRequestPackageInstalls()) installRequested = true
        else error = "请允许 CarWithin 安装应用，然后重试。已下载的 APK 可以继续使用。"
    }

    LaunchedEffect(update, attempt) {
        progress = 0
        error = null
        try {
            file = AndroidUpdateInstaller.download(context.applicationContext, update, install) { percent ->
                withContext(Dispatchers.Main.immediate) { progress = percent }
            }
            installRequested = install
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "无法下载更新，请重试"
        }
    }

    LaunchedEffect(resumed, installRequested) {
        val verified = file ?: return@LaunchedEffect
        if (!resumed || !installRequested) return@LaunchedEffect
        installRequested = false
        error = null
        when {
            !verified.isFile -> {
                file = null
                error = "更新文件已被清理，请重新下载。"
            }
            !context.packageManager.canRequestPackageInstalls() -> {
                waitingForPermission = true
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", context.packageName, null))
                if (runCatching { permission.launch(intent) }.isFailure) {
                    waitingForPermission = false
                    error = "无法打开安装权限设置，请在系统设置中允许 CarWithin 安装应用。"
                }
            }
            else -> {
                try {
                    AndroidUpdateInstaller.launch(context, verified)
                    close()
                } catch (failure: Exception) {
                    error = failure.message ?: "无法打开系统安装器，请重试。"
                }
            }
        }
    }

    val downloading = file == null && error == null
    AlertDialog(
        onDismissRequest = { if (!saving) close() },
        title = { Text(if (downloading || !install) "下载 APK" else "安装更新") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Android ${update.version}（${update.build}）")
                if (downloading) {
                    LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                    Text(if (progress == 100) "正在校验 APK…" else "已下载 $progress%")
                } else {
                    Text(error ?: when {
                        waitingForPermission -> "请在系统设置中允许 CarWithin 安装应用。"
                        saving -> "正在保存 APK…"
                        saved -> "APK 已保存。"
                        install -> "APK 已校验，安装需在系统界面确认。"
                        else -> "APK 已校验，可以保存或分享。"
                    })
                }
            }
        },
        confirmButton = {
            if (!downloading && !waitingForPermission) {
                when {
                    file == null -> TextButton(onClick = { attempt++ }) { Text("重新下载") }
                    install -> TextButton(onClick = { installRequested = true }) { Text("继续安装") }
                    else -> TextButton(enabled = !saving, onClick = { save.launch(update.download.substringAfterLast('/')) }) { Text("保存 APK") }
                }
            }
        },
        dismissButton = {
            if (!install && file != null) TextButton(enabled = !saving, onClick = {
                runCatching { AndroidUpdateInstaller.share(context, checkNotNull(file)) }
                    .onFailure { error = it.message ?: "无法分享 APK" }
            }) { Text("分享") }
            TextButton(enabled = !saving, onClick = close) { Text(if (downloading) "取消下载" else "关闭") }
        },
    )
}
