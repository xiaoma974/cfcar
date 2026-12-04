package com.example.carwithin

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.util.Log
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue

internal class BrowserAudioFeed {
    private val listeners = mutableSetOf<ArrayBlockingQueue<ByteArray>>()

    @Synchronized fun join() = ArrayBlockingQueue<ByteArray>(12).also { listeners.add(it) }
    @Synchronized fun leave(queue: ArrayBlockingQueue<ByteArray>) { listeners.remove(queue) }

    @Synchronized
    fun send(rate: Int, channels: Int, pcm: ByteArray) {
        if (listeners.isEmpty()) return
        val packet = ByteBuffer.allocate(12 + pcm.size).putInt(rate).putInt(channels)
            .putInt(pcm.size).put(pcm).array()
        listeners.forEach { queue ->
            if (!queue.offer(packet)) {
                queue.poll()
                queue.offer(packet)
            }
        }
    }
}

internal class CarLifeAudio(private val browser: BrowserAudioFeed?, private val navigation: Boolean) {
    private var rate = 0
    private var channels = 0
    private var track: PhoneAudioOutput? = null
    private var codec: MediaCodec? = null
    private var closed = false
    private var reportedFailure = false

    @Synchronized
    fun configure(sampleRate: Int, channelConfig: Int, sampleFormat: Int) {
        if (closed) return
        reset()
        val count = when (channelConfig) {
            1, AudioFormat.CHANNEL_OUT_MONO -> 1
            2, AudioFormat.CHANNEL_OUT_STEREO -> 2
            else -> 0
        }
        if (sampleRate !in rates || count == 0 || sampleFormat !in listOf(16, AudioFormat.ENCODING_PCM_16BIT)) {
            Log.w("CarWithinAudio", "不支持的音频参数: ${sampleRate}/${channelConfig}/${sampleFormat}")
            return
        }
        channels = count
        rate = sampleRate
        reportedFailure = false
        Log.i("CarWithinAudio", "CarLife 音频已协商: ${rate} Hz / ${channels} 声道")
    }

    @Synchronized
    fun accept(bytes: ByteArray, aac: Boolean) {
        if (closed || rate == 0 || bytes.isEmpty() || bytes.size > 65536) return
        try {
            if (aac) decode(bytes) else play(bytes)
        } catch (failure: Exception) {
            if (!reportedFailure) {
                Log.w("CarWithinAudio", "CarLife 音频播放失败", failure)
                reportedFailure = true
            }
        }
    }

    private fun decode(bytes: ByteArray) {
        val decoder = codec ?: MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { next ->
            try {
                val index = rates.indexOf(rate)
                val config = byteArrayOf((16 or (index shr 1)).toByte(),
                    (((index and 1) shl 7) or (channels shl 3)).toByte())
                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels)
                format.setInteger(MediaFormat.KEY_IS_ADTS, 1)
                format.setByteBuffer("csd-0", ByteBuffer.wrap(config))
                next.configure(format, null, null, 0)
                next.start()
                codec = next
            } catch (failure: Exception) {
                next.release()
                throw failure
            }
        }
        val input = decoder.dequeueInputBuffer(5000)
        if (input >= 0) {
            val buffer = checkNotNull(decoder.getInputBuffer(input))
            buffer.clear()
            val size = if (bytes.size <= buffer.remaining()) bytes.size else 0
            if (size > 0) buffer.put(bytes)
            decoder.queueInputBuffer(input, 0, size, System.nanoTime() / 1000, 0)
        }
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = decoder.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = decoder.outputFormat
                val outputRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val outputChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (outputRate !in rates || outputChannels !in 1..2) return
                if (rate != outputRate || channels != outputChannels) {
                    track?.close()
                    track = null
                    rate = outputRate
                    channels = outputChannels
                }
                continue
            }
            if (index < 0) return
            try {
                decoder.getOutputBuffer(index)?.let { data ->
                    if (info.size > 0) {
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        play(ByteArray(info.size).also { data.get(it) })
                    }
                }
            } finally { decoder.releaseOutputBuffer(index, false) }
        }
    }

    private fun play(pcm: ByteArray) {
        if (pcm.size % (channels * 2) != 0) return
        if (browser != null) {
            browser.send(rate, channels, pcm)
            return
        }
        val player = track ?: PhoneAudioOutput(createTrack()).also { track = it }
        player.send(pcm)
    }

    private fun createTrack(): AudioTrack {
        val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0) { "不支持的输出格式" }
        val usage = if (navigation) AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE else AudioAttributes.USAGE_MEDIA
        val output = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(usage).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(mask).build())
            .setBufferSizeInBytes(maxOf(min, rate * channels * 2 / 10))
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        return output
    }

    @Synchronized
    fun pause() {
        track?.close()
        track = null
    }

    @Synchronized
    fun reset() {
        pause()
        codec?.release()
        codec = null
        rate = 0
    }

    @Synchronized
    fun close() {
        closed = true
        reset()
    }

    private companion object {
        val rates = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }
}


/** AudioTrack backpressure stays off the CarLife socket thread. */
private class PhoneAudioOutput(private val track: AudioTrack) : AutoCloseable {
    private val queue = ArrayBlockingQueue<ByteArray>(12)
    @Volatile private var closed = false
    private val worker = Thread(::play, "CarWithin phone audio").apply { start() }

    fun send(pcm: ByteArray) {
        if (closed) return
        if (!queue.offer(pcm)) {
            queue.poll()
            queue.offer(pcm)
        }
    }

    private fun play() {
        try {
            track.play()
            var lastRoute = -1
            while (!closed) {
                val frame = queue.take()
                val written = track.write(frame, 0, frame.size, AudioTrack.WRITE_BLOCKING)
                if (written < 0 && !closed) {
                    Log.w("CarWithinAudio", "手机 AudioTrack 写入失败: $written")
                    break
                }
                val route = track.routedDevice?.type ?: -1
                if (route != lastRoute) {
                    lastRoute = route
                    Log.i("CarWithinAudio", "手机音频路由类型 $route，写入 $written / ${frame.size} 字节")
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (failure: IllegalStateException) {
            if (!closed) Log.w("CarWithinAudio", "手机音频输出异常", failure)
        } finally {
            closed = true
            track.release()
        }
    }

    override fun close() {
        closed = true
        // Pausing unblocks a pending blocking write before the worker releases the track.
        runCatching { track.pause() }
        worker.interrupt()
    }
}
