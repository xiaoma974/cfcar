package com.example.carwithin

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager

// Host entry points adapted from contributions #118 and #92.
internal enum class LocalCarLifeHost(val title: String, private val packageName: String) {
    OPPO("OPPO Car+", "com.oplus.ocar"),
    XIAOMI("小米 CarWith", "com.miui.carlink"),
    VIVO_JOVI("vivo Jovi InCar", "com.vivo.carlauncher"),
    BAIDU_CARLIFE("百度 CarLife+", "com.baidu.carlife");

    fun launch(activity: Activity, log: (String) -> Unit) {
        fun open(intent: Intent?) = intent != null && runCatching { activity.startActivity(intent) }.isSuccess
        fun action(name: String) = open(Intent(name).setPackage(packageName))
        fun component(name: String) = open(Intent().setComponent(ComponentName(packageName, name)))
        fun menu() = open(activity.packageManager.getLaunchIntentForPackage(packageName))

        when (this) {
            OPPO -> {
                if (component("com.oplus.ocar.CarlifeActivity")) return
                if (menu()) log("已打开 OPPO Car+，请进入 CarLife 连接界面")
                else log("请手动打开 OPPO Car+ 的 CarLife 连接界面")
            }
            XIAOMI -> {
                if (action("miui.intent.action.UCAR_CONNECT_SETTINGS") || menu()) {
                    log("已打开小米 CarWith，请连接蓝牙设备并进入百度 CarLife 无线连接")
                } else log("请手动打开小米 CarWith 的百度 CarLife 无线连接")
            }
            VIVO_JOVI -> {
                val opened = action("vivo.carlauncher.intent.action.CARLIFE_WLAN") ||
                    component("com.vivo.connectguide.activity.connect.CarLifeWlanConnectActivity") ||
                    action("vivo.carlauncher.intent.action.WIRELESS_CONNECT_GUIDE")
                if (opened) log("已打开 vivo Jovi InCar，请连接蓝牙设备并点击「开始连接」")
                else log("请在 vivo 智能车载中手动打开无线连接")
            }
            BAIDU_CARLIFE -> {
                if (component("com.baidu.carlife.CarlifeActivity") || menu()) {
                    log("已打开百度 CarLife+，等待本机连接")
                } else log("请手动打开百度 CarLife+，再返回 CarWithin")
            }
        }
    }

    companion object {
        @Suppress("DEPRECATION")
        fun installed(activity: Activity): List<LocalCarLifeHost> = installed { name ->
            try {
                activity.packageManager.getPackageInfo(name, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }

        fun installed(hasPackage: (String) -> Boolean): List<LocalCarLifeHost> = entries.filter {
            hasPackage(it.packageName) && (it != VIVO_JOVI || hasPackage("com.baidu.carlife.vivo"))
        }

        fun resolve(preferred: LocalCarLifeHost?, available: List<LocalCarLifeHost>): LocalCarLifeHost? =
            preferred?.takeIf { it in available } ?: available.firstOrNull()
    }
}
