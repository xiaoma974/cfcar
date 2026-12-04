package com.example.carwithin

import android.Manifest
import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.util.Rational
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.remember
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.carwithin.ui.theme.CarWithinTheme
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as UiColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Keep supported brands and their presets in the order used by the iOS output menu.
private val instrumentBrands = listOf(
    "九号" to listOf(InstrumentModel.NINEBOT_JPEG, InstrumentModel.NINEBOT_FIVE, InstrumentModel.NINEBOT_SEVEN),
    "台铃" to listOf(InstrumentModel.TAILING),
    "极核" to listOf(InstrumentModel.ZEEHO, InstrumentModel.ZEEHO_AE5I, InstrumentModel.ZEEHO_SEPLUS, InstrumentModel.ZEEHO_AE2, InstrumentModel.ZEEHO_AE4I),
    "首驱" to listOf(InstrumentModel.SHOUQU_43, InstrumentModel.SHOUQU_FIVE, InstrumentModel.SHOUQU_62),
    "凯越" to listOf(InstrumentModel.KOVE_625X, InstrumentModel.KOVE_450RR_MAN_ISLAND_2),
    "摩托莫里尼" to listOf(InstrumentModel.MORINI_XCAPE_1200),
)

class MainActivity : ComponentActivity() {
    private var projection by mutableStateOf<ProjectionService?>(null)
    private var wifiPermissionDenied by mutableStateOf(false)
    private var bound = false
    private var resumed by mutableStateOf(false)
    private var floatingPreview by mutableStateOf(false)

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        floatingPreview = isInPictureInPictureMode
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            projection = (binder as ProjectionService.LocalBinder).service
        }

        override fun onServiceDisconnected(name: ComponentName) {
            projection = null
        }
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasWifiPermission()) {
            wifiPermissionDenied = false
            projection?.scan()
        } else {
            projection?.record("请授予附近 Wi-Fi 设备或精确位置权限，然后重新扫描")
            wifiPermissionDenied = true
        }
    }
    private val instrumentHotspotPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            projection?.state?.value?.model?.isShouqu == true) {
            projection?.connectInstrumentAp()
        }
    }
    private var pendingVehicleScan = false
    private var scanGattBattery = false
    private fun startBatteryScan(gatt: Boolean) {
        val service = projection ?: return
        if (gatt) {
            service.xiaoha.stop()
            service.bms.start()
        } else {
            service.bms.stopScan()
            service.bms.disconnect()
            service.xiaoha.start()
        }
    }
    private val batteryPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (NinebotVehicleBle.permissions(true).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            startBatteryScan(scanGattBattery)
        }
    }

    private fun requestBatteryScan(gatt: Boolean) {
        scanGattBattery = gatt
        val missing = NinebotVehicleBle.permissions(true).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) startBatteryScan(gatt) else batteryPermissions.launch(missing.toTypedArray())
    }
    private var pendingVehiclePair: NinebotVehicle? = null
    private val vehiclePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val scan = pendingVehicleScan
        val pair = pendingVehiclePair
        pendingVehicleScan = false
        pendingVehiclePair = null
        if (NinebotVehicleBle.permissions(scan).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            if (scan) projection?.vehicleBle?.scan()
            else if (pair != null) projection?.vehicleBle?.pair(pair)
        } else {
            projection?.record("请在应用权限中允许九号车辆蓝牙访问")
            android.widget.Toast.makeText(this, "请允许九号车辆蓝牙权限", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestVehicleAccess(vehicle: NinebotVehicle? = null) {
        val scan = vehicle == null
        val missing = NinebotVehicleBle.permissions(scan).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            if (vehicle == null) projection?.vehicleBle?.scan() else projection?.vehicleBle?.pair(vehicle)
        } else {
            pendingVehicleScan = scan
            pendingVehiclePair = vehicle
            vehiclePermissions.launch(missing.toTypedArray())
        }
    }

    private val hostPreferences by lazy { getPreferences(MODE_PRIVATE) }
    private var preferredHost by mutableStateOf<LocalCarLifeHost?>(null)
    private var installedHosts by mutableStateOf(emptyList<LocalCarLifeHost>())
    private val selectedHost: LocalCarLifeHost?
        get() = LocalCarLifeHost.resolve(preferredHost, installedHosts)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val savedHost = hostPreferences.getString("carlife_host", null)
        preferredHost = LocalCarLifeHost.entries.firstOrNull { it.name == savedHost }
        bound = bindService(Intent(this, ProjectionService::class.java), connection, Context.BIND_AUTO_CREATE)
        setContent { CarWithinTheme { Interface() } }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        installedHosts = LocalCarLifeHost.installed(this)
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    private enum class Page { HOME, SETTINGS, OUTPUT, VEHICLES, VEHICLE_NAME, BATTERY, SOUND, ABOUT, HISTORY, DIAGNOSTICS, COFFEE, THANKS, SUPPORT_INFO, FULLSCREEN }

    @Composable
    private fun Interface() {
        var page by rememberSaveable { mutableStateOf(Page.HOME) }
        var outputParent by rememberSaveable { mutableStateOf(Page.HOME) }
        var coffeeFromSettings by rememberSaveable { mutableStateOf(false) }
        var supportRoot by rememberSaveable { mutableStateOf(Page.COFFEE) }
        fun showOutput(parent: Page) {
            outputParent = parent
            page = Page.OUTPUT
        }
        fun depth(destination: Page) = when (destination) {
            Page.HOME -> 0
            Page.OUTPUT -> if (outputParent == Page.SETTINGS) 2 else 1
            Page.SETTINGS, Page.FULLSCREEN -> 1
            Page.ABOUT, Page.DIAGNOSTICS, Page.VEHICLES, Page.VEHICLE_NAME, Page.BATTERY, Page.SOUND -> 2
            Page.COFFEE, Page.THANKS -> (if (supportRoot == Page.THANKS) 3 else 2) + if (destination == supportRoot) 0 else 1
            Page.HISTORY -> 3
            Page.SUPPORT_INFO -> if (supportRoot == Page.COFFEE) 3 else 5
        }
        var checking by remember { mutableStateOf(false) }
        var result by remember { mutableStateOf<UpdateResult?>(null) }
        var releaseDetails by remember { mutableStateOf<AndroidReleaseDetails?>(null) }
        var downloadingUpdate by remember { mutableStateOf<Pair<AndroidUpdates.Update, Boolean>?>(null) }
        var loadingRelease by remember { mutableStateOf<AndroidUpdates.Release?>(null) }
        var releaseError by remember { mutableStateOf<String?>(null) }
        val service = projection
        val state = service?.state?.collectAsState()?.value ?: ProjectionState()
        val pageState = rememberSaveableStateHolder()
        val idle = service != null && !state.carLifeRunning && !state.outputRunning && !state.connecting
        fun check(manual: Boolean) {
            if (checking || downloadingUpdate != null || loadingRelease != null) return
            val currentSession = projection?.state?.value
            if (currentSession?.let { it.carLifeRunning || it.outputRunning || it.connecting } == true) {
                if (manual) result = UpdateResult("请先停止投屏", "结束连接或投屏后再检查更新。")
                return
            }
            checking = true
            lifecycleScope.launch {
                try {
                    val update = AndroidUpdates.inspect()
                    AndroidUpdates.markChecked(this@MainActivity)
                    val current = projection?.state?.value
                    val stillIdle = current != null && !current.carLifeRunning && !current.outputRunning && !current.connecting
                    if (manual || (resumed && stillIdle && page == Page.HOME &&
                            releaseDetails == null && result == null && update != null &&
                            update.build > BuildConfig.VERSION_CODE && update.minSdk <= Build.VERSION.SDK_INT &&
                            !AndroidUpdates.isIgnored(this@MainActivity, update.build))) {
                        if (update == null) result = UpdateResult("尚无 Android 发布", "公开发布后，可在这里查看版本与下载入口。")
                        else {
                            releaseError = null
                            releaseDetails = AndroidReleaseDetails(update.release, update, automatic = !manual)
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    AndroidUpdates.markChecked(this@MainActivity)
                    if (manual) result = UpdateResult("检查更新失败", failure.message ?: "请稍后重试")
                } finally {
                    checking = false
                }
            }
        }
        val canAutoCheck = resumed && idle && !checking && downloadingUpdate == null &&
            releaseDetails == null && result == null && page == Page.HOME
        LaunchedEffect(canAutoCheck) {
            if (!canAutoCheck) return@LaunchedEffect
            delay(2_000)
            while (true) {
                if (AndroidUpdates.isDue(this@MainActivity)) check(false)
                delay(60_000)
            }
        }
        LaunchedEffect(Unit) {
            if (BuildConfig.DEBUG && intent.getBooleanExtra("show_update_preview", false)) {
                intent.removeExtra("show_update_preview")
                val release = AndroidUpdates.Release("android-v1.0.8", "CarWithin Android 1.0.8",
                    "此弹窗用于预览自动更新界面。", "", 14_000_000L, true)
                val update = AndroidUpdates.Update(release, "1.0.8", BuildConfig.VERSION_CODE + 1,
                    26, release.notes, "", 14_000_000L, "")
                releaseDetails = AndroidReleaseDetails(release, update, automatic = true, preview = true)
            }
        }
        fun back() {
            page = when (page) {
                Page.ABOUT, Page.DIAGNOSTICS, Page.VEHICLES, Page.VEHICLE_NAME, Page.BATTERY, Page.SOUND -> Page.SETTINGS
                Page.HISTORY -> Page.ABOUT
                Page.SUPPORT_INFO -> supportRoot
                Page.COFFEE, Page.THANKS -> if (page != supportRoot) supportRoot
                    else if (supportRoot == Page.THANKS) Page.ABOUT else Page.SETTINGS
                Page.OUTPUT -> outputParent
                else -> Page.HOME
            }
        }
        BackHandler(page != Page.HOME) { back() }
        if ((page == Page.FULLSCREEN || floatingPreview) && service != null) {
            Box(Modifier.fillMaxSize().background(UiColor(0xFF030819))) {
                Box(Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(state.width.toFloat() / state.height)) {
                    AndroidView(modifier = Modifier.fillMaxSize(), factory = { PreviewView(it, service) })
                    val card by service.batteryCard.frame.collectAsState()
                    BatteryOverlay(card, Modifier.fillMaxSize())
                }
                if (!floatingPreview) {
                    TextButton(onClick = { back() }, modifier = Modifier.align(Alignment.TopStart).statusBarsPadding()) {
                        Text("‹ 完成", color = UiColor.White)
                    }
                    if (state.carLifeRunning && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                        TextButton(onClick = {
                            openFloatingWindow(state)
                        }, modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding()) {
                            Text("悬浮窗", color = UiColor.White)
                        }
                    }
                }
            }
        } else {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                topBar = {
                    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                        .statusBarsPadding().heightIn(min = 58.dp).padding(horizontal = 16.dp)) {
                        val title = when (page) {
                            Page.HOME -> "CarWithin"
                            Page.SETTINGS -> "设置"
                            Page.OUTPUT -> "输出设置"
                            Page.VEHICLES -> "车辆配对"
                            Page.VEHICLE_NAME -> "车辆名称与按钮"
                            Page.BATTERY -> "电池与 BMS"
                            Page.SOUND -> "声音"
                            Page.ABOUT -> "关于"
                            Page.HISTORY -> "版本记录"
                            Page.DIAGNOSTICS -> "诊断与实验"
                            Page.COFFEE -> "请我喝杯咖啡"
                            Page.THANKS -> "赞赏与支持"
                            Page.SUPPORT_INFO -> "名单说明"
                            Page.FULLSCREEN -> "CarLife"
                        }
                        Text(title, modifier = Modifier.align(Alignment.Center).padding(horizontal = 56.dp),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (page != Page.HOME && page != Page.SETTINGS) {
                            NavigationButton(Icons.AutoMirrored.Outlined.ArrowBack, "返回",
                                Modifier.align(Alignment.CenterStart), onClick = ::back)
                        }
                        when (page) {
                            Page.HOME -> NavigationButton(Icons.Outlined.Settings, "设置",
                                Modifier.align(Alignment.CenterEnd)) { page = Page.SETTINGS }
                            Page.SETTINGS -> NavigationButton(Icons.Outlined.Check, "完成",
                                Modifier.align(Alignment.CenterEnd), primary = true, onClick = ::back)
                            Page.COFFEE, Page.THANKS -> NavigationButton(Icons.Outlined.Info, "名单说明",
                                Modifier.align(Alignment.CenterEnd)) { page = Page.SUPPORT_INFO }
                            else -> Unit
                        }
                    }
                },
            ) { padding ->
                AnimatedContent(
                    targetState = page,
                    modifier = Modifier.fillMaxSize().padding(padding).clipToBounds(),
                    transitionSpec = {
                        val direction = if (depth(targetState) >= depth(initialState)) 1 else -1
                        (slideInHorizontally(tween(250, easing = FastOutSlowInEasing)) { direction * it / 5 } +
                            fadeIn(tween(200))) togetherWith
                            (slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -direction * it / 7 } +
                                fadeOut(tween(140)))
                    },
                    label = "CarWithin page transition",
                ) { visiblePage ->
                    pageState.SaveableStateProvider(visiblePage.name) {
                        if (visiblePage == Page.COFFEE || visiblePage == Page.THANKS) {
                            SupportContent(
                                coffee = visiblePage == Page.COFFEE,
                                autoOpenAlipay = page == Page.COFFEE && visiblePage == page && coffeeFromSettings,
                            )
                            return@SaveableStateProvider
                        }
                        Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(22.dp),
                        ) {
                            when (visiblePage) {
                                Page.HOME -> {
                                    if (service == null) Text("正在启动投屏服务…")
                                    else Home(service, state, { showOutput(Page.HOME) }, { page = Page.FULLSCREEN }, visiblePage == page)
                                }
                                Page.OUTPUT -> if (service != null) Output(service, state)
                                Page.VEHICLES -> if (service != null) VehiclePairing(service, state)
                                Page.VEHICLE_NAME -> if (service != null) VehicleName(service, state)
                                Page.BATTERY -> if (service != null) BatterySettings(service)
                                Page.SOUND -> if (service != null) SoundSettings(service, state)
                                Page.SETTINGS -> {
                                    Group("连接与输出") {
                                        Setting(Icons.AutoMirrored.Outlined.List, Orange, "使用说明") {
                                            result = UpdateResult("使用说明",
                                                "1. 打开手机 Wi-Fi，让仪表进入投屏模式。\n\n" +
                                                    "2. 在「当前输出」选择局域网浏览器或仪表车型。使用仪表时，在输出设置中连接自己的仪表。\n\n" +
                                                    "3. 回首页启动本机 CarLife。浏览器模式下，把首页显示的地址在同一 Wi-Fi 的接收设备中打开。仪表可以用动态测试图检查。")
                                        }
                                        Rule()
                                        Setting(Icons.Outlined.Settings, Blue, "Wi-Fi 与网络") {
                                            open("", android.provider.Settings.ACTION_WIFI_SETTINGS)
                                        }
                                        Rule()
                                        if (service != null) ModelSelector(service, state)
                                        else Setting(Icons.Outlined.Share, Indigo, "当前输出", state.model.title, enabled = false)
                                        if (service != null && state.model.supportsVehicleBle) {
                                            val ble by service.vehicleBle.state.collectAsState()
                                            Rule()
                                            Setting(Icons.Outlined.Share, Blue, "车辆配对", ble.saved?.name ?: "未选车辆") {
                                                page = Page.VEHICLES
                                            }
                                        }
                                        Rule()
                                        Setting(Icons.Outlined.Build, Gray, "输出设置") { showOutput(Page.SETTINGS) }
                                    }
                                    Group("CarLife") {
                                        Box {
                                            var hostsExpanded by remember { mutableStateOf(false) }
                                            val hostLabel = if (preferredHost in installedHosts) selectedHost?.title
                                                else selectedHost?.let { "自动 · ${it.title}" } ?: "自动"
                                            Setting(Icons.Outlined.Build, Blue, "本机车联组件", hostLabel,
                                                enabled = !state.carLifeRunning, selector = true) { hostsExpanded = true }
                                            DropdownMenu(hostsExpanded, { hostsExpanded = false }) {
                                                (listOf(null) + installedHosts).forEach { host ->
                                                    DropdownMenuItem(text = { Text(host?.title ?: "自动") }, onClick = {
                                                        preferredHost = host
                                                        hostPreferences.edit().putString("carlife_host", host?.name).apply()
                                                        hostsExpanded = false
                                                    })
                                                }
                                            }
                                        }
                                        Rule()
                                        var expanded by remember { mutableStateOf(false) }
                                        Box {
                                            Setting(ImageVector.vectorResource(R.drawable.ic_frame_speed), Green, "画面", "${state.fps} FPS",
                                                enabled = idle, selector = true) { expanded = true }
                                            DropdownMenu(expanded, { expanded = false }) {
                                                carLifeFrameRates.forEach { fps ->
                                                    DropdownMenuItem(text = { Text("$fps FPS") }, onClick = {
                                                        service?.selectFps(fps)
                                                        expanded = false
                                                    })
                                                }
                                            }
                                        }
                                        Text("本机 CarLife 请求的帧率。九号 5 寸投屏最高 30 FPS，其他仪表使用各自的预设。",
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Rule()
                                        Setting(Icons.Outlined.PlayArrow, Orange, "声音",
                                            if (state.model == InstrumentModel.BROWSER && state.browserSound) "Wi-Fi 伴音" else "手机输出") { page = Page.SOUND }
                                        Rule()
                                        Setting(Icons.Outlined.Build, Blue, "车辆名称与按钮") { page = Page.VEHICLE_NAME }
                                    }
                                    Group("电池") {
                                        Setting(Icons.Outlined.CheckCircle, Green, "电池与 BMS") { page = Page.BATTERY }
                                    }
                                    Group("支持") {
                                        Setting(Icons.Outlined.FavoriteBorder, Red, "关注作者", "抖音", external = true) { open("https://v.douyin.com/x64M2NbYj0A/") }
                                        Rule()
                                        Setting(ImageVector.vectorResource(R.drawable.ic_support_coffee), Orange, "请我喝杯咖啡", "支付宝") {
                                            supportRoot = Page.COFFEE
                                            coffeeFromSettings = true
                                            page = Page.COFFEE
                                        }
                                        Rule()
                                        Setting(Icons.Outlined.Build, Indigo, "诊断与实验") { page = Page.DIAGNOSTICS }
                                        Rule()
                                        Setting(Icons.Outlined.Info, Blue, "关于", BuildConfig.VERSION_NAME) { page = Page.ABOUT }
                                    }
                                }
                                Page.ABOUT -> {
                                    Group {
                                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Image(painterResource(R.drawable.carwithin_ios_icon), null,
                                                Modifier.size(76.dp).clip(RoundedCornerShape(16.dp)))
                                            Text("CarWithin", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
                                            Text("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text("在 Android 手机上运行本机 CarLife，并把画面投送到兼容仪表。",
                                                modifier = Modifier.padding(top = 4.dp), textAlign = TextAlign.Center,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Group {
                                            Setting(Icons.Outlined.Share, Indigo, "GitHub 项目", external = true) { open(AndroidUpdates.REPO) }
                                            Rule()
                                            Setting(Icons.Outlined.Refresh, Blue, "检查更新", if (checking) "正在检查" else null,
                                                enabled = !checking, chevron = false) { check(true) }
                                            Rule()
                                            Setting(Icons.Outlined.DateRange, Purple, "版本记录", chevron = false) { page = Page.HISTORY }
                                            Rule()
                                            Setting(Icons.Outlined.FavoriteBorder, Orange, "赞赏与支持") {
                                                supportRoot = Page.THANKS
                                                coffeeFromSettings = false
                                                page = Page.THANKS
                                            }
                                        }
                                        Text("Copyright © 2026 xmz28", Modifier.padding(horizontal = 18.dp),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        TextButton(onClick = {
                                            val text = listOf("CarNine-NOTICE.txt", "KCP-LICENSE.txt").joinToString("\n\n") { file ->
                                                assets.open("licenses/$file").bufferedReader().use { it.readText() }
                                            }
                                            result = UpdateResult("第三方许可", text)
                                        }) { Text("第三方许可") }
                                    }
                                }
                                Page.HISTORY -> History { release ->
                                    releaseError = null
                                    releaseDetails = AndroidReleaseDetails(release)
                                }
                                Page.DIAGNOSTICS -> {
                                    Group("CarLife") {
                                        Setting(Icons.AutoMirrored.Outlined.ArrowForward, Blue, "仅连接 CarLife", enabled = !state.carLifeRunning && service != null) {
                                            service?.startCarLife()
                                        }
                                    }
                                    Group("连接日志") {
                                        if (state.logs.isEmpty()) Text("暂无日志", Modifier.padding(16.dp))
                                        else state.logs.forEach { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                                            style = MaterialTheme.typography.bodySmall) }
                                    }
                                }
                                Page.COFFEE, Page.THANKS -> Unit
                                Page.SUPPORT_INFO -> SupportInfo()
                                Page.FULLSCREEN -> Unit
                            }
                        }
                    }
                }
            }
        }
        result?.let { detail ->
            AlertDialog(
                onDismissRequest = { result = null },
                title = { Text(detail.title) },
                text = {
                    Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(detail.message)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { result = null }) { Text("完成") }
                },
            )
        }
        releaseDetails?.takeIf { downloadingUpdate == null }?.let { detail ->
            AndroidReleaseDetailsScreen(
                detail = detail,
                busy = loadingRelease == detail.release,
                error = releaseError,
                close = { releaseDetails = null },
                open = { if (!detail.preview) open(it) },
                download = {
                    fun begin(update: AndroidUpdates.Update) {
                        val install = detail.update != null && update.build > BuildConfig.VERSION_CODE &&
                            update.minSdk <= Build.VERSION.SDK_INT
                        downloadingUpdate = update to install
                    }
                    val known = detail.update
                    if (known != null && !detail.preview) begin(known)
                    else if (!detail.preview && loadingRelease == null) {
                        loadingRelease = detail.release
                        releaseError = null
                        lifecycleScope.launch {
                            try {
                                val update = AndroidUpdates.details(detail.release)
                                if (releaseDetails === detail) begin(update)
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                if (releaseDetails === detail) releaseError = failure.message ?: "无法验证发布信息"
                            } finally {
                                loadingRelease = null
                            }
                        }
                    }
                },
                snooze = {
                    if (!detail.preview) AndroidUpdates.snooze(this@MainActivity)
                    releaseDetails = null
                },
                ignore = {
                    if (!detail.preview) detail.update?.let { AndroidUpdates.ignore(this@MainActivity, it.build) }
                    releaseDetails = null
                },
            )
        }
        downloadingUpdate?.let { (update, install) ->
            UpdateInstallDialog(update, install, resumed) {
                downloadingUpdate = null
            }
        }
    }

    private data class UpdateResult(
        val title: String,
        val message: String,
    )

    @Composable
    private fun History(show: (AndroidUpdates.Release) -> Unit) {
        var items by remember { mutableStateOf<List<AndroidUpdates.Release>?>(null) }
        var failed by remember { mutableStateOf(false) }
        var attempt by remember { mutableStateOf(0) }
        LaunchedEffect(attempt) {
            failed = false
            try {
                items = AndroidUpdates.history()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            }
        }
        Group {
            when {
                failed -> Setting(Icons.Outlined.Refresh, Blue, "加载失败 · 重试") { attempt++ }
                items == null -> Text("正在读取 Android 发布…", Modifier.padding(16.dp))
                items.orEmpty().isEmpty() -> Text("暂无 Android 发布记录", Modifier.padding(16.dp))
                else -> items.orEmpty().forEachIndexed { index, release ->
                    if (index > 0) Rule()
                    Setting(Icons.Outlined.DateRange, Blue, release.name,
                        androidReleaseDate(release.published).takeIf(String::isNotBlank)) { show(release) }
                }
            }
            Rule()
            Setting(Icons.Outlined.Share, Indigo, "在 GitHub 查看", external = true) { open(AndroidUpdates.REPO + "/releases") }
        }
    }

    @Composable
    private fun SoundSettings(service: ProjectionService, state: ProjectionState) {
        val browserOutput = state.model == InstrumentModel.BROWSER
        val wifi = browserOutput && state.browserSound
        Group {
            Setting(Icons.Outlined.PlayArrow, Orange, "由手机输出",
                subtitle = "使用系统当前的声音设备，可通过车机蓝牙播放。",
                enabled = !state.carLifeRunning, chevron = false,
                trailing = { OutputSelectionMark(!wifi) }) { service.selectSound(false) }
            if (browserOutput) {
                Rule()
                Setting(Icons.Outlined.Share, Orange, "随画面传输（Wi-Fi）",
                    subtitle = "媒体声音由浏览器播放，请在接收页点「开启声音」。",
                    enabled = !state.carLifeRunning, chevron = false,
                    trailing = { OutputSelectionMark(wifi) }) { service.selectSound(true) }
            }
        }
        if (browserOutput) Text(
            if (state.carLifeRunning) "停止 CarLife 后可切换声音输出。"
            else "更改在下次启动 CarLife 时生效。导航提示继续由手机输出。",
            modifier = Modifier.padding(horizontal = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }

    private fun openFloatingWindow(state: ProjectionState) {
        val ratio = (state.width.toFloat() / state.height.coerceAtLeast(1)).coerceIn(0.5f, 2.3f)
        enterPictureInPictureMode(PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).toInt(), 1000)).build())
    }

    @Composable
    private fun Home(
        service: ProjectionService, state: ProjectionState, showOutput: () -> Unit, fullScreen: () -> Unit, showLiveSurface: Boolean,
    ) {
        val colors = MaterialTheme.colorScheme
        Group {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(ImageVector.vectorResource(R.drawable.ic_output_screen), null, tint = colors.primary,
                        modifier = Modifier.size(32.dp))
                    Column(Modifier.weight(1f)) {
                        Text("本机 CarLife", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text("版本 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                }
                Text("使用兼容的车联组件运行 CarLife，并在本机查看画面。",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Surface(color = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
                    shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).background(colors.primary, CircleShape))
                        Text(
                            when {
                                state.carLifeRunning -> state.source
                                else -> selectedHost?.title ?: "需要兼容车联组件"
                            },
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                ModelSelector(service, state)
                Button(
                    onClick = {
                        if (state.carLifeRunning) service.stopCarLife()
                        else {
                            val host = selectedHost
                            if (service.startCarLife(withInstrument = true, canReconnect = hasWifiPermission(), host = host)) {
                                if (host == null) service.record("请手动打开系统车联组件或独立百度 CarLife+")
                                else host.launch(this@MainActivity, service::record)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    shape = RoundedCornerShape(15.dp),
                ) {
                    Icon(if (state.carLifeRunning) ImageVector.vectorResource(R.drawable.ic_stop_screen)
                        else Icons.Outlined.PlayArrow, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (state.carLifeRunning) "停止 CarLife" else "启动本机 CarLife", textAlign = TextAlign.Center)
                }
            }
        }
        if (state.model == InstrumentModel.BROWSER) {
            val address = state.browserUrl ?: remember(state.browserUrl, state.carLifeRunning, resumed) {
                service.browserAddress()?.let { "http://${it.hostAddress}:9888/" }
            }
            Group {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(ImageVector.vectorResource(R.drawable.ic_lan_browser), null, tint = Green)
                        Text("局域网浏览器访问", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text("兼容模式（HTTP）", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (address != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) {
                                androidx.compose.foundation.text.selection.SelectionContainer {
                                    Text(address.removeSuffix("/"), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            FilledTonalButton(onClick = {
                                getSystemService(android.content.ClipboardManager::class.java)
                                    .setPrimaryClip(android.content.ClipData.newPlainText("局域网浏览器地址", address))
                            }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) {
                                Icon(ImageVector.vectorResource(R.drawable.ic_copy_address), null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("复制")
                            }
                        }
                    }
                    Text(if (address == null) "请先连接 Wi-Fi" else if (state.browserUrl == null) "启动 CarLife 后可访问" else "接收设备需与手机连接同一 Wi-Fi",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (state.carLifeRunning && state.browserUrl == null) {
                        Text(state.output)
                        TextButton(onClick = service::startBrowser) { Text("重试") }
                    }
                }
            }
        }
        if (state.carLifeRunning && showLiveSurface) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(state.width.toFloat() / state.height)
                    .clip(RoundedCornerShape(14.dp)).background(UiColor(0xFF080F24))) {
                    AndroidView(modifier = Modifier.fillMaxSize(), factory = { PreviewView(it, service) })
                    val card by service.batteryCard.frame.collectAsState()
                    BatteryOverlay(card, Modifier.fillMaxSize())
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = fullScreen, modifier = Modifier.weight(1f)) { Text("全屏显示") }
                    if (packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
                        FilledTonalButton(onClick = { openFloatingWindow(state) }, modifier = Modifier.weight(1f)) { Text("悬浮窗") }
                    }
                }
            }
        }
        if (state.model.isInstrument) Group {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(ImageVector.vectorResource(R.drawable.ic_output_screen), null, tint = colors.tertiary)
                    Text(state.vehicleLabel.ifBlank { "摩托车仪表连接" },
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                Text(
                    when {
                        state.connecting -> "连接期间请保持仪表在投屏页面。"
                        state.connected -> state.output
                        else -> "让仪表进入投屏模式，再到连接设置扫描并选择仪表。"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(state.connection, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(onClick = showOutput, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.primaryContainer, contentColor = colors.primary,
                    )) {
                    Text("连接设置")
                }
            }
        }
    }

    @Composable
    private fun ModelSelector(service: ProjectionService, state: ProjectionState) {
        var expanded by remember { mutableStateOf(false) }
        var brand by remember { mutableStateOf<String?>(null) }
        val enabled = !state.carLifeRunning && !state.outputRunning && !state.connected && !state.connecting
        fun dismiss() {
            expanded = false
            brand = null
        }
        Box {
            Setting(Icons.Outlined.Share, Indigo, "当前输出", state.model.title, enabled = enabled, selector = true) {
                expanded = true
            }
            DropdownMenu(expanded && enabled, ::dismiss, modifier = Modifier.widthIn(min = 216.dp)) {
                val choose: (InstrumentModel) -> Unit = { model ->
                    service.selectModel(model)
                    dismiss()
                }
                OutputPresetItem(InstrumentModel.BROWSER, state.model, choose)
                HorizontalDivider()
                instrumentBrands.forEach { (name, models) ->
                    val showModels = brand == name
                    DropdownMenuItem(
                        text = { Text(name, fontWeight = if (showModels) FontWeight.SemiBold else FontWeight.Normal) },
                        onClick = { brand = if (showModels) null else name },
                        leadingIcon = { OutputSelectionMark(state.model in models) },
                        trailingIcon = {
                            Icon(
                                if (showModels) Icons.Outlined.KeyboardArrowDown else Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                                if (showModels) "收起" else "展开",
                            )
                        },
                    )
                    if (showModels) {
                        models.forEach { model ->
                            OutputPresetItem(model, state.model, choose, Modifier.padding(start = 18.dp))
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun OutputPresetItem(
        model: InstrumentModel,
        selected: InstrumentModel,
        choose: (InstrumentModel) -> Unit,
        modifier: Modifier = Modifier,
    ) {
        DropdownMenuItem(
            text = { Text(model.title) },
            onClick = { choose(model) },
            modifier = modifier,
            leadingIcon = { OutputSelectionMark(model == selected) },
        )
    }

    @Composable
    private fun OutputSelectionMark(selected: Boolean) {
        if (selected) Icon(Icons.Outlined.Check, "当前选中")
        else Spacer(Modifier.size(24.dp))
    }

    @Composable
    private fun Output(service: ProjectionService, state: ProjectionState) {
        if (!state.model.isInstrument) {
            Group("输出设置") { ModelSelector(service, state) }
            if (state.model == InstrumentModel.BROWSER) {
                Group("接收设备") {
                    Text("启动 CarLife 后，首页会显示浏览器地址。", Modifier.padding(16.dp))
                    state.browserScreens.forEach { size ->
                        Rule()
                        Setting(Icons.Outlined.CheckCircle, Blue, "接收页尺寸", size)
                    }
                }
            }
            return
        }
        var editingArea by remember(state.model) { mutableStateOf(false) }
        Group("输出设置") {
            ModelSelector(service, state)
            Rule()
            Setting(Icons.Outlined.Build, Gray, "显示区域", enabled = !state.outputRunning) { editingArea = true }
            Rule()
            Setting(Icons.Outlined.CheckCircle, Blue, state.connection)
            if (!state.connected && !state.connecting) {
                Rule()
                Setting(Icons.Outlined.Search, Blue, "扫描仪表", onClick = ::scan)
                Rule()
                Setting(Icons.Outlined.Settings, Gray, "显示全部 P2P 设备", trailing = {
                    Switch(state.showAllP2pDevices, onCheckedChange = service::setShowAllP2pDevices)
                })
                if (state.showAllP2pDevices) {
                    Text("请核对设备名称和 MAC 地址，再选择与当前输出型号对应的仪表。",
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state.model.supportsAp) {
                    Rule()
                    Setting(Icons.Outlined.Share, Indigo, "使用当前 Wi-Fi 热点（AP）") {
                        if (state.model.isShouqu &&
                            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                            instrumentHotspotPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                        } else service.connectInstrumentAp()
                    }
                }
                if (wifiPermissionDenied) {
                    Text("请在应用权限中允许附近 Wi-Fi 设备或精确位置，然后重新扫描。",
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = {
                        open("package:$packageName", android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("打开应用权限设置") }
                }
                state.peers.filter { state.model.matchesP2p(it.deviceName, state.showAllP2pDevices) }
                    .sortedBy { it.deviceName.orEmpty() }.forEach { device ->
                        Rule()
                        Setting(ImageVector.vectorResource(R.drawable.ic_output_screen), Indigo, device.deviceName.orEmpty(), device.deviceAddress.orEmpty()) {
                            service.connect(device)
                        }
                    }
            }
            if (state.connected || state.connecting) {
                Rule()
                Setting(Icons.Outlined.Close, Red, "断开仪表", onClick = service::disconnect)
            }
        }
        Group("投屏") {
            Text(state.output, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            Rule()
            if (state.outputRunning) {
                Setting(ImageVector.vectorResource(R.drawable.ic_stop_screen), Red, "停止仪表投屏") { service.pauseOutput() }
            } else {
                Setting(Icons.Outlined.PlayArrow, Blue, "投送 CarLife", enabled = state.connected && state.carLifeRunning) {
                    service.startOutput(false)
                }
                Rule()
                Setting(ImageVector.vectorResource(R.drawable.ic_test_grid), Orange, "动态测试图", enabled = state.connected) { service.startOutput(true) }
            }
        }
        if (editingArea) {
            OutputDisplayAreaDialog(state.model, service.displayArea(state.model), dismiss = { editingArea = false }) {
                service.saveDisplayArea(state.model, it)
                editingArea = false
            }
        }
    }

    @Composable
    private fun VehicleName(service: ProjectionService, state: ProjectionState) {
        var editingVehicle by remember { mutableStateOf(false) }
        var vehicleName by remember { mutableStateOf("") }
        Group("车辆名称") {
            Setting(Icons.Outlined.Build, Blue, "编辑显示名称", state.vehicleLabel.ifBlank { "使用默认名称" }) {
                vehicleName = state.vehicleLabel
                editingVehicle = true
            }
        }
        if (editingVehicle) {
            AlertDialog(onDismissRequest = { editingVehicle = false }, title = { Text("车辆名称") },
                text = {
                    androidx.compose.material3.OutlinedTextField(vehicleName, { vehicleName = it.take(40) },
                        singleLine = true, label = { Text("CarWithin 内的显示名称") })
                },
                confirmButton = {
                    TextButton(onClick = { service.setVehicleLabel(vehicleName); editingVehicle = false }) { Text("保存") }
                },
                dismissButton = { TextButton(onClick = { editingVehicle = false }) { Text("取消") } })
        }
    }

    @Composable
    private fun BatterySettings(service: ProjectionService) {
        val battery by service.xiaoha.state.collectAsState()
        val gatt by service.bms.state.collectAsState()
        val config by service.batteryCard.config.collectAsState()
        var lanbaoCode by remember(service) { mutableStateOf(service.bms.lanbaoCode) }
        var jbdPassword by remember(service) { mutableStateOf(service.bms.jbdPassword) }
        Group("保护板与电量计 · 只读") {
            Setting(Icons.Outlined.Search, Blue, if (gatt.scanning) "停止扫描" else "扫描蓝牙设备") {
                if (gatt.scanning) service.bms.stopScan() else requestBatteryScan(gatt = true)
            }
            gatt.devices.forEach { device ->
                Rule()
                Setting(Icons.Outlined.CheckCircle, Indigo, device.label, device.protocol.title) { service.bms.connect(device) }
            }
            androidx.compose.material3.OutlinedTextField(lanbaoCode, { value ->
                lanbaoCode = value.filter { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }.take(12)
                service.bms.lanbaoCode = lanbaoCode
            }, modifier = Modifier.fillMaxWidth().padding(16.dp), singleLine = true,
                label = { Text("蓝宝匹配码") }, supportingText = { Text("6 位数字或 12 位十六进制字符，修改后重新连接。") })
            androidx.compose.material3.OutlinedTextField(jbdPassword, { value ->
                jbdPassword = value.filter { it in ' '..'~' }.take(6)
                service.bms.jbdPassword = jbdPassword
            }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
                label = { Text("嘉佰达设备密码") }, supportingText = { Text("需要登录的设备可填入原有密码，重新连接后生效。") },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
            if (gatt.status.isNotBlank()) Text(gatt.status, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            gatt.reading?.let { reading ->
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BatteryField.entries.filter { it.available(reading) }.forEach {
                        Text("${it.title}  ${it.value(reading)}")
                    }
                    reading.details.forEach { (title, value) -> Text("$title  $value") }
                    if (reading.cells.isNotEmpty()) {
                        Text("单体电压", fontWeight = FontWeight.SemiBold)
                        reading.cells.chunked(3).forEachIndexed { row, cells ->
                            Row(Modifier.fillMaxWidth()) {
                                cells.forEachIndexed { column, volts ->
                                    val index = row * 3 + column + 1
                                    val value = volts?.let { String.format(java.util.Locale.ROOT, "%.3f V", it) } ?: "--"
                                    Text(String.format(java.util.Locale.ROOT, "%02d", index) + "  " + value, Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
            if (gatt.connected != null) {
                Rule()
                Setting(Icons.Outlined.Close, Red, "断开 ${gatt.connected}") { service.bms.disconnect() }
            }
        }
        Group("小哈电池 · 只读") {
            Setting(Icons.Outlined.Search, Blue, if (battery.scanning) "停止扫描" else "扫描小哈电量广播") {
                if (battery.scanning) service.xiaoha.stop()
                else requestBatteryScan(gatt = false)
            }
            if (battery.message.isNotBlank()) Text(battery.message, Modifier.padding(16.dp))
            battery.readings.forEach { reading ->
                Rule()
                Setting(Icons.Outlined.CheckCircle, Indigo, reading.identity,
                    if (reading.identity == battery.selected) "仪表卡片 · ${reading.percent}%" else "${reading.percent}%") {
                    service.xiaoha.select(reading.identity)
                }
            }
        }
        Group("电池卡片") {
            BatteryCardSettings(config, gatt.reading, service.batteryCard::update)
        }
        Group("骑行记录") {
            val xiaohaId = battery.selected?.takeIf { battery.scanning }
            BatteryRideSettings(service.batteryHistory, gatt.address ?: xiaohaId?.let { "xiaoha/$it" },
                gatt.connected ?: xiaohaId, service.state.value.vehicleLabel)
        }
    }

    @Composable
    private fun VehiclePairing(service: ProjectionService, state: ProjectionState) {
        val ble by service.vehicleBle.state.collectAsState()
        val available = !state.carLifeRunning && !state.outputRunning
        Group("九号车辆配对") {
            Text(ble.status, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
                color = if (ble.pressButton) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (ble.pressButton) FontWeight.Bold else FontWeight.Normal)
            Rule()
            Setting(Icons.Outlined.Search, Blue, "扫描九号车辆", enabled = available && !ble.busy) {
                requestVehicleAccess()
            }
            if (available && ble.busy) {
                Rule()
                Setting(Icons.Outlined.Close, Red, "取消扫描或配对") { service.vehicleBle.cancelPairing() }
            }
            ble.devices.filter { device -> ble.vehicles.none { it.address == device.address } }.forEach { vehicle ->
                Rule()
                Setting(Icons.Outlined.CheckCircle, Indigo, "配对 ${vehicle.name}", vehicle.address,
                    enabled = available && (!ble.busy || ble.scanning)) { requestVehicleAccess(vehicle) }
            }
            ble.vehicles.forEach { vehicle ->
                val selected = vehicle.address == ble.saved?.address
                Rule()
                Setting(Icons.Outlined.CheckCircle, Indigo, vehicle.name,
                    if (selected) "自动连接 · ${vehicle.address}" else vehicle.address,
                    enabled = available && !ble.busy) { service.vehicleBle.select(if (selected) null else vehicle) }
                if (selected && state.connected) {
                    Rule()
                    Setting(Icons.Outlined.Share, Indigo, "将已连接仪表关联到此车辆",
                        enabled = available && !ble.busy) { service.bindConnectedVehicleTarget() }
                }
                Rule()
                Setting(Icons.Outlined.Build, Blue, "重新配对（按 P 键）", enabled = available && !ble.busy) {
                    requestVehicleAccess(vehicle)
                }
                Rule()
                Setting(Icons.Outlined.Close, Red, "删除本机配对", enabled = available && !ble.busy) {
                    service.vehicleBle.forget(vehicle)
                }
            }
        }
    }

    private fun open(url: String, action: String = Intent.ACTION_VIEW) {
        runCatching { startActivity(Intent(action).apply { if (url.isNotEmpty()) data = android.net.Uri.parse(url) }) }
            .onFailure { android.widget.Toast.makeText(this, "找不到可打开此链接的应用", android.widget.Toast.LENGTH_SHORT).show() }
    }


    private fun hasWifiPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
        else Manifest.permission.ACCESS_FINE_LOCATION
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun scan() {
        if (hasWifiPermission()) {
            wifiPermissionDenied = false
            projection?.scan()
        } else permissions.launch(
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
    }

    override fun onDestroy() {
        if (bound) unbindService(connection)
        super.onDestroy()
    }


}


private val Blue = UiColor(0xFF317BE6)
private val Indigo = UiColor(0xFF584CE2)
private val Orange = UiColor(0xFFB9500D)
private val Red = UiColor(0xFFBA3650)
private val Purple = UiColor(0xFF9E33B7)
private val Green = UiColor(0xFF357E46)
private val Gray = UiColor(0xFF686870)

@Composable
private fun NavigationButton(
    icon: ImageVector, label: String, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    IconButton(onClick, modifier.size(48.dp), colors = IconButtonDefaults.iconButtonColors(
        containerColor = if (primary) colors.primary else colors.surface,
        contentColor = if (primary) colors.onPrimary else colors.onSurface,
    )) { Icon(icon, label) }
}

@Composable
internal fun Group(
    title: String? = null,
    titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleSmall,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (title != null) Text(title, Modifier.padding(horizontal = 18.dp),
            style = titleStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(25.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun Rule() = HorizontalDivider(Modifier.padding(start = 65.dp, end = 18.dp),
    color = MaterialTheme.colorScheme.outlineVariant)

@Composable
private fun Setting(
    icon: ImageVector, accent: UiColor, label: String, detail: String? = null,
    enabled: Boolean = true, external: Boolean = false, trailing: (@Composable () -> Unit)? = null,
    selector: Boolean = false, chevron: Boolean = true, subtitle: String? = null, onClick: (() -> Unit)? = null,
) {
    val action = if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, onClick = onClick)
    val colors = MaterialTheme.colorScheme
    val detailBelow = LocalDensity.current.fontScale >= 1.3f
    BoxWithConstraints(Modifier.fillMaxWidth().then(action).heightIn(min = 56.dp)
        .padding(horizontal = 18.dp, vertical = 10.dp)) {
        val inlineDetail = !detailBelow && maxWidth >= 255.dp
        val detailWidth = maxWidth * 0.42f
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(29.dp).background(if (enabled) accent else colors.surfaceVariant, RoundedCornerShape(7.dp)),
                contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = if (enabled) UiColor.White else colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (detail != null && !inlineDetail) Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            if (detail != null && inlineDetail) Text(detail, Modifier.widthIn(max = detailWidth),
                textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (trailing != null) trailing()
            else if (onClick != null && enabled && chevron) Icon(
                when {
                    external -> ImageVector.vectorResource(R.drawable.ic_external_link)
                    selector -> Icons.Outlined.KeyboardArrowDown
                    else -> Icons.AutoMirrored.Outlined.KeyboardArrowRight
                },
                contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(17.dp),
            )
        }
    }
}

private class PreviewView(context: Context, private val service: ProjectionService) :
    SurfaceView(context), SurfaceHolder.Callback {
    private var surface: android.view.Surface? = null
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f

    init {
        holder.addCallback(this)
        contentDescription = "CarLife 画面与触控区域"
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surface = holder.surface
        service.attachPreview(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        cancelTouch()
        surface?.let(service::detachPreview)
        surface = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = send(event, MotionEvent.ACTION_DOWN)
                if (dragging) parent.requestDisallowInterceptTouchEvent(true)
                return dragging
            }
            MotionEvent.ACTION_MOVE -> if (dragging) send(event, MotionEvent.ACTION_MOVE)
            MotionEvent.ACTION_UP -> {
                if (!dragging) return false
                send(event, MotionEvent.ACTION_UP)
                dragging = false
                parent.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelTouch()
                return true
            }
        }
        return dragging
    }

    override fun performClick(): Boolean = super.performClick()

    private fun send(event: MotionEvent, action: Int): Boolean {
        if (width <= 0 || height <= 0) return false
        lastX = (event.x / width).coerceIn(0f, 1f)
        lastY = (event.y / height).coerceIn(0f, 1f)
        return service.touch(action, lastX, lastY)
    }

    private fun cancelTouch() {
        if (dragging) {
            service.touch(MotionEvent.ACTION_UP, lastX, lastY)
            parent?.requestDisallowInterceptTouchEvent(false)
            dragging = false
        }
    }
}
