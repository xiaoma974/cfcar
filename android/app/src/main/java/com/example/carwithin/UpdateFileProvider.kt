package com.example.carwithin

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

class UpdateFileProvider : FileProvider()

internal object AndroidUpdateInstaller {
    private const val MAX_APK_BYTES = 200L * 1024 * 1024
    private const val CACHE_LIFETIME_MS = 24L * 60 * 60 * 1000

    suspend fun download(
        context: Context, update: AndroidUpdates.Update, forInstall: Boolean, progress: suspend (Int) -> Unit,
    ): File =
        withContext(Dispatchers.IO) {
            check(update.size in 1..MAX_APK_BYTES) { "更新文件大小超出限制" }
            val directory = File(context.cacheDir, "updates")
            check(directory.isDirectory || directory.mkdirs()) { "无法创建更新目录" }
            val cutoff = System.currentTimeMillis() - CACHE_LIFETIME_MS
            directory.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }

            val temporary = File.createTempFile("carwithin-update-", ".apk", context.cacheDir)
            try {
                val connection = URL(update.download).openConnection() as HttpsURLConnection
                try {
                    connection.connectTimeout = 12_000
                    connection.readTimeout = 15_000
                    connection.setRequestProperty("Accept-Encoding", "identity")
                    check(connection.responseCode == 200) { "GitHub 下载失败（HTTP ${connection.responseCode}）" }
                    val length = connection.contentLengthLong
                    check(length < 0 || length == update.size) { "APK 下载大小与更新信息不一致" }
                    val digest = MessageDigest.getInstance("SHA-256")
                    var total = 0L
                    var reported = 0
                    connection.inputStream.use { input ->
                        temporary.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                check(total <= update.size) { "APK 下载大小与更新信息不一致" }
                                output.write(buffer, 0, count)
                                digest.update(buffer, 0, count)
                                val percent = (100 * total / update.size).toInt()
                                if (percent != reported) {
                                    reported = percent
                                    progress(percent)
                                }
                            }
                        }
                    }
                    check(total == update.size) { "APK 下载不完整，请重试" }
                    val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
                    check(sha256.equals(update.sha256, ignoreCase = true)) { "APK 的 SHA-256 校验失败，请重试" }
                } finally {
                    connection.disconnect()
                }
                coroutineContext.ensureActive()
                verifyPackage(context, update, temporary, forInstall)
                coroutineContext.ensureActive()
                val target = File(directory, temporary.name)
                check(temporary.renameTo(target)) { "无法保存已校验的更新文件" }
                target
            } finally {
                temporary.delete()
            }
        }

    @Suppress("DEPRECATION")
    private fun verifyPackage(context: Context, update: AndroidUpdates.Update, file: File, forInstall: Boolean) {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val archive = manager.getPackageArchiveInfo(file.absolutePath, flags) ?: error("无法读取 APK 信息")
        val installed = manager.getPackageInfo(context.packageName, flags)
        check(archive.packageName == installed.packageName) { "APK 包名与当前应用不一致" }
        fun version(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
            else info.versionCode.toLong()
        val incoming = version(archive)
        check((!forInstall || incoming > version(installed)) && incoming == update.build.toLong() && archive.versionName == update.version) {
            "APK 版本与更新信息不一致，或当前应用已升级"
        }
        fun signers(info: PackageInfo) = (if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners
            else info.signatures).orEmpty().toSet()
        val current = signers(installed)
        check(current.isNotEmpty() && current == signers(archive)) { "APK 签名与当前安装的 CarWithin 不一致" }
    }

    fun launch(context: Context, file: File) {
        check(file.isFile) { "更新文件已被清理，请重新下载" }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        context.startActivity(Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    fun share(context: Context, file: File) {
        check(file.isFile) { "更新文件已被清理，请重新下载" }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
            .setType("application/vnd.android.package-archive")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "分享 APK"))
    }
}
