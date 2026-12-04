package com.example.carwithin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF

internal enum class InstrumentModel(val title: String, val profile: StreamProfile?) {
    NINEBOT_JPEG("九号 4.3 寸", StreamProfile.jpeg43()),
    NINEBOT_FIVE("九号 5 寸", StreamProfile.defaults()),
    NINEBOT_SEVEN("九号 7 寸（实验）", StreamProfile.sevenInch()),
    BROWSER("局域网浏览器", null),
    TAILING("台铃 4.3 寸", StreamProfile.tailing43()),
    ZEEHO("极核 6.2 寸", StreamProfile.zeeho62()),
    ZEEHO_AE5I("极核 AE5i Pro 6.2 寸（实验）", StreamProfile.zeehoAe5i()),
    ZEEHO_SEPLUS("极核 SE+ 5/5.5 寸（实验）", StreamProfile.zeehoSePlus()),
    ZEEHO_AE2("极核 AE2 Pro 5 寸（实验）", StreamProfile.zeehoAe2()),
    ZEEHO_AE4I("极核 AE4i Pro+ 6.2 寸（实验）", StreamProfile.zeehoAe4i()),
    SHOUQU_43("首驱 4.3 寸（实验）", StreamProfile.shouqu43()),
    SHOUQU_FIVE("首驱 5 寸（实验）", StreamProfile.shouquSq(800,432)),
    SHOUQU_62("首驱 6.2 寸（实验）", StreamProfile.shouquSq(1024,512)),
    KOVE_625X("凯越 625X（实验）", StreamProfile.kove625x()),
    KOVE_450RR_MAN_ISLAND_2("凯越 450RR 曼岛Ⅱ H.264（实验）", StreamProfile.kove450RR()),
    MORINI_XCAPE_1200("摩托莫里尼 X-Cape 1200（实验）", StreamProfile.moriniXCape1200());

    val isInstrument get() = profile != null
    val isShouqu get() = this == SHOUQU_43 || this == SHOUQU_FIVE || this == SHOUQU_62
    val supportsAp get() = apGateway != null || isShouqu
    val apGateway get() = when (profile?.transport()) {
        StreamProfile.Transport.YUNMO_TCP -> "192.168.4.1"
        StreamProfile.Transport.KOVE_450RR_TCP -> "192.168.13.1"
        else -> null
    }

    val supportsVehicleBle get() = this == NINEBOT_JPEG || this == NINEBOT_FIVE || this == NINEBOT_SEVEN

    fun matches(name: String?) = when (this) {
        NINEBOT_FIVE -> DeviceCatalog.ninebotFiveCandidate(name)
        NINEBOT_SEVEN -> name?.matches(Regex("DIRECT-[A-Za-z0-9]{8}")) == true
        TAILING -> DeviceCatalog.tailingCandidate(name)
        ZEEHO, ZEEHO_AE5I, ZEEHO_AE4I, ZEEHO_SEPLUS, ZEEHO_AE2 -> DeviceCatalog.zeehoCandidate(name)
        SHOUQU_43, SHOUQU_FIVE, SHOUQU_62 -> name?.startsWith("DIRECT-WJMT_", ignoreCase = true) == true ||
            name?.startsWith("WJMT_", ignoreCase = true) == true
        KOVE_625X, KOVE_450RR_MAN_ISLAND_2, MORINI_XCAPE_1200 -> !name.isNullOrBlank()
        BROWSER -> false
        else -> DeviceCatalog.ninebotCandidate(name)
    }

    fun matchesP2p(name: String?, showAll: Boolean): Boolean =
        isInstrument && !name.isNullOrBlank() && (showAll || matches(name))
}

/** The decoder owns its input bitmap. Copy once only for an active instrument output. */
internal class VideoPreview {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var bitmap: Bitmap? = null
    private var serial = 0L
    private var frameObserver: Runnable? = null
    private val browserEncoder = Any()
    private val browserBuffer = java.io.ByteArrayOutputStream()
    private var browserBitmap: Bitmap? = null
    private var previewGeneration = 0L
    private var browserJpeg: Pair<Long, ByteArray>? = null
    private var batteryCard: BatteryCardFrame? = null

    @Synchronized
    fun setBatteryCard(text: BatteryCardFrame) {
        if (batteryCard == text) return
        batteryCard = text
        serial++
        frameObserver?.run()
    }

