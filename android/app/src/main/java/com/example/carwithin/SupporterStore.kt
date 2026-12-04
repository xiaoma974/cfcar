package com.example.carwithin

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

internal enum class SupportColor { STANDARD, GREEN, BLUE, PURPLE, GOLD }
internal data class Supporter(val id: String, val name: String, val color: SupportColor)
internal data class SupportContributor(val name: String, val contribution: String, val github: String? = null)
internal data class SupporterDirectory(
    val revision: Long,
    val updatedAt: String,
    val people: List<Supporter>,
    val contributors: List<SupportContributor>,
)

internal val appContributors = listOf(
    SupportContributor("yiquchangge1", "极核 SE+ 5/5.5 寸适配", "yiquchangge1"),
    SupportContributor("武汉", "极核 AE2 Pro 5 寸适配", "yuliang-shuji"),
    SupportContributor("Boos4721", "多品牌 BMS、卡片布局、电岭只读与小哈广播电量", "Boos4721"),
    SupportContributor("扫毒单位", "春风 5/6.2 寸适配", "SDDW007"),
    SupportContributor("ranchen-love", "春风 5 寸协商、断线恢复与自动启动", "ranchen-love"),
    SupportContributor("飞扬大大", "极核 AE4i Pro+ 6.2 寸适配与实车测试", "F31C-73BD"),
    SupportContributor("ZaNgVVB", "九号 4.3 寸蓝牙配对与自动唤醒适配", "ZaNgVVB"),
    SupportContributor("Margele", "九号本机车辆配对与自动导航的原始实现", "Margele"),
    SupportContributor("chang797", "九号 4.3 寸心跳校验与失联停发", "chang797"),
    SupportContributor("idkdnsnsjs", "自定义 CarPlay 显示区域", "idkdnsnsjs"),
    SupportContributor("windinvade", "张雪 500RR 25／26 款实验预设", "windinvade"),
    SupportContributor("ajian862813451", "ANT BMS 容量显示与极核实车测试", "ajian862813451"),
    SupportContributor("yin8086", "本田 NS150LA 适配与实车测试", "yin8086"),
    SupportContributor("gan-jibamao", "本田 NS125LA iOS 适配与实车测试", "gan-jibamao"),
    SupportContributor("zs1211", "本田 NS125LA 协议资料", "zs1211"),
    SupportContributor("DavidPisces", "画中画关闭后重开与恢复修复", "DavidPisces"),
    SupportContributor("圖圖🚗📱", "首驱仪表适配与实车测试"),
)

internal class SupporterStore(context: Context) {
    private val assets = context.applicationContext.assets
    private val cache = AtomicFile(File(context.filesDir, "supporters.json"))

    suspend fun local(): SupporterDirectory? = withContext(Dispatchers.IO) { latestLocal() }

    suspend fun refresh(): SupporterDirectory? = withContext(Dispatchers.IO) {
        val bytes = runCatching { download() }.getOrNull() ?: return@withContext null
        val next = decode(bytes) ?: return@withContext null
        synchronized(cacheLock) {
            if (next.revision <= (latestLocal()?.revision ?: 0L)) return@synchronized null
            runCatching {
                val stream = cache.startWrite()
                try {
                    stream.write(bytes)
                    cache.finishWrite(stream)
                } catch (failure: Exception) {
                    cache.failWrite(stream)
                    throw failure
                }
            }
            next
        }
    }

    private fun latestLocal(): SupporterDirectory? = synchronized(cacheLock) {
        val bundled = runCatching { assets.open("supporters.json").use { decode(it.readBytes()) } }.getOrNull()
        val saved = runCatching { decode(cache.readFully()) }.getOrNull()
        listOfNotNull(bundled, saved).maxByOrNull { it.revision }
    }

    private fun download(): ByteArray {
        val request = URL("https://raw.githubusercontent.com/xmz28/support/main/supporters.json")
            .openConnection() as HttpURLConnection
        try {
            request.connectTimeout = 10_000
            request.readTimeout = 10_000
            request.instanceFollowRedirects = false
            request.setRequestProperty("Accept", "application/json")
            check(request.responseCode == HttpURLConnection.HTTP_OK)
            return request.inputStream.use { input ->
                val result = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(result.size() + count <= MAX_BYTES)
                    result.write(buffer, 0, count)
                }
                result.toByteArray()
            }
        } finally {
            request.disconnect()
        }
    }

    private fun decode(bytes: ByteArray): SupporterDirectory? = runCatching {
        require(bytes.size <= MAX_BYTES)
        val json = JSONObject(bytes.toString(Charsets.UTF_8))
        require(json.get("schema_version") == 2)
        val revision = json.get("revision")
        require(revision is Int || revision is Long)
        val number = (revision as Number).toLong()
        val date = json.get("updated_at") as String
        require(number > 0 && DATE.matches(date))
        val entries = json.getJSONArray("supporters")
        require(entries.length() <= 5000)
        val ids = mutableSetOf<String>()
        val people = List(entries.length()) { index ->
            val entry = entries.getJSONObject(index)
            val id = entry.get("id") as String
            val name = entry.get("name") as String
            val color = entry.get("color") as String
            require(id.isNotBlank() && ids.add(id) && name.isNotBlank() && name.codePointCount(0, name.length) <= 120)
            Supporter(id, name, SupportColor.entries.first { it.name.lowercase() == color })
        }
        val contributors = if (json.has("contributors")) {
            val entries = json.getJSONArray("contributors")
            require(entries.length() <= 1000)
            List(entries.length()) { index ->
                val entry = entries.getJSONObject(index)
                val name = entry.get("name") as String
                val contribution = entry.get("contribution") as String
                require(name.isNotBlank() && name.length <= 120 && contribution.isNotBlank() && contribution.length <= 500)
                val login = if (entry.isNull("github")) null else entry.get("github") as String
                SupportContributor(name, contribution, login?.takeIf(GITHUB_LOGIN::matches))
            }
        } else emptyList()
        SupporterDirectory(number, date, people, contributors)
    }.getOrNull()

    private companion object {
        const val MAX_BYTES = 1_048_576
        val DATE = Regex("""\d{4}-\d{2}-\d{2}""")
        val GITHUB_LOGIN = Regex("[A-Za-z0-9-]{1,39}")
        val cacheLock = Any()
    }
}
