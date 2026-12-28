package com.example.xposed

import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.example.model.MediaSourceType
import com.example.model.VirtualCamConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Decodes the active video's audio track into 16-bit PCM, applies anti-aliased
 * resampling with continuous fractional phase, and boosts voice gain for crisp VoIP clarity.
 */
object VirtualAudioEngine {

    private const val RING_CAPACITY_SAMPLES = 96000 // ~2s at 48kHz mono
    private const val IDLE_TIMEOUT_MS = 3500L
    private const val VOICE_GAIN = 1.8f

    private val ringLock = Any()
    private val ringBuf = ShortArray(RING_CAPACITY_SAMPLES)
    private var ringReadPos = 0
    private var ringWritePos = 0
    private var ringAvailable = 0
    private var fracPos = 0.0

    @Volatile
    private var decodedSampleRate = 44100
    @Volatile
    private var lastReadRequestMs = 0L
    @Volatile
    private var activeKey = ""

    private val decoderRunning = AtomicBoolean(false)
    private val decodeGen = AtomicLong(0L)
    private val decoderExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AudioTrack-Loop").apply { isDaemon = true }
    }

    fun ensureRunning(cfg: VirtualCamConfig) {
        lastReadRequestMs = SystemClock.uptimeMillis()
        if (!cfg.enabled || !cfg.audioEnabled || cfg.sourceType != MediaSourceType.VIDEO) {
            stop()
            return
        }
        val activePath = cfg.pathForSlot(cfg.activeVideoSlot).ifBlank { cfg.mediaPath }
        val key = "${cfg.activeVideoSlot}|$activePath"
        if (key == activeKey && decoderRunning.get()) return

        activeKey = key
        val gen = decodeGen.incrementAndGet()
        decoderRunning.set(true)
        clearRing()

        decoderExecutor.execute {
            runDecodeLoop(activePath, gen)
        }
    }

    fun stop() {
        if (!decoderRunning.getAndSet(false)) return
        decodeGen.incrementAndGet()
        activeKey = ""
        clearRing()
    }

    fun readPcmShorts(
        dst: ShortArray,
        offset: Int,
        count: Int,
        targetSampleRate: Int,
        targetChannels: Int
    ) {
        if (count <= 0) return
        val ch = targetChannels.coerceIn(1, 2)
        val framesNeeded = count / ch
        val srcRate = decodedSampleRate.coerceIn(8000, 96000)
        val dstRate = targetSampleRate.coerceIn(8000, 96000)

        synchronized(ringLock) {
            if (ringAvailable <= 1) {
                java.util.Arrays.fill(dst, offset, offset + count, 0)
                return
            }

            val ratio = srcRate.toDouble() / dstRate.toDouble()
            var srcPos = fracPos
            var outIdx = offset
            val maxIdx = ringAvailable - 1
            val avgWindow = if (ratio > 1.5) ratio.toInt().coerceIn(2, 6) else 1

            for (f in 0 until framesNeeded) {
                val idx = srcPos.toInt()
                val sample: Short = if (idx < maxIdx) {
                    val rawVal: Float = if (avgWindow > 1) {
                        // Boxcar low-pass filter to prevent aliasing/static when downsampling (e.g. 48kHz -> 16kHz)
                        var acc = 0f
                        var n = 0
                        val end = minOf(idx + avgWindow, ringAvailable)
                        for (k in idx until end) {
                            acc += ringBuf[(ringReadPos + k) % RING_CAPACITY_SAMPLES].toFloat()
                            n++
                        }
                        if (n > 0) acc / n else 0f
                    } else {
                        // Linear interpolation for smooth playback
                        val frac = (srcPos - idx).toFloat()
                        val s0 = ringBuf[(ringReadPos + idx) % RING_CAPACITY_SAMPLES].toFloat()
                        val s1 = ringBuf[(ringReadPos + idx + 1) % RING_CAPACITY_SAMPLES].toFloat()
                        s0 + (s1 - s0) * frac
                    }
                    (rawVal * VOICE_GAIN)
                        .toInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        .toShort()
                } else {
                    0
                }

                if (ch == 1) {
                    dst[outIdx++] = sample
                } else {
                    dst[outIdx++] = sample
                    dst[outIdx++] = sample
                }
                srcPos += ratio
            }

            val consumed = srcPos.toInt().coerceIn(0, ringAvailable)
            ringReadPos = (ringReadPos + consumed) % RING_CAPACITY_SAMPLES
            ringAvailable -= consumed
            fracPos = if (ringAvailable > 0) (srcPos - consumed).coerceAtLeast(0.0) else 0.0
        }
    }

    fun readPcmBytes(
        dst: ByteArray,
        offset: Int,
        byteCount: Int,
        targetSampleRate: Int,
        targetChannels: Int
    ) {
        val shortCount = byteCount / 2
        if (shortCount <= 0) return
        val tmp = ShortArray(shortCount)
        readPcmShorts(tmp, 0, shortCount, targetSampleRate, targetChannels)
        var bi = offset
        for (i in 0 until shortCount) {
            val s = tmp[i].toInt()
            dst[bi++] = (s and 0xFF).toByte()
            dst[bi++] = ((s shr 8) and 0xFF).toByte()
        }
    }

    fun readPcmByteBuffer(
        dst: ByteBuffer,
        byteCount: Int,
        targetSampleRate: Int,
        targetChannels: Int
    ) {
        if (byteCount <= 0) return
        val tmp = ByteArray(byteCount)
        readPcmBytes(tmp, 0, byteCount, targetSampleRate, targetChannels)
        val dup = dst.duplicate()
        dup.clear()
        val toPut = minOf(byteCount, dup.capacity())
        dup.put(tmp, 0, toPut)
    }

    private fun clearRing() {
        synchronized(ringLock) {
            ringReadPos = 0
            ringWritePos = 0
            ringAvailable = 0
            fracPos = 0.0
        }
    }

    private fun pushMonoSamples(samples: ShortArray, count: Int) {
        synchronized(ringLock) {
            for (i in 0 until count) {
                if (ringAvailable >= RING_CAPACITY_SAMPLES) {
                    ringReadPos = (ringReadPos + 1) % RING_CAPACITY_SAMPLES
                    ringAvailable--
                }
                ringBuf[ringWritePos] = samples[i]
                ringWritePos = (ringWritePos + 1) % RING_CAPACITY_SAMPLES
                ringAvailable++
            }
        }
    }

    private fun runDecodeLoop(activePath: String, gen: Long) {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        var pfd: ParcelFileDescriptor? = null
        var bridgeDs: MediaDataSource? = null

        try {
            extractor = MediaExtractor()
            pfd = RemoteConfigClient.openMediaFd(activePath)
            if (pfd != null) {
                extractor.setDataSource(pfd.fileDescriptor)
            } else {
                bridgeDs = RemoteConfigClient.openBridgeDataSource() ?: return
                extractor.setDataSource(bridgeDs)
            }

            var audioTrackIdx = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioTrackIdx < 0 || audioFormat == null) return

            extractor.selectTrack(audioTrackIdx)
            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return
            var srcChannels = runCatching { audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(1).coerceAtLeast(1)
            decodedSampleRate = runCatching { audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(44100)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var monoScratch = ShortArray(4096)

            while (decoderRunning.get() && gen == decodeGen.get()) {
                if ((SystemClock.uptimeMillis() - lastReadRequestMs) > IDLE_TIMEOUT_MS) {
                    decoderRunning.set(false)
                    break
                }

                val buffered = synchronized(ringLock) { ringAvailable }
                if (buffered > (RING_CAPACITY_SAMPLES * 3) / 5) {
                    Thread.sleep(15)
                    continue
                }

                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val inBuf = codec.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                            codec.queueInputBuffer(inIdx, 0, 0, 0, 0)
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val totalShorts = shortBuf.remaining()
                        val monoCount = totalShorts / srcChannels
                        if (monoCount > 0) {
                            if (monoScratch.size < monoCount) {
                                monoScratch = ShortArray(monoCount)
                            }
                            if (srcChannels == 1) {
                                shortBuf.get(monoScratch, 0, monoCount)
                            } else {
                                for (i in 0 until monoCount) {
                                    var sum = 0
                                    for (c in 0 until srcChannels) {
                                        sum += shortBuf.get().toInt()
                                    }
                                    monoScratch[i] = (sum / srcChannels).toShort()
                                }
                            }
                            pushMonoSamples(monoScratch, monoCount)
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFmt = codec.outputFormat
                    decodedSampleRate = runCatching {
                        outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }.getOrDefault(decodedSampleRate)
                    srcChannels = runCatching {
                        outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }.getOrDefault(srcChannels).coerceAtLeast(1)
                }
            }
        } catch (t: Throwable) {
            LibXposedBridge.log("VirtualAudioEngine error: ${t.message}")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
            runCatching { pfd?.close() }
            runCatching { bridgeDs?.close() }
            if (gen == decodeGen.get()) {
                decoderRunning.set(false)
            }
        }
    }
}