    @Synchronized
    fun update(frame: Bitmap) {
        val previous = bitmap
        val target = if (previous?.width == frame.width && previous.height == frame.height) {
            previous
        } else {
            previous?.recycle()
            Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888).also { bitmap = it }
        }
        Canvas(target).drawBitmap(frame, 0f, 0f, paint)
        serial++
        frameObserver?.run()
    }

    @Synchronized
    fun clear() {
        bitmap?.recycle()
        bitmap = null
        serial++
        previewGeneration++
        browserJpeg = null
    }

    fun browserFrame(): Pair<Long, ByteArray>? = synchronized(browserEncoder) {
        val (snapshot, frameSerial, generation) = synchronized(this) {
            val frame = bitmap ?: return null
            browserJpeg?.takeIf { it.first == serial }?.let { return it }
            val scale = minOf(1f, 960f / maxOf(frame.width, frame.height))
            val width = (frame.width * scale).toInt().coerceAtLeast(1)
            val height = (frame.height * scale).toInt().coerceAtLeast(1)
            val target = browserBitmap?.takeIf { it.width == width && it.height == height }
                ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    browserBitmap?.recycle()
                    browserBitmap = it
                }
            Canvas(target).drawBitmap(frame, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), paint)
            Triple(target, serial, previewGeneration)
        }
        browserBuffer.reset()
        if (!snapshot.compress(Bitmap.CompressFormat.JPEG, 70, browserBuffer)) return null
        val jpeg = browserBuffer.toByteArray()
        synchronized(this) {
            if (generation != previewGeneration) null
            else (frameSerial to jpeg).also { browserJpeg = it }
        }
    }

    fun source(profile: StreamProfile, displayArea: OutputDisplayArea): MirrorSession.FrameSource = object : MirrorSession.FrameSource {
        private var drawn = -1L
        private var fresh = false
        private var updates = 0L
        private val area = RectF()
        private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas: Canvas, paint: Paint, frame: Int): Boolean = synchronized(this@VideoPreview) {
            val picture = bitmap ?: return@synchronized false
            if (drawn != serial) {
                val displayArea = displayArea.bounded(canvas.width, canvas.height)
                val usableWidth = canvas.width - displayArea.left - displayArea.right
                val usableHeight = canvas.height - displayArea.top - displayArea.bottom
                val bounds = profile.rect(picture.width, picture.height, usableWidth, usableHeight)
                area.set(displayArea.left + bounds[0], displayArea.top + bounds[1],
                    displayArea.left + bounds[2], displayArea.top + bounds[3])
                canvas.drawColor(Color.BLACK)
                canvas.save()
                canvas.clipRect(displayArea.left, displayArea.top, canvas.width - displayArea.right, canvas.height - displayArea.bottom)
                canvas.drawBitmap(picture, null, area, this@VideoPreview.paint)
                batteryCard?.let {
                    drawBatteryCard(canvas, cardPaint, it, displayArea.left.toFloat(), displayArea.top.toFloat(),
                        usableWidth.toFloat(), usableHeight.toFloat())
                }
                canvas.restore()
                drawn = serial
                fresh = true
                updates++
            }
            true
        }

        override fun hasFreshFrame(): Boolean = synchronized(this@VideoPreview) {
            bitmap != null && (drawn != serial || fresh)
        }
        override fun freshFrame() = fresh
        override fun observeFrames(listener: Runnable?): Boolean = synchronized(this@VideoPreview) {
            frameObserver = listener
            true
        }
        override fun freshFrames() = updates
        override fun submitted() { fresh = false }
    }
}

internal class InstrumentOutput(
    context: Context,
    route: P2pController.Route,
    profile: StreamProfile,
    preview: VideoPreview?,
    displayArea: OutputDisplayArea,
    onStatus: (String) -> Unit,
    onLog: (String) -> Unit,
    onFinished: (String?) -> Unit,
) {
    private val session = MirrorSession(context, route, null, false, profile, preview?.source(profile, displayArea), object : MirrorSession.Listener {
        override fun log(message: String) {
            if (!message.startsWith("FPS：") && !message.startsWith("手机耗时") &&
                !message.startsWith("新来源帧") && !message.startsWith("封包/发送") &&
                !message.startsWith("节奏：") && !message.startsWith("RTCP #") &&
                !message.startsWith("KCP待确认")) onLog(message)
        }
        override fun stats(message: String) = onStatus(message)
        override fun finished() = onFinished(null)
        override fun finished(reason: String?) = onFinished(reason)
    })

    fun run() = session.run()
    fun stop() = session.stop()

    companion object {
        const val WIDTH = 848
        const val HEIGHT = 480
        const val FPS = 20
    }
}
